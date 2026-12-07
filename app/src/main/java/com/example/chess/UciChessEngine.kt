package com.example.chess

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

/**
 * Pure-Kotlin UCI (Universal Chess Interface) engine implementing [ChessEngine].
 * Abstracts `initialize`, `position`, `go`, and `stop` so a Stockfish JNI wrapper
 * or native UCI binary transport can drop in without changing ViewModels.
 */
class UciChessEngine(
    private val lowMemoryMode: Boolean = false,
    initialAddonId: String = EngineAddonProfile.GAMEBIT_STANDARD.id,
    initialNnueWeights: NnueWeightsProfile? = null,
    initialThreads: Int = 1,
    initialHashMb: Int = if (lowMemoryMode) 8 else 16,
) : ChessEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var currentAddonId: String = initialAddonId
    private var currentNnueWeights: NnueWeightsProfile? = initialNnueWeights
    private var currentState: ChessBoardState = ChessBoardState.standard()
    private var searchJob: Job? = null

    var optionThreads: Int = initialThreads.coerceIn(1, 4)
        private set
    var optionHashMb: Int = initialHashMb.coerceIn(4, 64)
        private set
    var optionMultiPv: Int = if (lowMemoryMode) 1 else 3
        private set
    var optionOwnBook: Boolean = true
        private set
    var optionUseNnue: Boolean = initialNnueWeights != null
        private set
    var optionEvalFile: String = initialNnueWeights?.fileName ?: ""
        private set
    var optionEngineAddon: String = EngineAddonProfile.fromId(initialAddonId).id
        private set

    private var engine = buildSearchEngine()

    override val engineName: String
        get() = engine.engineName

    private fun buildSearchEngine(): KotlinChessSearchEngine = ChessEngine(
        lowMemoryMode = lowMemoryMode || optionHashMb <= 8,
        engineAddonId = optionEngineAddon,
        nnueWeights = if (optionUseNnue) currentNnueWeights else null,
        threads = optionThreads,
        hashMb = optionHashMb,
    )

    fun configure(
        engineAddonId: String,
        nnueWeights: NnueWeightsProfile?,
        useNnue: Boolean,
        threads: Int,
        hashMb: Int,
    ) {
        val nextAddon = EngineAddonProfile.fromId(engineAddonId).id
        val nextThreads = threads.coerceIn(1, 4)
        val nextHash = hashMb.coerceIn(4, 64)
        val nextEvalFile = nnueWeights?.fileName ?: ""
        if (optionEngineAddon == nextAddon &&
            currentNnueWeights == nnueWeights &&
            optionUseNnue == useNnue &&
            optionThreads == nextThreads &&
            optionHashMb == nextHash
        ) {
            return
        }
        currentAddonId = nextAddon
        optionEngineAddon = nextAddon
        currentNnueWeights = nnueWeights
        optionUseNnue = useNnue
        optionEvalFile = nextEvalFile
        optionThreads = nextThreads
        optionHashMb = nextHash
        engine = buildSearchEngine()
    }

    private val _outputLog = MutableStateFlow<List<String>>(emptyList())
    val outputLog: StateFlow<List<String>> = _outputLog.asStateFlow()
    override val rawOutputFlow: StateFlow<List<String>> = outputLog

    private val _evaluationFlow = MutableStateFlow<EngineEvaluation?>(null)
    override val evaluationFlow: StateFlow<EngineEvaluation?> = _evaluationFlow.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    override val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private val _isRunning = MutableStateFlow(true)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private fun emitLine(line: String) {
        _outputLog.value = (_outputLog.value + line).takeLast(120)
    }

    override suspend fun initialize(): Result<Unit> {
        val uciOut = sendCommand("uci")
        val readyOut = sendCommand("isready")
        return if (uciOut.any { it == "uciok" } && readyOut.any { it == "readyok" }) {
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException("UCI handshake failed"))
        }
    }

    override suspend fun position(fen: String, movesUci: List<String>) {
        val base = if (fen == "startpos") "startpos" else "fen $fen"
        val suffix = if (movesUci.isNotEmpty()) " moves ${movesUci.joinToString(" ")}" else ""
        sendCommand("position $base$suffix")
    }

    override suspend fun go(depth: Int, moveTimeMs: Long?, multiPv: Int): Flow<EngineEvaluation> = flow {
        val clampedDepth = depth.coerceIn(1, 5)
        val clampedMultiPv = multiPv.coerceIn(1, 3)
        val timeLimit = (moveTimeMs ?: 1800L).coerceIn(150L, 6000L)
        if (optionMultiPv != clampedMultiPv) {
            sendCommand("setoption name MultiPV value $clampedMultiPv")
        }
        searchJob?.cancelAndJoin()
        _isSearching.value = true
        val snapshot = currentState
        var lastBestMove = "0000"
        try {
            engine.analyzeStream(
                state = snapshot,
                maxDepth = clampedDepth,
                multiPv = clampedMultiPv,
                timeLimitMs = timeLimit,
            ).collect { lines ->
                lines.forEach { line ->
                    val scoreStr = if (line.mateIn != null) "mate ${line.mateIn}" else "cp ${line.scoreCp}"
                    val pvUci = line.pvMoves.joinToString(" ") { it.uci }
                    emitLine("info depth ${line.depth} multipv ${line.multipvRank} score $scoreStr nodes ${line.nodes} nps ${line.nps} pv $pvUci")
                }
                val top = lines.firstOrNull()
                if (top != null) {
                    top.pvMoves.firstOrNull()?.uci?.let { lastBestMove = it }
                    val eval = EngineEvaluation(
                        centipawnScore = top.scoreCp,
                        mateIn = top.mateIn,
                        bestMoveUci = top.pvMoves.firstOrNull()?.uci,
                        bestMoveSan = top.pvSan.firstOrNull(),
                        depth = top.depth,
                        nodes = top.nodes,
                        nps = top.nps,
                        pvUci = top.pvMoves.map { it.uci },
                        pvSan = top.pvSan,
                        lines = lines,
                    )
                    _evaluationFlow.value = eval
                    emit(eval)
                }
            }
        } finally {
            _isSearching.value = false
            emitLine("bestmove $lastBestMove")
        }
    }.flowOn(Dispatchers.Default)

    override suspend fun stop() {
        sendCommand("stop")
    }

    override suspend fun shutdown() {
        sendCommand("quit")
    }

    suspend fun sendCommand(rawCommand: String): List<String> {
        val cmd = rawCommand.trim()
        if (cmd.isEmpty()) return emptyList()
        if (!_isRunning.value && cmd != "uci") {
            restartEngine()
        }
        val tokens = cmd.split(Regex("\\s+"))
        val emitted = mutableListOf<String>()
        fun out(line: String) {
            emitted.add(line)
            emitLine(line)
        }

        when (tokens[0]) {
            "uci" -> {
                val activeProfile = EngineAddonProfile.fromId(optionEngineAddon)
                out("id name ${activeProfile.displayName} (UCI)")
                out("id author Gamebit Project (Pure Kotlin)")
                out("option name Threads type spin default $optionThreads min 1 max 4")
                out("option name Hash type spin default $optionHashMb min 4 max 64")
                out("option name MultiPV type spin default $optionMultiPv min 1 max 3")
                out("option name OwnBook type check default $optionOwnBook")
                out("option name Use NNUE type check default $optionUseNnue")
                out("option name EvalFile type string default ${optionEvalFile.ifBlank { "<internal>" }}")
                out("option name EngineAddon type combo default $optionEngineAddon var gamebit_standard var stockfish_nnue var maia_human")
                out("uciok")
            }
            "isready" -> {
                out("readyok")
            }
            "ucinewgame" -> {
                searchJob?.cancelAndJoin()
                currentState = ChessBoardState.standard()
                engine = buildSearchEngine()
                out("info string new game initialized ($optionEngineAddon)")
            }
            "setoption" -> {
                val nameIdx = tokens.indexOf("name")
                val valIdx = tokens.indexOf("value")
                if (nameIdx >= 0 && valIdx > nameIdx) {
                    val optName = tokens.subList(nameIdx + 1, valIdx).joinToString(" ").lowercase()
                    val optVal = tokens.subList(valIdx + 1, tokens.size).joinToString(" ")
                    when (optName) {
                        "threads" -> {
                            optionThreads = optVal.toIntOrNull()?.coerceIn(1, 4) ?: optionThreads
                            engine = buildSearchEngine()
                        }
                        "hash" -> {
                            optionHashMb = optVal.toIntOrNull()?.coerceIn(4, 64) ?: optionHashMb
                            engine = buildSearchEngine()
                        }
                        "multipv" -> optionMultiPv = optVal.toIntOrNull()?.coerceIn(1, 3) ?: optionMultiPv
                        "ownbook" -> optionOwnBook = optVal.equals("true", ignoreCase = true)
                        "use nnue" -> {
                            optionUseNnue = optVal.equals("true", ignoreCase = true)
                            engine = buildSearchEngine()
                        }
                        "evalfile" -> {
                            optionEvalFile = optVal
                        }
                        "engineaddon" -> {
                            optionEngineAddon = EngineAddonProfile.fromId(optVal.lowercase()).id
                            engine = buildSearchEngine()
                        }
                    }
                    out("info string setoption $optName = $optVal")
                }
            }
            "position" -> {
                parsePositionCommand(tokens)
                out("info string position loaded (${currentState.sideToMove.name.lowercase()} to move)")
            }
            "go" -> {
                val depthIdx = tokens.indexOf("depth")
                val moveTimeIdx = tokens.indexOf("movetime")
                val infinite = "infinite" in tokens
                val targetDepth = if (depthIdx >= 0) tokens.getOrNull(depthIdx + 1)?.toIntOrNull()?.coerceIn(1, 5) ?: 3 else if (infinite) 4 else 3
                val timeLimit = if (moveTimeIdx >= 0) tokens.getOrNull(moveTimeIdx + 1)?.toLongOrNull()?.coerceIn(150L, 6000L) ?: 1500L else if (infinite) 4500L else 1800L

                searchJob?.cancelAndJoin()
                _isSearching.value = true
                var lastBestMove = "0000"
                val snapshot = currentState
                val job = scope.launch {
                    try {
                        engine.analyzeStream(
                            state = snapshot,
                            maxDepth = targetDepth,
                            multiPv = optionMultiPv,
                            timeLimitMs = timeLimit,
                        ).collect { lines ->
                            lines.forEach { line ->
                                val scoreStr = if (line.mateIn != null) "mate ${line.mateIn}" else "cp ${line.scoreCp}"
                                val pvUci = line.pvMoves.joinToString(" ") { it.uci }
                                out("info depth ${line.depth} multipv ${line.multipvRank} score $scoreStr nodes ${line.nodes} nps ${line.nps} pv $pvUci")
                            }
                            lines.firstOrNull()?.let { top ->
                                top.pvMoves.firstOrNull()?.uci?.let { lastBestMove = it }
                                _evaluationFlow.value = EngineEvaluation(
                                    centipawnScore = top.scoreCp,
                                    mateIn = top.mateIn,
                                    bestMoveUci = top.pvMoves.firstOrNull()?.uci,
                                    bestMoveSan = top.pvSan.firstOrNull(),
                                    depth = top.depth,
                                    nodes = top.nodes,
                                    nps = top.nps,
                                    pvUci = top.pvMoves.map { it.uci },
                                    pvSan = top.pvSan,
                                    lines = lines,
                                )
                            }
                        }
                    } finally {
                        _isSearching.value = false
                        out("bestmove $lastBestMove")
                    }
                }
                searchJob = job
                if (!infinite) {
                    job.join()
                }
            }
            "stop" -> {
                searchJob?.cancelAndJoin()
                _isSearching.value = false
            }
            "quit" -> {
                searchJob?.cancelAndJoin()
                _isSearching.value = false
                _isRunning.value = false
                out("info string engine stopped")
            }
            else -> {
                out("info string unknown command: $cmd")
            }
        }
        return emitted
    }

    fun restartEngine() {
        searchJob?.cancel()
        engine = buildSearchEngine()
        _isRunning.value = true
        _isSearching.value = false
        emitLine("info string engine restarted cleanly")
    }

    fun clearLog() {
        _outputLog.value = emptyList()
    }

    private fun parsePositionCommand(tokens: List<String>) {
        if (tokens.size < 2) return
        val movesIdx = tokens.indexOf("moves")
        var state = when (tokens[1]) {
            "startpos" -> ChessBoardState.standard()
            "fen" -> {
                val endIdx = if (movesIdx >= 0) movesIdx else tokens.size
                val fen = tokens.subList(2, endIdx).joinToString(" ")
                ChessBoardState.fromFen(fen).getOrDefault(ChessBoardState.standard())
            }
            else -> ChessBoardState.standard()
        }
        if (movesIdx >= 0 && movesIdx + 1 < tokens.size) {
            for (uci in tokens.subList(movesIdx + 1, tokens.size)) {
                val legal = MoveGenerator.legalMoves(state)
                val match = legal.firstOrNull { it.uci == uci.lowercase() } ?: break
                state = MoveGenerator.applyMoveUnchecked(state, match)
            }
        }
        currentState = state
    }
}
