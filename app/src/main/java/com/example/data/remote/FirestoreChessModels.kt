package com.example.data.remote

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@Keep
@IgnoreExtraProperties
data class FirestorePrivateUser(
    @DocumentId val id: String = "",
    val userId: String = "",
    val email: String? = null,
    val displayName: String = "",
    val countryIso: String = "BD",
    val fideFederation: String = "BAN",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class FirestorePublicProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val username: String = "",
    val bio: String = "",
    val countryIso: String = "BD",
    val fideFederation: String = "BAN",
    val bulletRating: Long = 1500L,
    val blitzRating: Long = 1500L,
    val rapidRating: Long = 1500L,
    val classicalRating: Long = 1500L,
    val puzzleRating: Long = 1200L,
    val gamesPlayed: Long = 0L,
    val wins: Long = 0L,
    val draws: Long = 0L,
    val losses: Long = 0L,
    val studyCount: Long = 0L,
    val achievementsCount: Long = 0L,
    val onlineStatus: String = "online",
    val publicVisible: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toDomain(): PublicProfileDoc = PublicProfileDoc(
        id = id.ifBlank { userId },
        userId = userId.ifBlank { id },
        username = username,
        bio = bio,
        countryIso = countryIso,
        fideFederation = fideFederation,
        bulletRating = bulletRating,
        blitzRating = blitzRating,
        rapidRating = rapidRating,
        classicalRating = classicalRating,
        puzzleRating = puzzleRating,
        gamesPlayed = gamesPlayed,
        wins = wins,
        draws = draws,
        losses = losses,
        studyCount = studyCount,
        achievementsCount = achievementsCount,
        onlineStatus = onlineStatus,
        publicVisible = publicVisible,
        createdAtMs = createdAt?.toDate()?.time ?: 0L,
        updatedAtMs = updatedAt?.toDate()?.time ?: 0L,
    )
}

@Keep
@IgnoreExtraProperties
data class FirestoreRatingHistoryEntry(
    @DocumentId val id: String = "",
    val timeCategory: String = "blitz",
    val rating: Long = 1500L,
    val delta: Long = 0L,
    val gameId: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
) {
    fun toDomain(): RatingHistoryPoint = RatingHistoryPoint(
        id = id,
        timeCategory = timeCategory,
        rating = rating.toInt(),
        delta = delta.toInt(),
        gameId = gameId,
        recordedAtMs = createdAt?.toDate()?.time ?: 0L,
    )
}

@Keep
@IgnoreExtraProperties
data class FirestoreMatchTicket(
    @DocumentId val id: String = "",
    val userId: String = "",
    val username: String = "",
    val rating: Long = 1500L,
    val variant: String = "STANDARD",
    val timeControl: String = "5+3",
    val ratedGame: Boolean = true,
    val minRating: Long = 100L,
    val maxRating: Long = 4000L,
    val status: String = "waiting",
    val matchedGameId: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toDomain(): MatchTicketDoc = MatchTicketDoc(
        id = id,
        userId = userId,
        username = username,
        rating = rating,
        variant = variant,
        timeControl = timeControl,
        ratedGame = ratedGame,
        minRating = minRating,
        maxRating = maxRating,
        status = status,
        matchedGameId = matchedGameId,
        createdAtMs = createdAt?.toDate()?.time ?: 0L,
        updatedAtMs = updatedAt?.toDate()?.time ?: 0L,
    )
}

@Keep
@IgnoreExtraProperties
data class FirestoreOnlineGame(
    @DocumentId val id: String = "",
    val whiteUid: String = "",
    val blackUid: String = "",
    val whiteName: String = "",
    val blackName: String = "",
    val participantUids: List<String> = emptyList(),
    val variant: String = "STANDARD",
    val timeControl: String = "5+3",
    val initialTimeMs: Long = 300_000L,
    val incrementMs: Long = 3_000L,
    val delayMs: Long = 0L,
    val ratedGame: Boolean = true,
    val status: String = "active",
    val fen: String = "",
    val pgn: String = "",
    val lastMoveUci: String = "",
    val moveCount: Long = 0L,
    val turn: String = "w",
    val whiteTimeMs: Long = 300_000L,
    val blackTimeMs: Long = 300_000L,
    val whiteConnected: Boolean = true,
    val blackConnected: Boolean = true,
    val drawOfferBy: String = "",
    val takebackOfferBy: String = "",
    val result: String = "",
    val resultReason: String = "",
    val winnerUid: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toDomain(): OnlineGameDoc = OnlineGameDoc(
        id = id,
        whiteUid = whiteUid,
        blackUid = blackUid,
        whiteName = whiteName,
        blackName = blackName,
        participantUids = participantUids,
        variant = variant,
        timeControl = timeControl,
        initialTimeMs = initialTimeMs,
        incrementMs = incrementMs,
        delayMs = delayMs,
        ratedGame = ratedGame,
        status = status,
        fen = fen,
        pgn = pgn,
        lastMoveUci = lastMoveUci,
        moveCount = moveCount,
        turn = turn,
        whiteTimeMs = whiteTimeMs,
        blackTimeMs = blackTimeMs,
        whiteConnected = whiteConnected,
        blackConnected = blackConnected,
        drawOfferBy = drawOfferBy,
        takebackOfferBy = takebackOfferBy,
        result = result,
        resultReason = resultReason,
        winnerUid = winnerUid,
        serverTimestampMs = updatedAt?.toDate()?.time ?: createdAt?.toDate()?.time ?: System.currentTimeMillis(),
    )
}

@Keep
@IgnoreExtraProperties
data class FirestoreGameChatMessage(
    @DocumentId val id: String = "",
    val senderUid: String = "",
    val senderName: String = "",
    val text: String = "",
    val participantUids: List<String> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null,
) {
    fun toDomain(): GameChatMessageDoc = GameChatMessageDoc(
        id = id,
        senderUid = senderUid,
        senderName = senderName,
        text = text,
        participantUids = participantUids,
        createdAtMs = createdAt?.toDate()?.time ?: 0L,
    )
}

@Keep
@IgnoreExtraProperties
data class FirestoreFriendship(
    @DocumentId val id: String = "",
    val requesterUid: String = "",
    val recipientUid: String = "",
    val memberUids: List<String> = emptyList(),
    val requesterName: String = "",
    val recipientName: String = "",
    val status: String = "pending",
    val onlineStatus: String = "offline",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toDomain(): FriendshipDoc = FriendshipDoc(
        id = id,
        requesterUid = requesterUid,
        recipientUid = recipientUid,
        memberUids = memberUids,
        requesterName = requesterName,
        recipientName = recipientName,
        status = status,
        onlineStatus = onlineStatus,
        updatedAtMs = updatedAt?.toDate()?.time ?: createdAt?.toDate()?.time ?: 0L,
    )
}

@Keep
@IgnoreExtraProperties
data class FirestoreMessageThread(
    @DocumentId val id: String = "",
    val memberUids: List<String> = emptyList(),
    val lastMessage: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toDomain(): MessageThreadDoc = MessageThreadDoc(
        id = id,
        memberUids = memberUids,
        lastMessage = lastMessage,
        updatedAtMs = updatedAt?.toDate()?.time ?: createdAt?.toDate()?.time ?: 0L,
    )
}

@Keep
@IgnoreExtraProperties
data class FirestoreDirectMessage(
    @DocumentId val id: String = "",
    val senderUid: String = "",
    val senderName: String = "",
    val text: String = "",
    val memberUids: List<String> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null,
) {
    fun toDomain(): DirectMessageDoc = DirectMessageDoc(
        id = id,
        senderUid = senderUid,
        senderName = senderName,
        text = text,
        memberUids = memberUids,
        createdAtMs = createdAt?.toDate()?.time ?: 0L,
    )
}

@Keep
@IgnoreExtraProperties
data class FirestoreCloudStudy(
    @DocumentId val id: String = "",
    val ownerUid: String = "",
    val ownerName: String = "",
    val title: String = "",
    val description: String = "",
    val pgn: String = "",
    val tags: List<String> = emptyList(),
    val publicVisible: Boolean = true,
    val collaboratorUids: List<String> = emptyList(),
    val chapterCount: Long = 1L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toDomain(): CloudStudyDoc = CloudStudyDoc(
        id = id,
        ownerUid = ownerUid,
        ownerName = ownerName,
        title = title,
        description = description,
        pgn = pgn,
        tags = tags,
        publicVisible = publicVisible,
        collaboratorUids = collaboratorUids,
        chapterCount = chapterCount,
        updatedAtMs = updatedAt?.toDate()?.time ?: createdAt?.toDate()?.time ?: 0L,
    )
}

@Keep
@IgnoreExtraProperties
data class FirestoreClub(
    @DocumentId val id: String = "",
    val ownerUid: String = "",
    val name: String = "",
    val description: String = "",
    val countryIso: String = "BD",
    val memberUids: List<String> = emptyList(),
    val memberCount: Long = 1L,
    val publicVisible: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toDomain(): ClubDoc = ClubDoc(
        id = id,
        ownerUid = ownerUid,
        name = name,
        description = description,
        countryIso = countryIso,
        memberUids = memberUids,
        memberCount = memberCount,
        publicVisible = publicVisible,
        updatedAtMs = updatedAt?.toDate()?.time ?: createdAt?.toDate()?.time ?: 0L,
    )
}

@Keep
@IgnoreExtraProperties
data class FirestoreTeam(
    @DocumentId val id: String = "",
    val captainUid: String = "",
    val name: String = "",
    val description: String = "",
    val memberUids: List<String> = emptyList(),
    val ratingAvg: Long = 1500L,
    val publicVisible: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toDomain(): TeamDoc = TeamDoc(
        id = id,
        captainUid = captainUid,
        name = name,
        description = description,
        memberUids = memberUids,
        ratingAvg = ratingAvg,
        publicVisible = publicVisible,
        updatedAtMs = updatedAt?.toDate()?.time ?: createdAt?.toDate()?.time ?: 0L,
    )
}

@Keep
@IgnoreExtraProperties
data class FirestoreTournament(
    @DocumentId val id: String = "",
    val creatorUid: String = "",
    val name: String = "",
    val format: String = "arena",
    val variant: String = "STANDARD",
    val timeControl: String = "3+2",
    val ratedGame: Boolean = true,
    val status: String = "active",
    val round: Long = 1L,
    val maxRounds: Long = 5L,
    val participantUids: List<String> = emptyList(),
    val publicVisible: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toDomain(): TournamentDoc = TournamentDoc(
        id = id,
        creatorUid = creatorUid,
        name = name,
        format = format,
        variant = variant,
        timeControl = timeControl,
        ratedGame = ratedGame,
        status = status,
        round = round,
        maxRounds = maxRounds,
        participantUids = participantUids,
        publicVisible = publicVisible,
        updatedAtMs = updatedAt?.toDate()?.time ?: createdAt?.toDate()?.time ?: 0L,
    )
}

@Keep
@IgnoreExtraProperties
data class FirestoreTournamentEntry(
    @DocumentId val id: String = "",
    val userId: String = "",
    val username: String = "",
    val rating: Long = 1500L,
    val points: Long = 0L,
    val streak: Long = 0L,
    val gamesPlayed: Long = 0L,
    val publicVisible: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
) {
    fun toDomain(): TournamentEntryDoc = TournamentEntryDoc(
        id = id,
        userId = userId,
        username = username,
        rating = rating,
        points = points,
        streak = streak,
        gamesPlayed = gamesPlayed,
    )
}

@Keep
@IgnoreExtraProperties
data class FirestoreAbuseReport(
    @DocumentId val id: String = "",
    val reporterUid: String = "",
    val targetUid: String = "",
    val category: String = "",
    val details: String = "",
    val status: String = "open",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toDomain(): AbuseReportDoc = AbuseReportDoc(
        id = id,
        reporterUid = reporterUid,
        targetUid = targetUid,
        category = category,
        details = details,
        status = status,
        createdAtMs = createdAt?.toDate()?.time ?: 0L,
    )
}

@Keep
@IgnoreExtraProperties
data class FirestoreDailyPuzzle(
    @DocumentId val id: String = "",
    val puzzleDate: String = "",
    val title: String = "Daily Puzzle",
    val fen: String = "",
    val solutionUci: List<String> = emptyList(),
    val rating: Long = 1500L,
    val themes: List<String> = emptyList(),
    val hint: String = "",
    val explanation: String = "",
) {
    fun toDomain(): DailyPuzzleDoc = DailyPuzzleDoc(
        id = id.ifBlank { puzzleDate },
        puzzleDate = puzzleDate.ifBlank { id },
        title = title.ifBlank { "Daily Tactical Puzzle" },
        fen = fen,
        solutionUci = solutionUci,
        rating = rating.toInt().coerceIn(400, 3500),
        themes = themes.ifEmpty { listOf("Tactics") },
        hint = hint.ifBlank { "Look for forcing checks, captures, and undefended pieces." },
        explanation = explanation.ifBlank { "Daily Puzzle challenge." },
    )
}
