package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.weight
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.chess.BoardArrow
import com.example.chess.BoardHighlight
import com.example.chess.ChessBoardState
import com.example.chess.Move
import com.example.chess.MoveGenerator
import com.example.chess.Piece
import com.example.chess.PieceColor
import com.example.chess.PieceType
import com.example.chess.Square
import com.example.data.local.AnimationMode
import com.example.ui.theme.BoardThemeColors
import com.example.ui.theme.ChessBoardThemes

@Composable
fun ChessBoard(
    state: ChessBoardState,
    onMoveSelected: (Move) -> Unit,
    modifier: Modifier = Modifier,
    legalMoves: List<Move> = remember(state) {
        MoveGenerator.legalMoves(state)
    },
    theme: BoardThemeColors = ChessBoardThemes.first(),
    flipped: Boolean = false,
    interactive: Boolean = true,
    allowBothSides: Boolean = true,
    humanSide: PieceColor = PieceColor.WHITE,
    showCoordinates: Boolean = true,
    showLegalMoves: Boolean = true,
    showLastMove: Boolean = true,
    autoQueen: Boolean = false,
    pieceStyleId: String = "classic",
    moveAnimation: Boolean = true,
    reducedAnimations: Boolean = false,
    animationMode: AnimationMode = AnimationMode.FULL,
    animationSpeed: Float = 1.0f,
    lastMove: Move? = null,
    premoveQueue: List<Move> = emptyList(),
    arrows: List<BoardArrow> = emptyList(),
    highlights: List<BoardHighlight> = emptyList(),
    onPremoveQueued: (Move) -> Unit = {},
) {
    ChessBoardView(
        state = state,
        legalMoves = legalMoves,
        theme = theme,
        modifier = modifier,
        flipped = flipped,
        interactive = interactive,
        allowBothSides = allowBothSides,
        humanSide = humanSide,
        showCoordinates = showCoordinates,
        showLegalMoves = showLegalMoves,
        showLastMove = showLastMove,
        autoQueen = autoQueen,
        pieceStyleId = pieceStyleId,
        moveAnimation = moveAnimation,
        reducedAnimations = reducedAnimations,
        animationMode = animationMode,
        animationSpeed = animationSpeed,
        lastMove = lastMove,
        premoveQueue = premoveQueue,
        arrows = arrows,
        highlights = highlights,
        onMoveSelected = onMoveSelected,
        onPremoveQueued = onPremoveQueued
    )
}

@Composable
fun ChessBoardView(
    state: ChessBoardState,
    legalMoves: List<Move>,
    theme: BoardThemeColors,
    modifier: Modifier = Modifier,
    flipped: Boolean = false,
    interactive: Boolean = true,
    allowBothSides: Boolean = true,
    humanSide: PieceColor = PieceColor.WHITE,
    showCoordinates: Boolean = true,
    showLegalMoves: Boolean = true,
    showLastMove: Boolean = true,
    autoQueen: Boolean = false,
    pieceStyleId: String = "classic",
    moveAnimation: Boolean = true,
    reducedAnimations: Boolean = false,
    animationMode: AnimationMode = AnimationMode.FULL,
    animationSpeed: Float = 1.0f,
    lastMove: Move? = null,
    premoveQueue: List<Move> = emptyList(),
    arrows: List<BoardArrow> = emptyList(),
    highlights: List<BoardHighlight> = emptyList(),
    onMoveSelected: (Move) -> Unit = {},
    onPremoveQueued: (Move) -> Unit = {}
) {
    var selectedSquare by remember(state.positionKey()) {
        mutableStateOf<Square?>(null)
    }

    val selected = selectedSquare

    val legalTargets = remember(selected, legalMoves) {
        if (selected == null) {
            emptySet()
        } else {
            legalMoves
                .filter {
                    it.dropPieceType == null && it.from == selected
                }
                .map { it.to.index }
                .toSet()
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .background(Color.Black)
    ) {
        for (row in 0..7) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                for (col in 0..7) {
                    val file = if (flipped) 7 - col else col
                    val rank = if (flipped) row else 7 - row
                    val square = Square.of(file, rank)
                    val piece = state.pieceAt(square)

                    val isLight = (file + rank) % 2 != 0
                    val isSelected = selected == square
                    val isLegalTarget = square.index in legalTargets

                    val isLastMoveSquare =
                        showLastMove &&
                        lastMove != null &&
                        (square == lastMove.from || square == lastMove.to)

                    val customHighlight = highlights.firstOrNull {
                        it.square == square
                    }

                    val squareColor = when {
                        customHighlight != null ->
                            Color(customHighlight.colorHex)

                        isSelected ->
                            theme.selectedSquare

                        isLastMoveSquare && isLight ->
                            theme.lastMoveLight

                        isLastMoveSquare ->
                            theme.lastMoveDark

                        isLight ->
                            theme.lightSquare

                        else ->
                            theme.darkSquare
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .background(squareColor)
                            .clickable(enabled = interactive) {
                                handleSquareTap(
                                    square = square,
                                    state = state,
                                    legalMoves = legalMoves,
                                    selectedSquare = selectedSquare,
                                    allowBothSides = allowBothSides,
                                    humanSide = humanSide,
                                    autoQueen = autoQueen,
                                    onMoveSelected = onMoveSelected,
                                    onPremoveQueued = onPremoveQueued,
                                    onSelectionChanged = {
                                        selectedSquare = it
                                    }
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (piece != null) {
                            Text(
                                text = pieceSymbol(piece),
                                fontSize = 34.sp,
                                fontWeight = FontWeight.Normal,
                                color = if (piece.color == PieceColor.WHITE) {
                                    Color.White
                                } else {
                                    Color(0xFF20242B)
                                }
                            )
                        }

                        if (showLegalMoves && isLegalTarget) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize(0.22f)
                                    .background(
                                        Color(0x88000000),
                                        shape = androidx.compose.foundation.shape.CircleShape
                                    )
                            )
                        }

                        if (showCoordinates && col == 0) {
                            Text(
                                text = (rank + 1).toString(),
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(2.dp),
                                fontSize = 9.sp,
                                color = if (isLight) {
                                    theme.darkSquare
                                } else {
                                    theme.lightSquare
                                }
                            )
                        }

                        if (showCoordinates && row == 7) {
                            Text(
                                text = ('a' + file).toString(),
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(2.dp),
                                fontSize = 9.sp,
                                color = if (isLight) {
                                    theme.darkSquare
                                } else {
                                    theme.lightSquare
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun handleSquareTap(
    square: Square,
    state: ChessBoardState,
    legalMoves: List<Move>,
    selectedSquare: Square?,
    allowBothSides: Boolean,
    humanSide: PieceColor,
    autoQueen: Boolean,
    onMoveSelected: (Move) -> Unit,
    onPremoveQueued: (Move) -> Unit,
    onSelectionChanged: (Square?) -> Unit
) {
    val tappedPiece = state.pieceAt(square)

    if (selectedSquare == null) {
        if (tappedPiece != null &&
            (allowBothSides || tappedPiece.color == humanSide)
        ) {
            onSelectionChanged(square)
        }
        return
    }

    if (selectedSquare == square) {
        onSelectionChanged(null)
        return
    }

    val matchingMoves = legalMoves.filter {
        it.dropPieceType == null &&
        it.from == selectedSquare &&
        it.to == square
    }

    if (matchingMoves.isNotEmpty()) {
        val promotionMoves = matchingMoves.filter {
            it.promotion != null
        }

        val chosenMove = if (promotionMoves.isNotEmpty()) {
            promotionMoves.firstOrNull {
                it.promotion == PieceType.QUEEN
            } ?: promotionMoves.first()
        } else {
            matchingMoves.first()
        }

        onSelectionChanged(null)
        onMoveSelected(chosenMove)
        return
    }

    if (!allowBothSides &&
        state.sideToMove != humanSide &&
        tappedPiece != null &&
        tappedPiece.color == humanSide
    ) {
        onPremoveQueued(
            Move(selectedSquare, square)
        )
        onSelectionChanged(null)
        return
    }

    if (tappedPiece != null &&
        (allowBothSides || tappedPiece.color == humanSide)
    ) {
        onSelectionChanged(square)
    } else {
        onSelectionChanged(null)
    }
}

private fun pieceSymbol(piece: Piece): String {
    return when (piece.color) {
        PieceColor.WHITE -> when (piece.type) {
            PieceType.KING -> "♔"
            PieceType.QUEEN -> "♕"
            PieceType.ROOK -> "♖"
            PieceType.BISHOP -> "♗"
            PieceType.KNIGHT -> "♘"
            PieceType.PAWN -> "♙"
        }

        PieceColor.BLACK -> when (piece.type) {
            PieceType.KING -> "♚"
            PieceType.QUEEN -> "♛"
            PieceType.ROOK -> "♜"
            PieceType.BISHOP -> "♝"
            PieceType.KNIGHT -> "♞"
            PieceType.PAWN -> "♟"
        }
    }
}

@Composable
fun PieceMiniIcon(
    piece: Piece,
    modifier: Modifier = Modifier,
    pieceStyleId: String = "classic"
) {
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = pieceSymbol(piece),
            fontSize = 30.sp,
            color = if (piece.color == PieceColor.WHITE) {
                Color.White
            } else {
                Color(0xFF20242B)
            }
        )
    }
}