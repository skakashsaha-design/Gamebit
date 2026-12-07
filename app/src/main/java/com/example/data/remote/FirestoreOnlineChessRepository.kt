package com.example.data.remote

import android.content.Context
import com.example.R
import com.example.chess.ChessBoardState
import com.example.chess.ChessVariant
import com.example.chess.Glicko2RatingSystem
import com.example.chess.GlickoRating
import com.example.chess.MoveGenerator
import com.example.chess.PieceColor
import com.example.firebase.OperationType
import com.example.firebase.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlin.math.max

class FirestoreOnlineChessRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth,
) : OnlineChessRepository {

    constructor(context: Context) : this(
        db = FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id),
        ),
    )

    private val _connectionState = MutableStateFlow(WebSocketConnectionState.CONNECTED)
    override val connectionState: StateFlow<WebSocketConnectionState> = _connectionState.asStateFlow()

    private fun requireUserId(): String =
        auth.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")

    private fun handleListenerError(
        error: Throwable,
        operationType: OperationType,
        path: String,
        expectedUid: String,
    ): Nothing {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val toLog = firestoreError ?: (error as? Exception)
        if (toLog != null && auth.currentUser?.uid == expectedUid) {
            handleFirestoreError(toLog, operationType, path)
        }
        throw error
    }

    override fun connectRealtime() {
        _connectionState.value = WebSocketConnectionState.CONNECTED
    }

    override fun disconnectRealtime() {
        _connectionState.value = WebSocketConnectionState.DISCONNECTED
    }

    override suspend fun reconnectActiveGame(gameId: String): Result<OnlineGameDoc> {
        var path = "games/$gameId"
        return try {
            requireUserId()
            require(gameId.isNotBlank()) { "Game ID must not be blank" }
            val ref = db.collection("games").document(gameId)
            path = ref.path
            val snap = ref.get().await()
            val game = snap.toObject(FirestoreOnlineGame::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                ?.toDomain()
                ?: error("Game not found")
            _connectionState.value = WebSocketConnectionState.CONNECTED
            Result.success(game)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }

    override suspend fun ensureUserInitialized(
        username: String,
        countryIso: String,
        fideFederation: String,
    ): Result<PublicProfileDoc> {
        var currentPath = "users"
        return try {
            val uid = requireUserId()
            val user = auth.currentUser
            val cleanName = username.trim().take(36).ifBlank {
                user?.displayName?.trim()?.take(36)?.ifBlank { null } ?: "Player_${uid.take(6)}"
            }.let { if (it.length < 2) "Player_${uid.take(6)}" else it }
            val cleanCountry = countryIso.trim().take(8).ifBlank { "BD" }
            val cleanFide = fideFederation.trim().take(8).ifBlank { "BAN" }

            val privateRef = db.collection("users").document(uid)
            currentPath = privateRef.path
            val privateSnap = privateRef.get().await()
            if (!privateSnap.exists()) {
                val privatePayload = mapOf(
                    "userId" to uid,
                    "email" to user?.email?.take(120),
                    "displayName" to cleanName,
                    "countryIso" to cleanCountry,
                    "fideFederation" to cleanFide,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                ).filterValues { it != null }
                privateRef.set(privatePayload).await()
            } else {
                privateRef.update(
                    mapOf(
                        "displayName" to cleanName,
                        "countryIso" to cleanCountry,
                        "fideFederation" to cleanFide,
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ),
                ).await()
            }

            val profileRef = db.collection("public_profiles").document(uid)
            currentPath = profileRef.path
            val profileSnap = profileRef.get().await()
            if (!profileSnap.exists()) {
                val profilePayload = mapOf(
                    "userId" to uid,
                    "username" to cleanName,
                    "bio" to "",
                    "countryIso" to cleanCountry,
                    "fideFederation" to cleanFide,
                    "bulletRating" to 1500L,
                    "blitzRating" to 1500L,
                    "rapidRating" to 1500L,
                    "classicalRating" to 1500L,
                    "puzzleRating" to 1200L,
                    "gamesPlayed" to 0L,
                    "wins" to 0L,
                    "draws" to 0L,
                    "losses" to 0L,
                    "studyCount" to 0L,
                    "achievementsCount" to 0L,
                    "onlineStatus" to "online",
                    "publicVisible" to true,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
                profileRef.set(profilePayload).await()
            }

            val finalProfile = profileRef.get().await()
                .toObject(FirestorePublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                ?.toDomain()
                ?: PublicProfileDoc(id = uid, userId = uid, username = cleanName, countryIso = cleanCountry, fideFederation = cleanFide)
            Result.success(finalProfile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, currentPath)
            Result.failure(e)
        }
    }

    override fun observeMyProfile(uid: String): Flow<PublicProfileDoc?> = flow {
        val currentUid = requireUserId()
        require(uid == currentUid) { "Profile stream requested for mismatched user." }
        val path = "public_profiles/$uid"
        emitAll(
            db.collection("public_profiles").document(uid)
                .snapshots()
                .map { snap ->
                    snap.toObject(FirestorePublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)?.toDomain()
                }
                .catch { error -> handleListenerError(error, OperationType.GET, path, currentUid) },
        )
    }

    override fun observeLeaderboard(): Flow<List<PublicProfileDoc>> = flow {
        val uid = requireUserId()
        val path = "public_profiles"
        emitAll(
            db.collection("public_profiles")
                .whereEqualTo("publicVisible", true)
                .limit(50)
                .snapshots()
                .map { snap ->
                    snap.toObjects(FirestorePublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .map { it.toDomain() }
                        .sortedByDescending { it.blitzRating }
                }
                .catch { error -> handleListenerError(error, OperationType.LIST, path, uid) },
        )
    }

    override suspend fun fetchRatingHistory(uid: String): Result<List<RatingHistoryPoint>> {
        var path = "users/$uid/rating_history"
        return try {
            val currentUid = requireUserId()
            require(uid == currentUid) { "Cannot fetch rating history for another user." }
            val ref = db.collection("users").document(uid).collection("rating_history")
            path = ref.path
            val snap = ref.orderBy("createdAt", Query.Direction.DESCENDING).limit(40).get().await()
            val list = snap.toObjects(FirestoreRatingHistoryEntry::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                .map { it.toDomain() }
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            Result.failure(e)
        }
    }

    override suspend fun searchPublicPlayers(queryText: String): Result<List<PublicProfileDoc>> {
        val path = "public_profiles"
        return try {
            requireUserId()
            val clean = queryText.trim()
            val snap = db.collection("public_profiles")
                .whereEqualTo("publicVisible", true)
                .limit(50)
                .get()
                .await()
            val matches = snap.toObjects(FirestorePublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                .map { it.toDomain() }
                .filter { clean.isBlank() || it.username.contains(clean, ignoreCase = true) }
            Result.success(matches)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            Result.failure(e)
        }
    }

    override suspend fun updateProfileIdentity(
        username: String,
        bio: String,
        countryIso: String,
        fideFederation: String,
        publicVisible: Boolean,
    ): Result<PublicProfileDoc> {
        var path = "public_profiles"
        return try {
            val uid = requireUserId()
            val cleanName = username.trim().take(36)
            require(cleanName.length >= 2) { "Username must be at least 2 characters." }
            val cleanBio = bio.trim().take(240)
            val cleanCountry = countryIso.trim().take(8).ifBlank { "BD" }
            val cleanFide = fideFederation.trim().take(8).ifBlank { "BAN" }

            val ref = db.collection("public_profiles").document(uid)
            path = ref.path
            ref.update(
                mapOf(
                    "username" to cleanName,
                    "bio" to cleanBio,
                    "countryIso" to cleanCountry,
                    "fideFederation" to cleanFide,
                    "publicVisible" to publicVisible,
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
            val updated = ref.get().await()
                .toObject(FirestorePublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                ?.toDomain()
                ?: PublicProfileDoc(id = uid, userId = uid, username = cleanName, bio = cleanBio, countryIso = cleanCountry, fideFederation = cleanFide, publicVisible = publicVisible)
            Result.success(updated)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override fun observeMyGames(uid: String): Flow<List<OnlineGameDoc>> = flow {
        val currentUid = requireUserId()
        require(uid == currentUid) { "Games stream requested for mismatched user." }
        val path = "games"
        emitAll(
            db.collection("games")
                .whereArrayContains("participantUids", currentUid)
                .limit(30)
                .snapshots()
                .map { snap ->
                    snap.toObjects(FirestoreOnlineGame::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .map { it.toDomain() }
                        .sortedByDescending { it.serverTimestampMs }
                }
                .catch { error -> handleListenerError(error, OperationType.LIST, path, currentUid) },
        )
    }

    override fun observeLiveWatchGames(): Flow<List<OnlineGameDoc>> = flow {
        val uid = requireUserId()
        val path = "games"
        emitAll(
            db.collection("games")
                .whereEqualTo("status", "active")
                .limit(20)
                .snapshots()
                .map { snap ->
                    snap.toObjects(FirestoreOnlineGame::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .map { it.toDomain() }
                }
                .catch { error -> handleListenerError(error, OperationType.LIST, path, uid) },
        )
    }

    override fun observeGame(gameId: String): Flow<OnlineGameDoc?> = flow {
        val uid = requireUserId()
        require(gameId.isNotBlank()) { "Game ID must not be blank" }
        val path = "games/$gameId"
        emitAll(
            db.collection("games").document(gameId)
                .snapshots()
                .map { snap ->
                    snap.toObject(FirestoreOnlineGame::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)?.toDomain()
                }
                .catch { error -> handleListenerError(error, OperationType.GET, path, uid) },
        )
    }

    override suspend fun findOrCreateMatch(
        variant: ChessVariant,
        timeControl: String,
        initialTimeMs: Long,
        incrementMs: Long,
        delayMs: Long,
        ratedGame: Boolean,
    ): Result<MatchmakingResponse> {
        var path = "match_tickets"
        return try {
            val uid = requireUserId()
            val myProfile = db.collection("public_profiles").document(uid).get().await()
                .toObject(FirestorePublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            val myName = myProfile?.username?.takeIf { it.isNotBlank() } ?: "Player_${uid.take(6)}"
            val myRating = myProfile?.blitzRating ?: 1500L

            val waitingSnap = db.collection("match_tickets")
                .whereEqualTo("status", "waiting")
                .limit(25)
                .get()
                .await()
            val candidates = waitingSnap.toObjects(FirestoreMatchTicket::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            val opponentTicket = candidates.firstOrNull { ticket ->
                ticket.userId != uid &&
                    ticket.variant == variant.name &&
                    ticket.timeControl == timeControl &&
                    ticket.ratedGame == ratedGame
            }

            if (opponentTicket != null) {
                val gameRef = db.collection("games").document()
                val ticketRef = db.collection("match_tickets").document(opponentTicket.id)
                path = gameRef.path
                val initialFen = ChessBoardState.initialForVariant(variant).toFen()
                val participants = listOf(opponentTicket.userId, uid)
                val gamePayload = mapOf(
                    "whiteUid" to opponentTicket.userId,
                    "blackUid" to uid,
                    "whiteName" to opponentTicket.username.ifBlank { "Player" },
                    "blackName" to myName,
                    "participantUids" to participants,
                    "variant" to variant.name,
                    "timeControl" to timeControl,
                    "initialTimeMs" to initialTimeMs,
                    "incrementMs" to incrementMs,
                    "delayMs" to delayMs,
                    "ratedGame" to ratedGame,
                    "status" to "active",
                    "fen" to initialFen,
                    "pgn" to "",
                    "lastMoveUci" to "",
                    "moveCount" to 0L,
                    "turn" to "w",
                    "whiteTimeMs" to initialTimeMs,
                    "blackTimeMs" to initialTimeMs,
                    "whiteConnected" to true,
                    "blackConnected" to true,
                    "drawOfferBy" to "",
                    "takebackOfferBy" to "",
                    "result" to "",
                    "resultReason" to "",
                    "winnerUid" to "",
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
                val batch = db.batch()
                batch.set(gameRef, gamePayload)
                batch.update(
                    ticketRef,
                    mapOf(
                        "status" to "matched",
                        "matchedGameId" to gameRef.id,
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ),
                )
                batch.commit().await()

                val createdGame = gameRef.get().await()
                    .toObject(FirestoreOnlineGame::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    ?.toDomain()
                    ?: OnlineGameDoc(
                        id = gameRef.id,
                        whiteUid = opponentTicket.userId,
                        blackUid = uid,
                        whiteName = opponentTicket.username,
                        blackName = myName,
                        participantUids = participants,
                        variant = variant.name,
                        timeControl = timeControl,
                        initialTimeMs = initialTimeMs,
                        incrementMs = incrementMs,
                        delayMs = delayMs,
                        ratedGame = ratedGame,
                        status = "active",
                        fen = initialFen,
                        whiteTimeMs = initialTimeMs,
                        blackTimeMs = initialTimeMs,
                    )
                return Result.success(MatchmakingResponse(status = "matched", game = createdGame))
            }

            val ticketRef = db.collection("match_tickets").document()
            path = ticketRef.path
            val ticketPayload = mapOf(
                "userId" to uid,
                "username" to myName,
                "rating" to myRating,
                "variant" to variant.name,
                "timeControl" to timeControl,
                "ratedGame" to ratedGame,
                "minRating" to max(100L, myRating - 400L),
                "maxRating" to myRating + 400L,
                "status" to "waiting",
                "matchedGameId" to "",
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
            )
            ticketRef.set(ticketPayload).await()
            val createdTicket = MatchTicketDoc(
                id = ticketRef.id,
                userId = uid,
                username = myName,
                rating = myRating,
                variant = variant.name,
                timeControl = timeControl,
                ratedGame = ratedGame,
                status = "waiting",
            )
            Result.success(MatchmakingResponse(status = "waiting", ticket = createdTicket))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    override fun observeMatchTicket(ticketId: String): Flow<MatchTicketDoc?> = flow {
        val uid = requireUserId()
        require(ticketId.isNotBlank()) { "Ticket ID must not be blank" }
        val path = "match_tickets/$ticketId"
        emitAll(
            db.collection("match_tickets").document(ticketId)
                .snapshots()
                .map { snap ->
                    snap.toObject(FirestoreMatchTicket::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)?.toDomain()
                }
                .catch { error -> handleListenerError(error, OperationType.GET, path, uid) },
        )
    }

    override suspend fun cancelMatchTicket(ticketId: String): Result<Unit> {
        var path = "match_tickets/$ticketId"
        return try {
            requireUserId()
            require(ticketId.isNotBlank()) { "Ticket ID must not be blank" }
            val ref = db.collection("match_tickets").document(ticketId)
            path = ref.path
            ref.update(
                mapOf(
                    "status" to "cancelled",
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override suspend fun createFriendChallengeGame(
        friendUid: String,
        variant: ChessVariant,
        timeControl: String,
        initialTimeMs: Long,
        incrementMs: Long,
        ratedGame: Boolean,
    ): Result<OnlineGameDoc> {
        var path = "games"
        return try {
            val uid = requireUserId()
            require(friendUid.isNotBlank() && friendUid != uid) { "Select another player to challenge." }
            val myProfile = db.collection("public_profiles").document(uid).get().await()
                .toObject(FirestorePublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            val friendProfile = db.collection("public_profiles").document(friendUid).get().await()
                .toObject(FirestorePublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)

            val gameRef = db.collection("games").document()
            path = gameRef.path
            val initialFen = ChessBoardState.initialForVariant(variant).toFen()
            val payload = mapOf(
                "whiteUid" to uid,
                "blackUid" to friendUid,
                "whiteName" to (myProfile?.username?.ifBlank { "Player" } ?: "Player"),
                "blackName" to (friendProfile?.username?.ifBlank { "Opponent" } ?: "Opponent"),
                "participantUids" to listOf(uid, friendUid),
                "variant" to variant.name,
                "timeControl" to timeControl,
                "initialTimeMs" to initialTimeMs,
                "incrementMs" to incrementMs,
                "delayMs" to 0L,
                "ratedGame" to ratedGame,
                "status" to "active",
                "fen" to initialFen,
                "pgn" to "",
                "lastMoveUci" to "",
                "moveCount" to 0L,
                "turn" to "w",
                "whiteTimeMs" to initialTimeMs,
                "blackTimeMs" to initialTimeMs,
                "whiteConnected" to true,
                "blackConnected" to true,
                "drawOfferBy" to "",
                "takebackOfferBy" to "",
                "result" to "",
                "resultReason" to "",
                "winnerUid" to "",
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
            )
            gameRef.set(payload).await()
            val doc = gameRef.get().await()
                .toObject(FirestoreOnlineGame::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                ?.toDomain()
                ?: error("Failed to load created challenge game")
            Result.success(doc)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    override suspend fun submitOnlineMove(
        gameId: String,
        moveUci: String,
        expectedMoveCount: Long,
    ): Result<SubmitMoveResponse> {
        var path = "games/$gameId"
        return try {
            val uid = requireUserId()
            require(gameId.isNotBlank()) { "Game ID must not be blank" }
            val ref = db.collection("games").document(gameId)
            path = ref.path

            val updatedGame = db.runTransaction { tx ->
                val snap = tx.get(ref)
                val current = snap.toObject(FirestoreOnlineGame::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    ?: throw IllegalStateException("Game not found")
                require(current.status == "active") { "Game has already ended." }
                require(current.moveCount == expectedMoveCount) { "Position out of date; syncing latest move." }

                val variant = enumValues<ChessVariant>().firstOrNull { it.name == current.variant } ?: ChessVariant.STANDARD
                val state = ChessBoardState.fromFen(current.fen, variant).getOrThrow()
                val myColor = when (uid) {
                    current.whiteUid -> PieceColor.WHITE
                    current.blackUid -> PieceColor.BLACK
                    else -> throw IllegalStateException("You are not a player in this game.")
                }
                require(state.sideToMove == myColor) { "Not your turn." }

                val legal = MoveGenerator.legalMoves(state)
                val move = legal.firstOrNull { it.uci.equals(moveUci.trim(), ignoreCase = true) }
                    ?: throw IllegalArgumentException("Illegal chess move: $moveUci")
                val san = MoveGenerator.toSan(state, move, legal)
                val nextState = MoveGenerator.applyMoveUnchecked(state, move)
                val nextMoveCount = current.moveCount + 1L
                val nextTurn = if (nextState.sideToMove == PieceColor.WHITE) "w" else "b"
                val newPgn = buildUpdatedPgn(current.pgn, current.moveCount, myColor, san)

                val lastTs = current.updatedAt?.toDate()?.time ?: current.createdAt?.toDate()?.time ?: System.currentTimeMillis()
                val elapsedMs = (System.currentTimeMillis() - lastTs).coerceIn(0L, 120_000L)
                var whiteTime = current.whiteTimeMs
                var blackTime = current.blackTimeMs
                if (current.moveCount > 0L) {
                    if (myColor == PieceColor.WHITE) {
                        whiteTime = max(0L, whiteTime - elapsedMs) + current.incrementMs
                    } else {
                        blackTime = max(0L, blackTime - elapsedMs) + current.incrementMs
                    }
                }

                val (gameStatus, statusWinnerColor) = MoveGenerator.evaluateGameResult(nextState)
                val isFinished = gameStatus.isTerminal || whiteTime == 0L || blackTime == 0L
                val finalStatus = if (isFinished) "finished" else "active"
                val finalResult = when {
                    whiteTime == 0L -> "0-1"
                    blackTime == 0L -> "1-0"
                    statusWinnerColor == PieceColor.WHITE -> "1-0"
                    statusWinnerColor == PieceColor.BLACK -> "0-1"
                    gameStatus.isTerminal -> "1/2-1/2"
                    else -> ""
                }
                val finalReason = when {
                    whiteTime == 0L || blackTime == 0L -> "Time forfeit"
                    gameStatus.isTerminal -> gameStatus.description
                    else -> ""
                }
                val winner = when (finalResult) {
                    "1-0" -> current.whiteUid
                    "0-1" -> current.blackUid
                    else -> ""
                }

                val updateMap = mapOf(
                    "fen" to nextState.toFen(),
                    "pgn" to newPgn,
                    "lastMoveUci" to move.uci,
                    "moveCount" to nextMoveCount,
                    "turn" to nextTurn,
                    "whiteTimeMs" to whiteTime,
                    "blackTimeMs" to blackTime,
                    "drawOfferBy" to "",
                    "status" to finalStatus,
                    "result" to finalResult,
                    "resultReason" to finalReason,
                    "winnerUid" to winner,
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
                tx.update(ref, updateMap)

                current.toDomain().copy(
                    fen = nextState.toFen(),
                    pgn = newPgn,
                    lastMoveUci = move.uci,
                    moveCount = nextMoveCount,
                    turn = nextTurn,
                    whiteTimeMs = whiteTime,
                    blackTimeMs = blackTime,
                    drawOfferBy = "",
                    status = finalStatus,
                    result = finalResult,
                    resultReason = finalReason,
                    winnerUid = winner,
                    serverTimestampMs = System.currentTimeMillis(),
                )
            }.await()

            val ratingDelta = if (updatedGame.status == "finished" && updatedGame.ratedGame) {
                recordGameRatingOutcome(uid, updatedGame)
            } else {
                null
            }
            Result.success(SubmitMoveResponse(game = updatedGame, ratingDelta = ratingDelta))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override suspend fun resignOnlineGame(gameId: String): Result<GameActionResponse> {
        var path = "games/$gameId"
        return try {
            val uid = requireUserId()
            require(gameId.isNotBlank()) { "Game ID must not be blank" }
            val ref = db.collection("games").document(gameId)
            path = ref.path
            val current = ref.get().await()
                .toObject(FirestoreOnlineGame::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                ?: error("Game not found")
            require(current.status == "active") { "Game is already finished." }
            val result = if (uid == current.whiteUid) "0-1" else "1-0"
            val winnerUid = if (uid == current.whiteUid) current.blackUid else current.whiteUid
            ref.update(
                mapOf(
                    "status" to "finished",
                    "result" to result,
                    "resultReason" to "Resignation",
                    "winnerUid" to winnerUid,
                    "drawOfferBy" to "",
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
            val updated = current.toDomain().copy(
                status = "finished",
                result = result,
                resultReason = "Resignation",
                winnerUid = winnerUid,
                drawOfferBy = "",
            )
            val delta = if (updated.ratedGame) recordGameRatingOutcome(uid, updated) else null
            Result.success(GameActionResponse(game = updated, ratingDelta = delta))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override suspend fun offerOrAcceptDraw(gameId: String): Result<GameActionResponse> {
        var path = "games/$gameId"
        return try {
            val uid = requireUserId()
            require(gameId.isNotBlank()) { "Game ID must not be blank" }
            val ref = db.collection("games").document(gameId)
            path = ref.path
            val current = ref.get().await()
                .toObject(FirestoreOnlineGame::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                ?: error("Game not found")
            require(current.status == "active") { "Game is already finished." }

            val accepting = current.drawOfferBy.isNotBlank() && current.drawOfferBy != uid
            val updates = if (accepting) {
                mapOf(
                    "status" to "finished",
                    "result" to "1/2-1/2",
                    "resultReason" to "Draw by agreement",
                    "winnerUid" to "",
                    "drawOfferBy" to "",
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
            } else {
                mapOf(
                    "drawOfferBy" to uid,
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
            }
            ref.update(updates).await()
            val updated = if (accepting) {
                current.toDomain().copy(status = "finished", result = "1/2-1/2", resultReason = "Draw by agreement", winnerUid = "", drawOfferBy = "")
            } else {
                current.toDomain().copy(drawOfferBy = uid)
            }
            val delta = if (accepting && updated.ratedGame) recordGameRatingOutcome(uid, updated) else null
            Result.success(GameActionResponse(game = updated, ratingDelta = delta))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override fun observeGameChat(gameId: String): Flow<List<GameChatMessageDoc>> = flow {
        val uid = requireUserId()
        require(gameId.isNotBlank()) { "Game ID must not be blank" }
        val path = "games/$gameId/chat"
        emitAll(
            db.collection("games").document(gameId).collection("chat")
                .whereArrayContains("participantUids", uid)
                .limit(50)
                .snapshots()
                .map { snap ->
                    snap.toObjects(FirestoreGameChatMessage::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .map { it.toDomain() }
                        .sortedBy { it.createdAtMs }
                }
                .catch { error -> handleListenerError(error, OperationType.LIST, path, uid) },
        )
    }

    override suspend fun sendGameChat(gameId: String, text: String): Result<GameChatMessageDoc> {
        var path = "games/$gameId/chat"
        return try {
            val uid = requireUserId()
            val clean = text.trim().take(300)
            require(clean.isNotEmpty()) { "Message cannot be empty." }
            val gameSnap = db.collection("games").document(gameId).get().await()
            val game = gameSnap.toObject(FirestoreOnlineGame::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                ?: error("Game not found")
            require(uid in game.participantUids) { "Only players in this game can post chat." }
            val myName = if (uid == game.whiteUid) game.whiteName else game.blackName

            val chatRef = db.collection("games").document(gameId).collection("chat").document()
            path = chatRef.path
            chatRef.set(
                mapOf(
                    "senderUid" to uid,
                    "senderName" to myName.ifBlank { "Player" },
                    "text" to clean,
                    "participantUids" to game.participantUids,
                    "createdAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
            Result.success(
                GameChatMessageDoc(
                    id = chatRef.id,
                    senderUid = uid,
                    senderName = myName,
                    text = clean,
                    participantUids = game.participantUids,
                    createdAtMs = System.currentTimeMillis(),
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    override fun observeFriendships(uid: String): Flow<List<FriendshipDoc>> = flow {
        val currentUid = requireUserId()
        require(uid == currentUid) { "Cannot read friendships for another user." }
        val path = "friendships"
        emitAll(
            db.collection("friendships")
                .whereArrayContains("memberUids", currentUid)
                .snapshots()
                .map { snap ->
                    snap.toObjects(FirestoreFriendship::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .map { it.toDomain() }
                }
                .catch { error -> handleListenerError(error, OperationType.LIST, path, currentUid) },
        )
    }

    override suspend fun sendFriendRequest(recipientUid: String): Result<FriendshipDoc> {
        var path = "friendships"
        return try {
            val uid = requireUserId()
            require(recipientUid.isNotBlank() && recipientUid != uid) { "Cannot add yourself." }
            val fid = if (uid < recipientUid) "${uid}_$recipientUid" else "${recipientUid}_$uid"
            val ref = db.collection("friendships").document(fid)
            path = ref.path
            val myProfile = db.collection("public_profiles").document(uid).get().await()
                .toObject(FirestorePublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            val peerProfile = db.collection("public_profiles").document(recipientUid).get().await()
                .toObject(FirestorePublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            val reqName = myProfile?.username?.ifBlank { "Player" } ?: "Player"
            val recName = peerProfile?.username?.ifBlank { "Player" } ?: "Player"
            val members = listOf(uid, recipientUid).sorted()
            ref.set(
                mapOf(
                    "requesterUid" to uid,
                    "recipientUid" to recipientUid,
                    "memberUids" to members,
                    "requesterName" to reqName,
                    "recipientName" to recName,
                    "status" to "pending",
                    "onlineStatus" to "online",
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
            Result.success(
                FriendshipDoc(
                    id = fid,
                    requesterUid = uid,
                    recipientUid = recipientUid,
                    memberUids = members,
                    requesterName = reqName,
                    recipientName = recName,
                    status = "pending",
                    onlineStatus = "online",
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    override suspend fun updateFriendshipStatus(friendshipId: String, status: String): Result<FriendshipDoc> {
        var path = "friendships/$friendshipId"
        return try {
            requireUserId()
            require(status in setOf("accepted", "blocked")) { "Invalid friendship status" }
            val ref = db.collection("friendships").document(friendshipId)
            path = ref.path
            ref.update(
                mapOf(
                    "status" to status,
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
            val updated = ref.get().await()
                .toObject(FirestoreFriendship::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                ?.toDomain()
                ?: FriendshipDoc(id = friendshipId, status = status)
            Result.success(updated)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override fun observeMessageThreads(uid: String): Flow<List<MessageThreadDoc>> = flow {
        val currentUid = requireUserId()
        require(uid == currentUid) { "Cannot read message threads for another user." }
        val path = "message_threads"
        emitAll(
            db.collection("message_threads")
                .whereArrayContains("memberUids", currentUid)
                .snapshots()
                .map { snap ->
                    snap.toObjects(FirestoreMessageThread::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .map { it.toDomain() }
                }
                .catch { error -> handleListenerError(error, OperationType.LIST, path, currentUid) },
        )
    }

    override fun observeDirectMessages(threadId: String): Flow<List<DirectMessageDoc>> = flow {
        val uid = requireUserId()
        require(threadId.isNotBlank()) { "Thread ID must not be blank" }
        val path = "message_threads/$threadId/messages"
        emitAll(
            db.collection("message_threads").document(threadId).collection("messages")
                .whereArrayContains("memberUids", uid)
                .limit(50)
                .snapshots()
                .map { snap ->
                    snap.toObjects(FirestoreDirectMessage::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .map { it.toDomain() }
                        .sortedBy { it.createdAtMs }
                }
                .catch { error -> handleListenerError(error, OperationType.LIST, path, uid) },
        )
    }

    override suspend fun sendDirectMessage(recipientUid: String, text: String): Result<DirectMessageDoc> {
        var path = "message_threads"
        return try {
            val uid = requireUserId()
            require(recipientUid.isNotBlank() && recipientUid != uid) { "Invalid recipient" }
            val clean = text.trim().take(1000)
            require(clean.isNotEmpty()) { "Message cannot be empty." }
            val threadId = if (uid < recipientUid) "${uid}_$recipientUid" else "${recipientUid}_$uid"
            val members = listOf(uid, recipientUid).sorted()

            val myName = db.collection("public_profiles").document(uid).get().await()
                .toObject(FirestorePublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                ?.username?.ifBlank { "Player" } ?: "Player"

            val threadRef = db.collection("message_threads").document(threadId)
            val msgRef = threadRef.collection("messages").document()
            path = msgRef.path
            val existingThread = threadRef.get().await()
            val batch = db.batch()
            if (!existingThread.exists()) {
                batch.set(
                    threadRef,
                    mapOf(
                        "memberUids" to members,
                        "lastMessage" to clean.take(200),
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ),
                )
            } else {
                batch.update(
                    threadRef,
                    mapOf(
                        "lastMessage" to clean.take(200),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ),
                )
            }
            batch.set(
                msgRef,
                mapOf(
                    "senderUid" to uid,
                    "senderName" to myName,
                    "text" to clean,
                    "memberUids" to members,
                    "createdAt" to FieldValue.serverTimestamp(),
                ),
            )
            batch.commit().await()
            Result.success(
                DirectMessageDoc(
                    id = msgRef.id,
                    senderUid = uid,
                    senderName = myName,
                    text = clean,
                    memberUids = members,
                    createdAtMs = System.currentTimeMillis(),
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    override fun observePublicStudies(): Flow<List<CloudStudyDoc>> = flow {
        val uid = requireUserId()
        val path = "cloud_studies"
        emitAll(
            db.collection("cloud_studies")
                .whereEqualTo("publicVisible", true)
                .limit(30)
                .snapshots()
                .map { snap ->
                    snap.toObjects(FirestoreCloudStudy::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .map { it.toDomain() }
                }
                .catch { error -> handleListenerError(error, OperationType.LIST, path, uid) },
        )
    }

    override suspend fun publishCloudStudy(
        title: String,
        description: String,
        pgn: String,
        tags: List<String>,
        publicVisible: Boolean,
        chapterCount: Int,
    ): Result<String> {
        var path = "cloud_studies"
        return try {
            val uid = requireUserId()
            val myName = db.collection("public_profiles").document(uid).get().await()
                .toObject(FirestorePublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                ?.username?.ifBlank { "Player" } ?: "Player"
            val ref = db.collection("cloud_studies").document()
            path = ref.path
            ref.set(
                mapOf(
                    "ownerUid" to uid,
                    "ownerName" to myName,
                    "title" to title.trim().take(120).ifBlank { "Untitled Study" },
                    "description" to description.trim().take(1000),
                    "pgn" to pgn.take(90_000),
                    "tags" to tags.map { it.take(32) }.take(10),
                    "publicVisible" to publicVisible,
                    "collaboratorUids" to emptyList<String>(),
                    "chapterCount" to chapterCount.coerceIn(1, 64).toLong(),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
            Result.success(ref.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    override fun observeClubs(): Flow<List<ClubDoc>> = flow {
        val uid = requireUserId()
        val path = "clubs"
        emitAll(
            db.collection("clubs")
                .whereEqualTo("publicVisible", true)
                .limit(30)
                .snapshots()
                .map { snap ->
                    snap.toObjects(FirestoreClub::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .map { it.toDomain() }
                }
                .catch { error -> handleListenerError(error, OperationType.LIST, path, uid) },
        )
    }

    override suspend fun createClub(name: String, description: String, countryIso: String): Result<ClubDoc> {
        var path = "clubs"
        return try {
            val uid = requireUserId()
            val cleanName = name.trim().take(80)
            require(cleanName.length >= 2) { "Club name must be at least 2 characters." }
            val ref = db.collection("clubs").document()
            path = ref.path
            val members = listOf(uid)
            ref.set(
                mapOf(
                    "ownerUid" to uid,
                    "name" to cleanName,
                    "description" to description.trim().take(500),
                    "countryIso" to countryIso.trim().take(8).ifBlank { "BD" },
                    "memberUids" to members,
                    "memberCount" to 1L,
                    "publicVisible" to true,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
            Result.success(ClubDoc(id = ref.id, ownerUid = uid, name = cleanName, description = description, countryIso = countryIso, memberUids = members, memberCount = 1L))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    override suspend fun joinClub(club: ClubDoc): Result<ClubDoc> {
        var path = "clubs/${club.id}"
        return try {
            val uid = requireUserId()
            val ref = db.collection("clubs").document(club.id)
            path = ref.path
            ref.update(
                mapOf(
                    "memberUids" to FieldValue.arrayUnion(uid),
                    "memberCount" to FieldValue.increment(1L),
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
            val updated = ref.get().await()
                .toObject(FirestoreClub::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                ?.toDomain()
                ?: club.copy(memberUids = (club.memberUids + uid).distinct(), memberCount = club.memberCount + 1L)
            Result.success(updated)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override fun observeTeams(): Flow<List<TeamDoc>> = flow {
        val uid = requireUserId()
        val path = "teams"
        emitAll(
            db.collection("teams")
                .whereEqualTo("publicVisible", true)
                .limit(30)
                .snapshots()
                .map { snap ->
                    snap.toObjects(FirestoreTeam::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .map { it.toDomain() }
                }
                .catch { error -> handleListenerError(error, OperationType.LIST, path, uid) },
        )
    }

    override suspend fun createTeam(name: String, description: String): Result<TeamDoc> {
        var path = "teams"
        return try {
            val uid = requireUserId()
            val cleanName = name.trim().take(80)
            require(cleanName.length >= 2) { "Team name must be at least 2 characters." }
            val ref = db.collection("teams").document()
            path = ref.path
            val members = listOf(uid)
            ref.set(
                mapOf(
                    "captainUid" to uid,
                    "name" to cleanName,
                    "description" to description.trim().take(500),
                    "memberUids" to members,
                    "ratingAvg" to 1500L,
                    "publicVisible" to true,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
            Result.success(TeamDoc(id = ref.id, captainUid = uid, name = cleanName, description = description, memberUids = members, ratingAvg = 1500L))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    override fun observeTournaments(): Flow<List<TournamentDoc>> = flow {
        val uid = requireUserId()
        val path = "tournaments"
        emitAll(
            db.collection("tournaments")
                .whereEqualTo("publicVisible", true)
                .limit(30)
                .snapshots()
                .map { snap ->
                    snap.toObjects(FirestoreTournament::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .map { it.toDomain() }
                }
                .catch { error -> handleListenerError(error, OperationType.LIST, path, uid) },
        )
    }

    override fun observeTournamentEntries(tournamentId: String): Flow<List<TournamentEntryDoc>> = flow {
        val uid = requireUserId()
        require(tournamentId.isNotBlank()) { "Tournament ID must not be blank" }
        val path = "tournaments/$tournamentId/entries"
        emitAll(
            db.collection("tournaments").document(tournamentId).collection("entries")
                .whereEqualTo("publicVisible", true)
                .limit(50)
                .snapshots()
                .map { snap ->
                    snap.toObjects(FirestoreTournamentEntry::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .map { it.toDomain() }
                        .sortedByDescending { it.points }
                }
                .catch { error -> handleListenerError(error, OperationType.LIST, path, uid) },
        )
    }

    override suspend fun createTournament(
        name: String,
        format: String,
        variant: String,
        timeControl: String,
        ratedGame: Boolean,
        maxRounds: Int,
    ): Result<TournamentDoc> {
        var path = "tournaments"
        return try {
            val uid = requireUserId()
            val cleanName = name.trim().take(80)
            require(cleanName.length >= 2) { "Tournament name must be at least 2 characters." }
            val cleanFormat = format.takeIf { it in setOf("arena", "swiss", "simul") } ?: "arena"
            val myProfile = db.collection("public_profiles").document(uid).get().await()
                .toObject(FirestorePublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            val myName = myProfile?.username?.ifBlank { "Player" } ?: "Player"
            val myRating = myProfile?.blitzRating ?: 1500L

            val tourRef = db.collection("tournaments").document()
            val entryRef = tourRef.collection("entries").document(uid)
            path = tourRef.path
            val batch = db.batch()
            batch.set(
                tourRef,
                mapOf(
                    "creatorUid" to uid,
                    "name" to cleanName,
                    "format" to cleanFormat,
                    "variant" to variant.take(32),
                    "timeControl" to timeControl.take(24),
                    "ratedGame" to ratedGame,
                    "status" to "active",
                    "round" to 1L,
                    "maxRounds" to maxRounds.coerceIn(1, 20).toLong(),
                    "participantUids" to listOf(uid),
                    "publicVisible" to true,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            )
            batch.set(
                entryRef,
                mapOf(
                    "userId" to uid,
                    "username" to myName,
                    "rating" to myRating,
                    "points" to 0L,
                    "streak" to 0L,
                    "gamesPlayed" to 0L,
                    "publicVisible" to true,
                    "createdAt" to FieldValue.serverTimestamp(),
                ),
            )
            batch.commit().await()
            Result.success(
                TournamentDoc(
                    id = tourRef.id,
                    creatorUid = uid,
                    name = cleanName,
                    format = cleanFormat,
                    variant = variant,
                    timeControl = timeControl,
                    ratedGame = ratedGame,
                    status = "active",
                    round = 1L,
                    maxRounds = maxRounds.coerceIn(1, 20).toLong(),
                    participantUids = listOf(uid),
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    override suspend fun joinTournament(tournament: TournamentDoc): Result<TournamentDoc> {
        var path = "tournaments/${tournament.id}"
        return try {
            val uid = requireUserId()
            val myProfile = db.collection("public_profiles").document(uid).get().await()
                .toObject(FirestorePublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            val myName = myProfile?.username?.ifBlank { "Player" } ?: "Player"
            val myRating = myProfile?.blitzRating ?: 1500L

            val tourRef = db.collection("tournaments").document(tournament.id)
            val entryRef = tourRef.collection("entries").document(uid)
            path = tourRef.path
            val batch = db.batch()
            batch.update(
                tourRef,
                mapOf(
                    "participantUids" to FieldValue.arrayUnion(uid),
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            )
            batch.set(
                entryRef,
                mapOf(
                    "userId" to uid,
                    "username" to myName,
                    "rating" to myRating,
                    "points" to 0L,
                    "streak" to 0L,
                    "gamesPlayed" to 0L,
                    "publicVisible" to true,
                    "createdAt" to FieldValue.serverTimestamp(),
                ),
            )
            batch.commit().await()
            Result.success(tournament.copy(participantUids = (tournament.participantUids + uid).distinct()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override suspend fun updatePresence(onlineStatus: String, activeGameId: String?) {
        var path = "public_profiles"
        try {
            val uid = auth.currentUser?.uid?.takeIf { it.isNotBlank() } ?: return
            val ref = db.collection("public_profiles").document(uid)
            path = ref.path
            val cleanStatus = onlineStatus.takeIf { it in setOf("online", "in_game", "offline") } ?: "online"
            ref.update(
                mapOf(
                    "onlineStatus" to cleanStatus,
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
        }
    }

    override suspend fun submitAbuseReport(targetUid: String, category: String, details: String): Result<Unit> {
        var path = "abuse_reports"
        return try {
            val uid = requireUserId()
            val cleanDetails = details.trim().take(1000)
            require(cleanDetails.length >= 4) { "Please provide at least 4 characters of details." }
            val ref = db.collection("abuse_reports").document()
            path = ref.path
            ref.set(
                mapOf(
                    "reporterUid" to uid,
                    "targetUid" to targetUid.ifBlank { "general" }.take(128),
                    "category" to category.ifBlank { "Fair Play" }.take(50),
                    "details" to cleanDetails,
                    "status" to "open",
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    override suspend fun checkIsAdmin(): Boolean {
        val uid = auth.currentUser?.uid?.takeIf { it.isNotBlank() } ?: return false
        return try {
            db.collection("admins").document(uid).get().await().exists()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    override fun observeAdminReports(): Flow<List<AbuseReportDoc>> = flow {
        val uid = requireUserId()
        val path = "abuse_reports"
        emitAll(
            db.collection("abuse_reports")
                .limit(40)
                .snapshots()
                .map { snap ->
                    snap.toObjects(FirestoreAbuseReport::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .map { it.toDomain() }
                }
                .catch { error -> handleListenerError(error, OperationType.LIST, path, uid) },
        )
    }

    override suspend fun resolveReport(reportId: String, status: String): Result<Unit> {
        var path = "abuse_reports/$reportId"
        return try {
            requireUserId()
            require(status in setOf("reviewed", "dismissed")) { "Invalid report status" }
            val ref = db.collection("abuse_reports").document(reportId)
            path = ref.path
            ref.update(
                mapOf(
                    "status" to status,
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override suspend fun fetchDailyPuzzle(puzzleDate: String): Result<DailyPuzzleDoc?> {
        val cleanDate = puzzleDate.trim().replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (cleanDate.isBlank()) return Result.success(null)
        val path = "daily_puzzles/$cleanDate"
        return try {
            if (auth.currentUser == null) return Result.success(null)
            val snap = db.collection("daily_puzzles").document(cleanDate).get().await()
            val doc = snap.toObject(FirestoreDailyPuzzle::class.java)?.toDomain()
                ?.takeIf { it.fen.isNotBlank() && it.solutionUci.isNotEmpty() }
            if (doc != null) {
                Result.success(doc)
            } else {
                val latestSnap = db.collection("daily_puzzles").limit(1).get().await()
                val latest = latestSnap.documents.firstOrNull()
                    ?.toObject(FirestoreDailyPuzzle::class.java)
                    ?.toDomain()
                    ?.takeIf { it.fen.isNotBlank() && it.solutionUci.isNotEmpty() }
                Result.success(latest)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }

    override suspend fun recordDailyPuzzleSolve(
        puzzleDate: String,
        solved: Boolean,
        attempts: Int,
        timeSpentSec: Long,
    ): Result<Unit> {
        val cleanDate = puzzleDate.trim().replace(Regex("[^A-Za-z0-9_.-]"), "").ifBlank { "daily" }
        var path = "users/daily_puzzle_solves/$cleanDate"
        return try {
            val uid = requireUserId()
            val ref = db.collection("users").document(uid)
                .collection("daily_puzzle_solves").document(cleanDate)
            path = ref.path
            ref.set(
                mapOf(
                    "puzzleDate" to cleanDate,
                    "solved" to solved,
                    "attempts" to attempts.coerceIn(1, 1000),
                    "timeSpentSec" to timeSpentSec.coerceIn(0L, 86400L),
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    private suspend fun recordGameRatingOutcome(uid: String, game: OnlineGameDoc): RatingDeltaResult? {
        return try {
            val category = when {
                game.initialTimeMs < 180_000L -> "bullet"
                game.initialTimeMs < 600_000L -> "blitz"
                game.initialTimeMs < 1_800_000L -> "rapid"
                else -> "classical"
            }
            val profileRef = db.collection("public_profiles").document(uid)
            val snap = profileRef.get().await()
            val profile = snap.toObject(FirestorePublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                ?: return null

            val oldRating = when (category) {
                "bullet" -> profile.bulletRating.toInt()
                "rapid" -> profile.rapidRating.toInt()
                "classical" -> profile.classicalRating.toInt()
                else -> profile.blitzRating.toInt()
            }
            val score = when {
                game.result == "1/2-1/2" -> 0.5
                game.winnerUid == uid -> 1.0
                else -> 0.0
            }
            val updatedGlicko = Glicko2RatingSystem.updateSingleGame(
                player = GlickoRating(rating = oldRating.toDouble()),
                opponent = GlickoRating(rating = 1500.0),
                score = score,
            )
            val newRating = updatedGlicko.rating.toInt().coerceIn(100, 3500)
            val ratingField = "${category}Rating"

            val batch = db.batch()
            batch.update(
                profileRef,
                mapOf(
                    ratingField to newRating.toLong(),
                    "gamesPlayed" to FieldValue.increment(1L),
                    "wins" to FieldValue.increment(if (score == 1.0) 1L else 0L),
                    "draws" to FieldValue.increment(if (score == 0.5) 1L else 0L),
                    "losses" to FieldValue.increment(if (score == 0.0) 1L else 0L),
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            )
            val histRef = db.collection("users").document(uid).collection("rating_history").document()
            batch.set(
                histRef,
                mapOf(
                    "timeCategory" to category,
                    "rating" to newRating.toLong(),
                    "delta" to (newRating - oldRating).toLong(),
                    "gameId" to game.id,
                    "createdAt" to FieldValue.serverTimestamp(),
                ),
            )
            batch.commit().await()
            RatingDeltaResult(ratedGame = true, timeCategory = category, oldRating = oldRating, newRating = newRating)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "users/$uid/rating_history")
            null
        }
    }

    private fun buildUpdatedPgn(existingPgn: String, priorMoveCount: Long, color: PieceColor, san: String): String {
        val moveNum = (priorMoveCount / 2L) + 1L
        val token = if (color == PieceColor.WHITE) "$moveNum. $san" else san
        return if (existingPgn.isBlank()) token else "$existingPgn $token"
    }
}
