package com.example.viewmodel

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.chess.BoardArrow
import com.example.chess.BookMoveStat
import com.example.chess.ChessBoardState
import com.example.chess.ChessEngine
import com.example.chess.ChessEngineService
import com.example.chess.ChessVariant
import com.example.chess.EndgameClassification
import com.example.chess.EndgameClassifier
import com.example.chess.EngineAddonProfile
import com.example.chess.EngineEvaluation
import com.example.chess.EngineLine
import com.example.chess.EngineServiceState
import com.example.chess.GambitMatch
import com.example.chess.GameReviewReport
import com.example.chess.KotlinChessSearchEngine
import com.example.chess.Move
import com.example.chess.MoveGenerator
import com.example.chess.MoveNode
import com.example.chess.NnueAddonManager
import com.example.chess.NnueWeightsProfile
import com.example.chess.OpeningBook
import com.example.chess.OpeningMatch
import com.example.chess.PgnParser
import com.example.chess.Square
import com.example.chess.UciChessEngine
import com.example.data.local.AppSettings
import com.example.data.local.ChessPuzzleEntity
import com.example.data.local.CustomPuzzleEntity
import com.example.data.local.LocalChessRepository
import com.example.data.local.LocalGameEntity
import com.example.data.local.LocalStudyEntity
import com.example.data.local.StudyChapter
import com.example.data.remote.CloudStockfishResult
import com.example.data.remote.ExternalChessApis
import com.example.data.remote.ExternalExplorerResult
import com.example.data.remote.ExternalTablebaseResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

data class AnalysisUiState(
    val rootNode: MoveNode = MoveNode(state = ChessBoardState.standard(), move = null, san = ""),
    val currentNode: MoveNode = rootNode,
    val legalMoves: List<Move> = MoveGenerator.legalMoves(ChessBoardState.standard()),
    val flipped: Boolean = false,
    val engineEnabled: Boolean = false,
    val engineLines: List<EngineLine> = emptyList(),
    val threatMove: Move? = null,
    val localBookMoves: List<BookMoveStat> = emptyList(),
    val externalExplorer: ExternalExplorerResult? = null,
    val externalExplorerLoading: Boolean = false,
    val tablebaseResult: ExternalTablebaseResult? = null,
    val openingMatch: OpeningMatch? = null,
    val gambitMatch: GambitMatch? = null,
    val endgameClassification: EndgameClassification? = null,
    val coachInsight: String = "",
    val isAutoPlaying: Boolean = false,
    val autoplaySpeedMs: Long = 900L,
    val autoplayMultiplier: Float = 1.0f,
    val reviewReport: GameReviewReport? = null,
    val isReviewing: Boolean = false,
    val statusBanner: String = "",
    val errorText: String? = null,
    val arrows: List<BoardArrow> = emptyList(),
    val userArrows: List<BoardArrow> = emptyList(),
    val userCircleSquares: Set<Square> = emptySet(),
    val uciOutput: List<String> = emptyList(),
    val uciRunning: Boolean = true,
    val engineServiceState: EngineServiceState = EngineServiceState.IDLE,
    val isEngineServiceBound: Boolean = false,
    val engineWorkerThread: String = "Background Worker",
    val cloudEval: CloudStockfishResult? = null,
    val cloudEvalLoading: Boolean = false,
)

class AnalysisAndReviewViewModel(
    private val localRepo: LocalChessRepository,
    private val externalApis: ExternalChessApis,
    private val appContext: Context? = null,
) : ViewModel() {
    private val _uiState = MutableStateFlow(AnalysisUiState())
    val uiState: StateFlow<AnalysisUiState> = _uiState.asStateFlow()

    val evaluationFlow: StateFlow<EngineEvaluation?> = _uiState
        .map { st ->
            val top = st.engineLines.firstOrNull() ?: return@map null
            EngineEvaluation(
                centipawnScore = top.scoreCp,
                mateIn = top.mateIn,
                bestMoveUci = top.pvMoves.firstOrNull()?.uci,
                bestMoveSan = top.pvSan.firstOrNull(),
                depth = top.depth,
                nodes = top.nodes,
                nps = top.nps,
                pvUci = top.pvMoves.map { it.uci },
                pvSan = top.pvSan,
                lines = st.engineLines,
            )
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val centipawnScore: StateFlow<Int?> = evaluationFlow
        .map { it?.centipawnScore }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val bestMove: StateFlow<String?> = evaluationFlow
        .map { it?.bestMoveUci }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val fallbackUciEngine = UciChessEngine()
    private var engineJob: Job? = null
    private var autoplayJob: Job? = null
    private var serviceCollectorJobs: List<Job> = emptyList()
    private var currentSettings = AppSettings()
    private var cachedNnueKey: Triple<Boolean, String, String>? = null
    private var cachedNnueProfile: NnueWeightsProfile? = null

    private var boundService: ChessEngineService? = null
    private var serviceBoundRequested = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val localBinder = service as? ChessEngineService.LocalBinder ?: return
            val engineService = localBinder.getService()
            boundService = engineService
            applyEngineConfiguration()
            _uiState.update { it.copy(isEngineServiceBound = true) }
            attachServiceCollectors(engineService)
            if (_uiState.value.engineEnabled) {
                engineJob?.cancel()
                startEngineForCurrentNode()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            clearServiceCollectors()
            boundService = null
            _uiState.update {
                it.copy(
                    isEngineServiceBound = false,
                    engineServiceState = EngineServiceState.STOPPED,
                )
            }
        }
    }

    init {
        refreshDerivedForNode(_uiState.value.rootNode)
        bindEngineServiceIfPossible()
        viewModelScope.launch {
            fallbackUciEngine.outputLog.collect { log ->
                if (boundService == null) {
                    _uiState.update { it.copy(uciOutput = log) }
                }
            }
        }
        viewModelScope.launch {
            fallbackUciEngine.isRunning.collect { running ->
                if (boundService == null) {
                    _uiState.update { it.copy(uciRunning = running) }
                }
            }
        }
    }

    private fun bindEngineServiceIfPossible() {
        val ctx = appContext?.applicationContext ?: return
        if (serviceBoundRequested) return
        val intent = Intent(ctx, ChessEngineService::class.java)
        try {
            serviceBoundRequested = ctx.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        } catch (_: Throwable) {
            serviceBoundRequested = false
        }
    }

    private fun attachServiceCollectors(engineService: ChessEngineService) {
        clearServiceCollectors()
        serviceCollectorJobs = listOf(
            viewModelScope.launch {
                engineService.engineLines.collect { lines ->
                    val state = _uiState.value.currentNode.state
                    val arrows = buildAnalysisArrows(
                        bestLine = lines.firstOrNull(),
                        threatMove = engineService.threatMove.value,
                    )
                    _uiState.update {
                        it.copy(
                            engineLines = lines,
                            arrows = if (it.engineEnabled) arrows else emptyList(),
                        )
                    }
                    if (lines.isNotEmpty()) {
                        val coach = withContext(Dispatchers.Default) {
                            ChessEngine(currentSettings.lowMemoryMode).explainCurrentPosition(state, lines.firstOrNull())
                        }
                        _uiState.update { it.copy(coachInsight = coach) }
                    }
                }
            },
            viewModelScope.launch {
                engineService.threatMove.collect { threat ->
                    if (_uiState.value.engineEnabled) {
                        val arrows = buildAnalysisArrows(
                            bestLine = _uiState.value.engineLines.firstOrNull(),
                            threatMove = threat,
                        )
                        _uiState.update { it.copy(threatMove = threat, arrows = arrows) }
                    }
                }
            },
            viewModelScope.launch {
                engineService.uciOutput.collect { log ->
                    _uiState.update { it.copy(uciOutput = log) }
                }
            },
            viewModelScope.launch {
                engineService.isEngineRunning.collect { running ->
                    _uiState.update { it.copy(uciRunning = running) }
                }
            },
            viewModelScope.launch {
                engineService.serviceState.collect { st ->
                    _uiState.update { it.copy(engineServiceState = st) }
                }
            },
            viewModelScope.launch {
                engineService.workerThreadName.collect { thread ->
                    _uiState.update { it.copy(engineWorkerThread = thread) }
                }
            },
        )
    }

    private fun clearServiceCollectors() {
        serviceCollectorJobs.forEach { it.cancel() }
        serviceCollectorJobs = emptyList()
    }

    private fun buildAnalysisArrows(bestLine: EngineLine?, threatMove: Move?): List<BoardArrow> {
        val arrows = mutableListOf<BoardArrow>()
        if (currentSettings.showBestMoveArrow) {
            bestLine?.pvMoves?.firstOrNull()?.let { best ->
                arrows.add(BoardArrow(best.from, best.to, 0xCC10B981))
            }
        }
        if (currentSettings.showThreatArrow && threatMove != null) {
            arrows.add(BoardArrow(threatMove.from, threatMove.to, 0xCCEF4444))
        }
        return arrows
    }

    fun updateSettings(settings: AppSettings) {
        val prevKey = cachedNnueKey
        val nextKey = Triple(settings.nnueAddonEnabled, settings.nnueAddonFilePath, settings.nnueAddonInfo)
        currentSettings = settings
        if (nextKey != prevKey) {
            cachedNnueKey = nextKey
            if (settings.nnueAddonEnabled && settings.nnueAddonFilePath.isNotBlank()) {
                viewModelScope.launch(Dispatchers.IO) {
                    cachedNnueProfile = NnueAddonManager.loadInstalledProfile(
                        internalPath = settings.nnueAddonFilePath,
                        fileName = settings.nnueAddonFileName,
                    )
                    applyEngineConfiguration()
                }
            } else {
                cachedNnueProfile = null
                applyEngineConfiguration()
            }
        } else {
            applyEngineConfiguration()
        }
    }

    private fun applyEngineConfiguration() {
        val activeNnue = if (currentSettings.nnueAddonEnabled) cachedNnueProfile else null
        boundService?.updateEngineConfiguration(
            lowMemory = currentSettings.lowMemoryMode,
            addonId = currentSettings.preferredEngineId,
            nnueProfile = activeNnue,
            useNnue = currentSettings.nnueAddonEnabled,
            threadsCount = currentSettings.engineThreads,
            hashMemoryMb = currentSettings.engineHashMb,
        )
        fallbackUciEngine.configure(
            engineAddonId = currentSettings.preferredEngineId,
            nnueWeights = activeNnue,
            useNnue = currentSettings.nnueAddonEnabled,
            threads = currentSettings.engineThreads,
            hashMb = currentSettings.engineHashMb,
        )
    }

    private fun buildSearchEngine(): KotlinChessSearchEngine {
        val activeNnue = if (currentSettings.nnueAddonEnabled) cachedNnueProfile else null
        return ChessEngine(
            lowMemoryMode = currentSettings.lowMemoryMode,
            engineAddonId = currentSettings.preferredEngineId,
            nnueWeights = activeNnue,
            threads = currentSettings.engineThreads,
            hashMb = currentSettings.engineHashMb,
        )
    }

    fun stopEngine() {
        engineJob?.cancel()
        engineJob = null
        boundService?.stopAnalysis()
        autoplayJob?.cancel()
        autoplayJob = null
        _uiState.update { it.copy(engineEnabled = false, isAutoPlaying = false, arrows = emptyList()) }
    }

    fun toggleEngine() {
        val next = !_uiState.value.engineEnabled
        _uiState.update { it.copy(engineEnabled = next) }
        if (next) startEngineForCurrentNode() else stopEngine()
    }

    fun runUciCommand(command: String) {
        val svc = boundService
        if (svc != null) {
            svc.sendUciCommand(command)
        } else {
            viewModelScope.launch(Dispatchers.Default) {
                fallbackUciEngine.sendCommand(command)
            }
        }
    }

    fun runUciBenchmarkHere() {
        val fen = _uiState.value.currentNode.state.toFen()
        val multiPv = currentSettings.engineMultiPv
        val depth = currentSettings.engineDepth.coerceIn(1, 4)
        val svc = boundService
        if (svc != null) {
            svc.sendUciCommand("uci")
            svc.sendUciCommand("setoption name MultiPV value $multiPv")
            svc.sendUciCommand("position fen $fen")
            svc.sendUciCommand("go depth $depth")
        } else {
            viewModelScope.launch(Dispatchers.Default) {
                fallbackUciEngine.sendCommand("uci")
                fallbackUciEngine.sendCommand("setoption name MultiPV value $multiPv")
                fallbackUciEngine.sendCommand("position fen $fen")
                fallbackUciEngine.sendCommand("go depth $depth")
            }
        }
    }

    fun restartUciEngine() {
        val svc = boundService
        if (svc != null) {
            svc.restartEngineProcess()
        } else {
            fallbackUciEngine.restartEngine()
        }
        _uiState.update { it.copy(statusBanner = "Engine service process restarted") }
    }

    fun stopEngineServiceProcess() {
        engineJob?.cancel()
        engineJob = null
        boundService?.stopEngineProcess()
        _uiState.update {
            it.copy(
                engineEnabled = false,
                arrows = emptyList(),
                statusBanner = "Engine process stopped cleanly",
            )
        }
    }

    fun toggleUserCircle(square: Square) {
        if (!currentSettings.allowBoardArrows) return
        _uiState.update { st ->
            val next = if (square in st.userCircleSquares) st.userCircleSquares - square else st.userCircleSquares + square
            st.copy(userCircleSquares = next)
        }
    }

    fun toggleUserArrow(from: Square, to: Square) {
        if (!currentSettings.allowBoardArrows || from == to) return
        _uiState.update { st ->
            val exists = st.userArrows.any { it.from == from && it.to == to }
            val next = if (exists) {
                st.userArrows.filterNot { it.from == from && it.to == to }
            } else {
                st.userArrows + BoardArrow(from, to, 0xCC3B82F6)
            }
            st.copy(userArrows = next)
        }
    }

    fun clearUserAnnotations() {
        _uiState.update { it.copy(userArrows = emptyList(), userCircleSquares = emptySet()) }
    }

    fun saveCurrentPositionAsPuzzle(
        title: String,
        solutionMoveUci: String,
        theme: String,
        rating: Int,
        hint: String = "Find the best tactical move from this position.",
    ) {
        val state = _uiState.value.currentNode.state
        val fen = state.toFen()
        val sol = solutionMoveUci.trim().ifBlank {
            _uiState.value.engineLines.firstOrNull()?.pvMoves?.firstOrNull()?.uci ?: ""
        }
        if (sol.isBlank()) {
            _uiState.update { it.copy(errorText = "Provide a solution move or run Engine to auto-fill Best Move.") }
            return
        }
        viewModelScope.launch {
            val puzzle = ChessPuzzleEntity(
                id = "custom_${UUID.randomUUID().toString().take(12)}",
                title = title.trim().ifBlank { "Custom Tactic" },
                fen = fen,
                solutionMoves = sol,
                difficultyRating = rating.coerceIn(400, 3000),
                themes = theme.ifBlank { "Custom" },
                hint = hint,
                explanation = "Created from Analysis / Board Editor ($sol).",
                source = "custom",
            )
            localRepo.savePuzzle(puzzle)
            _uiState.update { it.copy(statusBanner = "Saved '${puzzle.title}' to Room Puzzle Collection!") }
        }
    }

    fun toggleFlip() {
        _uiState.update { it.copy(flipped = !it.flipped) }
    }

    fun playMove(move: Move) {
        val node = _uiState.value.currentNode
        val legal = MoveGenerator.legalMoves(node.state)
        val valid = legal.firstOrNull {
            it.from == move.from && it.to == move.to && it.promotion == move.promotion && it.dropPieceType == move.dropPieceType
        } ?: return
        val san = MoveGenerator.toSan(node.state, valid, legal)
        val nextState = MoveGenerator.applyMoveUnchecked(node.state, valid)
        val child = node.addOrGetChild(valid, san, nextState)
        selectNode(child)
    }

    fun selectNode(node: MoveNode) {
        refreshDerivedForNode(node)
        if (_uiState.value.engineEnabled) {
            startEngineForCurrentNode()
        }
    }

    fun stepBack() {
        _uiState.value.currentNode.parent?.let { selectNode(it) }
    }

    fun stepForward() {
        _uiState.value.currentNode.children.firstOrNull()?.let { selectNode(it) }
    }

    fun jumpToStart() {
        selectNode(_uiState.value.rootNode)
    }

    fun jumpToEnd() {
        var n = _uiState.value.currentNode
        while (n.children.isNotEmpty()) n = n.children.first()
        selectNode(n)
    }

    fun jumpToPly(ply: Int) {
        val line = _uiState.value.rootNode.mainLine()
        if (ply <= 0) {
            jumpToStart()
        } else {
            line.getOrNull((ply - 1).coerceIn(0, line.lastIndex))?.let { selectNode(it) }
        }
    }

    fun setAutoplaySpeed(multiplier: Float) {
        val clamped = when {
            multiplier <= 0.6f -> 0.5f
            multiplier >= 1.8f -> 2.0f
            else -> 1.0f
        }
        val speedMs = when (clamped) {
            0.5f -> 1800L
            2.0f -> 450L
            else -> 900L
        }
        val wasPlaying = _uiState.value.isAutoPlaying
        _uiState.update { it.copy(autoplayMultiplier = clamped, autoplaySpeedMs = speedMs) }
        if (wasPlaying) {
            autoplayJob?.cancel()
            _uiState.update { it.copy(isAutoPlaying = false) }
            toggleAutoplay()
        }
    }

    fun toggleAutoplay() {
        if (_uiState.value.isAutoPlaying) {
            autoplayJob?.cancel()
            _uiState.update { it.copy(isAutoPlaying = false) }
        } else {
            _uiState.update { it.copy(isAutoPlaying = true) }
            autoplayJob = viewModelScope.launch {
                while (true) {
                    delay(_uiState.value.autoplaySpeedMs)
                    val next = _uiState.value.currentNode.children.firstOrNull()
                    if (next == null) {
                        _uiState.update { it.copy(isAutoPlaying = false) }
                        break
                    }
                    selectNode(next)
                }
            }
        }
    }

    fun setComment(text: String) {
        _uiState.value.currentNode.comment = text
        _uiState.update { it.copy(statusBanner = "Comment updated on ${_uiState.value.currentNode.san.ifBlank { "root" }}") }
    }

    fun toggleNag(nag: Int) {
        val nags = _uiState.value.currentNode.nags
        if (nag in nags) nags.remove(nag) else nags.add(nag)
        _uiState.update { it.copy(statusBanner = "Annotation updated") }
    }

    fun loadFen(fen: String, variant: ChessVariant = ChessVariant.STANDARD): Boolean {
        val res = ChessBoardState.fromFen(fen, variant)
        return res.fold(
            onSuccess = { state ->
                val root = MoveNode(state = state, move = null, san = "")
                _uiState.update {
                    it.copy(
                        rootNode = root,
                        currentNode = root,
                        reviewReport = null,
                        errorText = null,
                        userArrows = emptyList(),
                        userCircleSquares = emptySet(),
                        statusBanner = "Loaded FEN position",
                    )
                }
                refreshDerivedForNode(root)
                true
            },
            onFailure = { err ->
                _uiState.update { it.copy(errorText = err.message ?: "Invalid FEN") }
                false
            },
        )
    }

    fun importPgn(pgn: String): Boolean {
        val res = PgnParser.parseMultiGamePgn(pgn)
        return res.fold(
            onSuccess = { games ->
                val first = games.first()
                var endNode = first.rootNode
                while (endNode.children.isNotEmpty()) endNode = endNode.children.first()
                _uiState.update {
                    it.copy(
                        rootNode = first.rootNode,
                        currentNode = endNode,
                        reviewReport = null,
                        errorText = null,
                        userArrows = emptyList(),
                        userCircleSquares = emptySet(),
                        statusBanner = "Imported PGN (${games.size} game${if (games.size > 1) "s" else ""})",
                    )
                }
                refreshDerivedForNode(endNode)
                true
            },
            onFailure = { err ->
                _uiState.update { it.copy(errorText = err.message ?: "Malformed PGN") }
                false
            },
        )
    }

    fun loadSavedGame(game: LocalGameEntity) {
        if (!importPgn(game.pgn)) {
            loadFen(game.initialFen)
        }
    }

    fun exportPgn(): String = PgnParser.exportPgn(
        root = _uiState.value.rootNode,
        headers = mapOf("Event" to "Gamebit Analysis", "FEN" to _uiState.value.rootNode.state.toFen()),
        result = "*",
    )

    fun runFullGameReview() {
        val mainMoves = _uiState.value.rootNode.mainLine().mapNotNull { it.move }
        if (mainMoves.isEmpty()) {
            _uiState.update { it.copy(errorText = "Play or import moves first to run Game Review.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isReviewing = true, errorText = null, statusBanner = "Analyzing ${mainMoves.size} moves in engine service...") }
            val initialState = _uiState.value.rootNode.state
            val useBook = currentSettings.openingBookEnabled
            val lowMem = currentSettings.lowMemoryMode
            val svc = boundService
            val report = if (svc != null) {
                svc.runFullGameReview(
                    initialState = initialState,
                    moves = mainMoves,
                    useOpeningBook = useBook,
                    lowMemoryModeOverride = lowMem,
                )
            } else {
                withContext(Dispatchers.Default) {
                    buildSearchEngine().reviewGame(
                        initialState = initialState,
                        moves = mainMoves,
                        useOpeningBook = useBook,
                    )
                }
            }

            // Attach evaluations and NAGs onto MoveNodes
            val nodes = _uiState.value.rootNode.mainLine()
            report.moves.forEachIndexed { idx, rm ->
                nodes.getOrNull(idx)?.let { node ->
                    node.evalCp = rm.evalAfterCp
                    if (rm.quality.nag > 0 && rm.quality.nag !in node.nags) {
                        node.nags.add(rm.quality.nag)
                    }
                }
            }

            // Convert blunders/mistakes into Learn-From-My-Mistakes custom drills
            report.moves.filter { it.isCriticalMoment && it.cpLoss >= 120 }.take(3).forEach { mistake ->
                localRepo.saveCustomPuzzle(
                    CustomPuzzleEntity(
                        id = "mistake_${mistake.fenBefore.hashCode()}",
                        title = "Fix Mistake (${mistake.san} -> ${mistake.bestMoveSan})",
                        fen = mistake.fenBefore,
                        solutionUci = mistake.bestMoveUci,
                        theme = "From My Games",
                        rating = 1350,
                    ),
                )
            }

            _uiState.update {
                it.copy(
                    isReviewing = false,
                    reviewReport = report,
                    statusBanner = "Review complete: W ${report.whiteAccuracy}% / B ${report.blackAccuracy}%",
                )
            }
        }
    }

    fun fetchOnlineExplorer(mastersOnly: Boolean) {
        val fen = _uiState.value.currentNode.state.toFen()
        viewModelScope.launch {
            _uiState.update { it.copy(externalExplorerLoading = true, errorText = null) }
            externalApis.queryOpeningExplorer(fen, mastersOnly).fold(
                onSuccess = { res ->
                    _uiState.update { it.copy(externalExplorer = res, externalExplorerLoading = false) }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            externalExplorerLoading = false,
                            errorText = "Explorer offline/unavailable: ${err.message}",
                        )
                    }
                },
            )
        }
    }

    fun queryEndgameTablebase() {
        val state = _uiState.value.currentNode.state
        val pieces = state.board.count { it != null }
        if (pieces > 7) {
            _uiState.update { it.copy(errorText = "Syzygy tablebase supports positions with 7 or fewer pieces (currently $pieces).") }
            return
        }
        viewModelScope.launch {
            externalApis.queryTablebase(state.toFen()).fold(
                onSuccess = { tb -> _uiState.update { it.copy(tablebaseResult = tb, errorText = null) } },
                onFailure = { err -> _uiState.update { it.copy(errorText = "Tablebase query failed: ${err.message}") } },
            )
        }
    }

    fun saveAsLocalStudy(title: String, description: String) {
        val pgn = exportPgn()
        val chapter = StudyChapter(
            title = title.ifBlank { "Main Line" },
            initialFen = _uiState.value.rootNode.state.toFen(),
            pgn = pgn,
            notes = _uiState.value.currentNode.comment,
        )
        viewModelScope.launch {
            localRepo.saveStudy(
                LocalStudyEntity(
                    id = UUID.randomUUID().toString(),
                    title = title.ifBlank { "Saved Study" },
                    description = description,
                    tags = _uiState.value.openingMatch?.eco ?: "Analysis",
                    chaptersJson = LocalChessRepository.encodeChapters(listOf(chapter)),
                ),
            )
            _uiState.update { it.copy(statusBanner = "Saved to Studies") }
        }
    }

    fun fetchCloudStockfishEval() {
        val fen = _uiState.value.currentNode.state.toFen()
        val multiPv = currentSettings.engineMultiPv.coerceIn(1, 3)
        viewModelScope.launch {
            _uiState.update { it.copy(cloudEvalLoading = true, errorText = null) }
            externalApis.queryCloudEval(fen, multiPv).fold(
                onSuccess = { res ->
                    _uiState.update {
                        it.copy(
                            cloudEval = res,
                            cloudEvalLoading = false,
                            statusBanner = "Lichess Cloud Stockfish depth ${res.depth} loaded",
                        )
                    }
                },
                onFailure = { err ->
                    val msg = if ((err.message ?: "").contains("404")) {
                        "Position not in Lichess Stockfish Cloud cache — use Local Engine."
                    } else {
                        "Cloud Stockfish unavailable: ${err.message}"
                    }
                    _uiState.update {
                        it.copy(
                            cloudEvalLoading = false,
                            errorText = msg,
                        )
                    }
                },
            )
        }
    }

    private fun refreshDerivedForNode(node: MoveNode) {
        val path = node.pathFromRoot().drop(1)
        val ucis = path.mapNotNull { it.move?.uci }
        val localBook = if (node.state.variant == ChessVariant.STANDARD && currentSettings.openingBookEnabled) {
            OpeningBook.getLocalBookMoves(node.state, ucis)
        } else emptyList()
        val opening = if (node.state.variant == ChessVariant.STANDARD && currentSettings.openingRecognitionEnabled) {
            OpeningBook.recognize(ucis)
        } else null
        val gambit = if (node.state.variant == ChessVariant.STANDARD && currentSettings.gambitRecognitionEnabled) {
            OpeningBook.recognizeGambit(ucis)
        } else null
        val endgame = if (currentSettings.endgameRecognitionEnabled) EndgameClassifier.classify(node.state) else null
        val coach = ChessEngine(currentSettings.lowMemoryMode).explainCurrentPosition(node.state, null)
        _uiState.update {
            it.copy(
                currentNode = node,
                legalMoves = MoveGenerator.legalMoves(node.state),
                localBookMoves = localBook,
                openingMatch = opening,
                gambitMatch = gambit,
                endgameClassification = endgame,
                coachInsight = coach,
                tablebaseResult = null,
                cloudEval = null,
                userArrows = emptyList(),
                userCircleSquares = emptySet(),
            )
        }
    }

    private fun startEngineForCurrentNode() {
        val state = _uiState.value.currentNode.state
        val maxDepth = if (currentSettings.lowMemoryMode) currentSettings.engineDepth.coerceAtMost(3) else currentSettings.engineDepth.coerceIn(1, 5)
        val multiPv = if (currentSettings.lowMemoryMode) 1 else currentSettings.engineMultiPv.coerceIn(1, 3)

        val svc = boundService
        if (svc != null) {
            engineJob?.cancel()
            applyEngineConfiguration()
            svc.startPositionAnalysis(
                state = state,
                maxDepth = maxDepth,
                multiPv = multiPv,
                includeThreatArrow = currentSettings.showThreatArrow,
            )
            return
        }

        engineJob?.cancel()
        val engine = buildSearchEngine()
        engineJob = viewModelScope.launch(Dispatchers.Default) {
            engine.analyzeStream(
                state = state,
                maxDepth = maxDepth,
                multiPv = multiPv,
            ).collect { lines ->
                val arrows = mutableListOf<BoardArrow>()
                if (currentSettings.showBestMoveArrow) {
                    lines.firstOrNull()?.pvMoves?.firstOrNull()?.let { best ->
                        arrows.add(BoardArrow(best.from, best.to, 0xCC10B981))
                    }
                }
                val threat = if (currentSettings.showThreatArrow) engine.computeOpponentThreat(state) else null
                if (threat != null) {
                    arrows.add(BoardArrow(threat.from, threat.to, 0xCCEF4444))
                }
                val coach = engine.explainCurrentPosition(state, lines.firstOrNull())
                _uiState.update {
                    it.copy(
                        engineLines = lines,
                        threatMove = threat,
                        arrows = arrows,
                        coachInsight = coach,
                    )
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopEngine()
        clearServiceCollectors()
        if (serviceBoundRequested) {
            try {
                appContext?.applicationContext?.unbindService(serviceConnection)
            } catch (_: IllegalArgumentException) {
            }
            serviceBoundRequested = false
        }
        boundService = null
    }
}

