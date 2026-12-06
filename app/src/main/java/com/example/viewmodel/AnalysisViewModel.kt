package com.example.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.chess.ChessBoardState
import com.example.chess.ChessEngine
import com.example.chess.ChessVariant
import com.example.chess.EngineEvaluation
import com.example.chess.EngineLine
import com.example.chess.Move
import com.example.chess.MoveGenerator
import com.example.chess.UciChessEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Focused analysis ViewModel that manages the chess board state and exposes
 * reactive engine evaluation flows (centipawn score, mate distance, best move, PV)
 * backed by the abstract [ChessEngine] interface (`initialize`, `position`, `go`, `stop`).
 */
class AnalysisViewModel(
    private val engine: ChessEngine = UciChessEngine(),
    private val autoAnalyzeOnBoardChange: Boolean = true,
) : ViewModel() {

    private data class BoardSnapshot(
        val state: ChessBoardState,
        val lastMove: Move?,
        val san: String?,
    )

    private val historyStack = mutableListOf(
        BoardSnapshot(
            state = ChessBoardState.standard(),
            lastMove = null,
            san = null,
        ),
    )

    private val _boardState = MutableStateFlow(ChessBoardState.standard())
    val boardState: StateFlow<ChessBoardState> = _boardState.asStateFlow()

    private val _legalMoves = MutableStateFlow(MoveGenerator.legalMoves(ChessBoardState.standard()))
    val legalMoves: StateFlow<List<Move>> = _legalMoves.asStateFlow()

    private val _moveHistorySan = MutableStateFlow<List<String>>(emptyList())
    val moveHistorySan: StateFlow<List<String>> = _moveHistorySan.asStateFlow()

    private val _moveHistoryUci = MutableStateFlow<List<String>>(emptyList())
    val moveHistoryUci: StateFlow<List<String>> = _moveHistoryUci.asStateFlow()

    private val _lastMove = MutableStateFlow<Move?>(null)
    val lastMove: StateFlow<Move?> = _lastMove.asStateFlow()

    private val _flipped = MutableStateFlow(false)
    val flipped: StateFlow<Boolean> = _flipped.asStateFlow()

    private val _engineReady = MutableStateFlow(false)
    val engineReady: StateFlow<Boolean> = _engineReady.asStateFlow()

    private val _isAnalyzing = MutableStateFlow(false)
    val isAnalyzing: StateFlow<Boolean> = _isAnalyzing.asStateFlow()

    private val _evaluation = MutableStateFlow<EngineEvaluation?>(null)
    val evaluation: StateFlow<EngineEvaluation?> = _evaluation.asStateFlow()

    private val _centipawnScore = MutableStateFlow<Int?>(null)
    val centipawnScore: StateFlow<Int?> = _centipawnScore.asStateFlow()

    private val _mateIn = MutableStateFlow<Int?>(null)
    val mateIn: StateFlow<Int?> = _mateIn.asStateFlow()

    private val _bestMove = MutableStateFlow<String?>(null)
    val bestMove: StateFlow<String?> = _bestMove.asStateFlow()

    private val _bestMoveSan = MutableStateFlow<String?>(null)
    val bestMoveSan: StateFlow<String?> = _bestMoveSan.asStateFlow()

    private val _principalVariation = MutableStateFlow<List<String>>(emptyList())
    val principalVariation: StateFlow<List<String>> = _principalVariation.asStateFlow()

    private val _engineLines = MutableStateFlow<List<EngineLine>>(emptyList())
    val engineLines: StateFlow<List<EngineLine>> = _engineLines.asStateFlow()

    private val _engineDepth = MutableStateFlow(0)
    val engineDepth: StateFlow<Int> = _engineDepth.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private var searchJob: Job? = null
    private var preferredDepth: Int = 3
    private var preferredMultiPv: Int = 3

    init {
        initializeEngine()
    }

    fun initializeEngine() {
        viewModelScope.launch(Dispatchers.Default) {
            engine.initialize().fold(
                onSuccess = {
                    _engineReady.value = true
                    _errorMessage.value = null
                },
                onFailure = { err ->
                    _engineReady.value = false
                    _errorMessage.value = err.message ?: "Failed to initialize chess engine"
                },
            )
        }
    }

    fun playMove(move: Move): Boolean {
        val current = _boardState.value
        val legal = _legalMoves.value
        val matched = legal.firstOrNull {
            it.from == move.from &&
                it.to == move.to &&
                it.promotion == move.promotion &&
                it.dropPieceType == move.dropPieceType
        } ?: return false

        val san = MoveGenerator.toSan(current, matched, legal)
        val nextState = MoveGenerator.applyMoveUnchecked(current, matched)
        historyStack.add(BoardSnapshot(state = nextState, lastMove = matched, san = san))
        publishCurrentSnapshot()

        if (autoAnalyzeOnBoardChange) {
            startAnalysis(depth = preferredDepth, multiPv = preferredMultiPv)
        }
        return true
    }

    fun playUciMove(uci: String): Boolean {
        val normalized = uci.trim().lowercase()
        val matched = _legalMoves.value.firstOrNull { it.uci.equals(normalized, ignoreCase = true) }
            ?: return false
        return playMove(matched)
    }

    fun undoMove(): Boolean {
        if (historyStack.size <= 1) return false
        historyStack.removeAt(historyStack.lastIndex)
        publishCurrentSnapshot()
        if (autoAnalyzeOnBoardChange) {
            startAnalysis(depth = preferredDepth, multiPv = preferredMultiPv)
        }
        return true
    }

    fun loadFen(fen: String, variant: ChessVariant = ChessVariant.STANDARD): Boolean {
        return ChessBoardState.fromFen(fen, variant).fold(
            onSuccess = { parsed ->
                historyStack.clear()
                historyStack.add(BoardSnapshot(state = parsed, lastMove = null, san = null))
                publishEvaluation(null)
                _errorMessage.value = null
                publishCurrentSnapshot()
                if (autoAnalyzeOnBoardChange) {
                    startAnalysis(depth = preferredDepth, multiPv = preferredMultiPv)
                }
                true
            },
            onFailure = { err ->
                _errorMessage.value = err.message ?: "Invalid FEN"
                false
            },
        )
    }

    fun resetBoard() {
        historyStack.clear()
        val standard = ChessBoardState.standard()
        historyStack.add(BoardSnapshot(state = standard, lastMove = null, san = null))
        publishEvaluation(null)
        _errorMessage.value = null
        publishCurrentSnapshot()
        if (autoAnalyzeOnBoardChange) {
            startAnalysis(depth = preferredDepth, multiPv = preferredMultiPv)
        }
    }

    fun toggleFlip() {
        _flipped.value = !_flipped.value
    }

    fun startAnalysis(
        depth: Int = preferredDepth,
        moveTimeMs: Long? = null,
        multiPv: Int = preferredMultiPv,
    ) {
        preferredDepth = depth.coerceIn(1, 5)
        preferredMultiPv = multiPv.coerceIn(1, 3)

        searchJob?.cancel()
        val fenSnapshot = _boardState.value.toFen()
        searchJob = viewModelScope.launch(Dispatchers.Default) {
            _isAnalyzing.value = true
            try {
                if (!_engineReady.value) {
                    engine.initialize().onSuccess { _engineReady.value = true }
                }
                engine.position(fen = fenSnapshot)
                engine.go(depth = preferredDepth, moveTimeMs = moveTimeMs, multiPv = preferredMultiPv)
                    .collect { eval ->
                        publishEvaluation(eval)
                    }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _errorMessage.value = e.message ?: "Analysis error"
            } finally {
                _isAnalyzing.value = false
            }
        }
    }

    fun stopAnalysis() {
        searchJob?.cancel()
        searchJob = null
        viewModelScope.launch(Dispatchers.Default) {
            engine.stop()
            _isAnalyzing.value = false
        }
    }

    private fun publishEvaluation(eval: EngineEvaluation?) {
        _evaluation.value = eval
        _centipawnScore.value = eval?.centipawnScore
        _mateIn.value = eval?.mateIn
        _bestMove.value = eval?.bestMoveUci
        _bestMoveSan.value = eval?.bestMoveSan
        _principalVariation.value = eval?.pvSan?.ifEmpty { eval.pvUci } ?: emptyList()
        _engineLines.value = eval?.lines ?: emptyList()
        _engineDepth.value = eval?.depth ?: 0
    }

    private fun publishCurrentSnapshot() {
        val top = historyStack.last()
        _boardState.value = top.state
        _legalMoves.value = MoveGenerator.legalMoves(top.state)
        _lastMove.value = top.lastMove
        _moveHistorySan.value = historyStack.drop(1).mapNotNull { it.san }
        _moveHistoryUci.value = historyStack.drop(1).mapNotNull { it.lastMove?.uci }
    }

    override fun onCleared() {
        searchJob?.cancel()
        viewModelScope.launch(Dispatchers.Default) {
            engine.shutdown()
        }
        super.onCleared()
    }
}
