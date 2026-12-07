package com.example.chess

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Looper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

enum class EngineServiceState(val label: String) {
    IDLE("Idle"),
    ANALYZING("Analyzing"),
    REVIEWING("Reviewing Game"),
    STOPPED("Stopped"),
}

/**
 * Bound Android Service that owns and isolates chess engine search & game-review execution
 * on a dedicated background worker thread so UI rendering stays responsive.
 */
class ChessEngineService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): ChessEngineService = this@ChessEngineService
    }

    private val binder = LocalBinder()
    private val workerCounter = AtomicInteger(1)

    private var workerExecutor: ExecutorService? = null
    private var engineDispatcher: ExecutorCoroutineDispatcher? = null
    private var serviceScope: CoroutineScope? = null

    private var lowMemoryMode: Boolean = false
    private var engineAddonId: String = EngineAddonProfile.GAMEBIT_STANDARD.id
    private var nnueWeights: NnueWeightsProfile? = null
    private var nnueEnabled: Boolean = false
    private var threads: Int = 1
    private var hashMb: Int = 16
    private var uciEngine: UciChessEngine = UciChessEngine(lowMemoryMode = false)
    private var analysisJob: Job? = null
    private var reviewJob: Job? = null
    private var uciLogJob: Job? = null
    private var uciRunningJob: Job? = null

    private val _serviceState = MutableStateFlow(EngineServiceState.IDLE)
    val serviceState: StateFlow<EngineServiceState> = _serviceState.asStateFlow()

    private val _engineLines = MutableStateFlow<List<EngineLine>>(emptyList())
    val engineLines: StateFlow<List<EngineLine>> = _engineLines.asStateFlow()

    private val _threatMove = MutableStateFlow<Move?>(null)
    val threatMove: StateFlow<Move?> = _threatMove.asStateFlow()

    private val _coachInsight = MutableStateFlow("")
    val coachInsight: StateFlow<String> = _coachInsight.asStateFlow()

    private val _uciOutput = MutableStateFlow<List<String>>(emptyList())
    val uciOutput: StateFlow<List<String>> = _uciOutput.asStateFlow()

    private val _isEngineRunning = MutableStateFlow(true)
    val isEngineRunning: StateFlow<Boolean> = _isEngineRunning.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private val _workerThreadName = MutableStateFlow("uninitialized")
    val workerThreadName: StateFlow<String> = _workerThreadName.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        ensureWorkerInitialized()
    }

    override fun onBind(intent: Intent?): IBinder {
        ensureWorkerInitialized()
        if (_serviceState.value == EngineServiceState.STOPPED) {
            _serviceState.value = EngineServiceState.IDLE
        }
        return binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureWorkerInitialized()
        if (intent?.action == ACTION_STOP_ENGINE) {
            stopEngineProcess()
            stopSelf()
            return START_NOT_STICKY
        }
        if (_serviceState.value == EngineServiceState.STOPPED) {
            restartEngineProcess()
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopAnalysis()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        stopAllJobs()
        serviceScope?.cancel()
        serviceScope = null
        engineDispatcher?.close()
        engineDispatcher = null
        workerExecutor?.shutdownNow()
        workerExecutor = null
        _isSearching.value = false
        _isEngineRunning.value = false
        _serviceState.value = EngineServiceState.STOPPED
        super.onDestroy()
    }

    fun updateLowMemoryMode(enabled: Boolean) {
        if (lowMemoryMode == enabled) return
        lowMemoryMode = enabled
    }

    fun updateEngineConfiguration(
        lowMemory: Boolean,
        addonId: String,
        nnueProfile: NnueWeightsProfile?,
        useNnue: Boolean,
        threadsCount: Int,
        hashMemoryMb: Int,
    ) {
        lowMemoryMode = lowMemory
        engineAddonId = EngineAddonProfile.fromId(addonId).id
        nnueWeights = nnueProfile
        nnueEnabled = useNnue
        threads = threadsCount.coerceIn(1, 4)
        hashMb = hashMemoryMb.coerceIn(4, 64)
        uciEngine.configure(
            engineAddonId = engineAddonId,
            nnueWeights = nnueWeights,
            useNnue = nnueEnabled,
            threads = threads,
            hashMb = hashMb,
        )
    }

    fun startPositionAnalysis(
        state: ChessBoardState,
        maxDepth: Int,
        multiPv: Int,
        includeThreatArrow: Boolean,
    ) {
        val scope = ensureWorkerInitialized()
        val dispatcher = engineDispatcher ?: Dispatchers.Default
        analysisJob?.cancel()
        _isSearching.value = true
        _serviceState.value = EngineServiceState.ANALYZING

        val activeAddon = engineAddonId
        val activeNnue = if (nnueEnabled) nnueWeights else null
        val activeThreads = threads
        val activeHash = hashMb

        analysisJob = scope.launch(dispatcher) {
            recordWorkerThread()
            val engine = ChessEngine(
                lowMemoryMode = lowMemoryMode,
                engineAddonId = activeAddon,
                nnueWeights = activeNnue,
                threads = activeThreads,
                hashMb = activeHash,
            )
            val clampedDepth = if (lowMemoryMode) maxDepth.coerceAtMost(3) else maxDepth.coerceIn(1, 5)
            val clampedMultiPv = if (lowMemoryMode) 1 else multiPv.coerceIn(1, 3)

            try {
                engine.analyzeStream(
                    state = state,
                    maxDepth = clampedDepth,
                    multiPv = clampedMultiPv,
                ).collect { lines ->
                    val threat = if (includeThreatArrow) engine.computeOpponentThreat(state) else null
                    val coach = engine.explainCurrentPosition(state, lines.firstOrNull())
                    _engineLines.value = lines
                    _threatMove.value = threat
                    _coachInsight.value = coach
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                _isSearching.value = false
                if (_serviceState.value == EngineServiceState.ANALYZING) {
                    _serviceState.value = EngineServiceState.IDLE
                }
            }
        }
    }

    fun stopAnalysis() {
        analysisJob?.cancel()
        analysisJob = null
        _isSearching.value = false
        _threatMove.value = null
        if (_serviceState.value == EngineServiceState.ANALYZING) {
            _serviceState.value = EngineServiceState.IDLE
        }
    }

    suspend fun runFullGameReview(
        initialState: ChessBoardState,
        moves: List<Move>,
        useOpeningBook: Boolean,
        lowMemoryModeOverride: Boolean,
    ): GameReviewReport {
        ensureWorkerInitialized()
        val dispatcher = engineDispatcher ?: Dispatchers.Default
        stopAnalysis()
        _serviceState.value = EngineServiceState.REVIEWING
        _isSearching.value = true

        return try {
            val activeAddon = engineAddonId
            val activeNnue = if (nnueEnabled) nnueWeights else null
            val activeThreads = threads
            val activeHash = hashMb
            withContext(dispatcher) {
                recordWorkerThread()
                val engine = ChessEngine(
                    lowMemoryMode = lowMemoryModeOverride,
                    engineAddonId = activeAddon,
                    nnueWeights = activeNnue,
                    threads = activeThreads,
                    hashMb = activeHash,
                )
                engine.reviewGame(
                    initialState = initialState,
                    moves = moves,
                    useOpeningBook = useOpeningBook,
                )
            }
        } finally {
            _isSearching.value = false
            if (_serviceState.value == EngineServiceState.REVIEWING) {
                _serviceState.value = EngineServiceState.IDLE
            }
        }
    }

    fun sendUciCommand(command: String) {
        val scope = ensureWorkerInitialized()
        val dispatcher = engineDispatcher ?: Dispatchers.Default
        if (_serviceState.value == EngineServiceState.STOPPED) {
            _serviceState.value = EngineServiceState.IDLE
            _isEngineRunning.value = true
        }
        scope.launch(dispatcher) {
            recordWorkerThread()
            uciEngine.sendCommand(command)
        }
    }

    fun restartEngineProcess() {
        stopAllJobs()
        ensureWorkerInitialized()
        val scope = serviceScope ?: return
        val dispatcher = engineDispatcher ?: Dispatchers.Default
        scope.launch(dispatcher) {
            recordWorkerThread()
            uciEngine.restartEngine()
            _serviceState.value = EngineServiceState.IDLE
            _isEngineRunning.value = true
        }
    }

    fun stopEngineProcess() {
        stopAllJobs()
        val scope = serviceScope
        val dispatcher = engineDispatcher
        if (scope != null && dispatcher != null) {
            scope.launch(dispatcher) {
                recordWorkerThread()
                uciEngine.sendCommand("quit")
            }
        }
        _isSearching.value = false
        _isEngineRunning.value = false
        _serviceState.value = EngineServiceState.STOPPED
    }

    private fun stopAllJobs() {
        analysisJob?.cancel()
        analysisJob = null
        reviewJob?.cancel()
        reviewJob = null
        _isSearching.value = false
    }

    private fun ensureWorkerInitialized(): CoroutineScope {
        serviceScope?.let { return it }
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "$WORKER_THREAD_PREFIX-${workerCounter.getAndIncrement()}").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY
            }
        }
        val dispatcher = executor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        workerExecutor = executor
        engineDispatcher = dispatcher
        serviceScope = scope

        uciLogJob?.cancel()
        uciLogJob = scope.launch {
            uciEngine.outputLog.collect { _uciOutput.value = it }
        }
        uciRunningJob?.cancel()
        uciRunningJob = scope.launch {
            uciEngine.isRunning.collect { _isEngineRunning.value = it }
        }
        scope.launch(dispatcher) {
            recordWorkerThread()
        }
        return scope
    }

    private fun recordWorkerThread() {
        val threadName = Thread.currentThread().name
        val onMainThread = try {
            Looper.myLooper() == Looper.getMainLooper()
        } catch (_: Throwable) {
            false
        }
        _workerThreadName.value = if (onMainThread) "$threadName (main)" else threadName
    }

    companion object {
        const val ACTION_STOP_ENGINE = "com.example.chess.action.STOP_ENGINE"
        const val WORKER_THREAD_PREFIX = "ChessEngineServiceWorker"
    }
}
