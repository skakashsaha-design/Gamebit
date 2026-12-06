package com.example

import com.example.data.remote.FirestoreCloudStudy
import com.example.data.remote.FirestoreMatchTicket
import com.example.data.remote.FirestoreOnlineGame
import com.example.data.remote.FirestorePublicProfile
import com.example.data.remote.FirestoreTournament
import com.example.viewmodel.GeminiChessCoachViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FirebaseAndGeminiCoachTest {

    @Test
    fun `parseStructuredAnalysis parses valid Gemini JSON response cleanly`() {
        val rawJson = """
            {
              "assessment": "White has a slight central space advantage after d4 and c4.",
              "advantageSide": "White",
              "keyThreats": ["Bg5 pinning the f6 knight", "d5 central advance"],
              "candidatePlans": ["1. Bg5 Be7 2. e3", "Develop Qc2 and Rd1"],
              "tacticalMotifs": ["Pin", "Central breakthrough"],
              "studyTip": "Complete kingside development before opening the c-file."
            }
        """.trimIndent()

        val parsed = GeminiChessCoachViewModel.parseStructuredAnalysis(rawJson)
        assertEquals("White", parsed.advantageSide)
        assertEquals("White has a slight central space advantage after d4 and c4.", parsed.assessment)
        assertEquals(2, parsed.keyThreats.size)
        assertEquals(2, parsed.candidatePlans.size)
        assertEquals(listOf("Pin", "Central breakthrough"), parsed.tacticalMotifs)
        assertTrue(parsed.studyTip.contains("kingside development"))
    }

    @Test
    fun `parseStructuredAnalysis supplies safe defaults when optional fields omitted`() {
        val rawJson = """
            {
              "assessment": "Equal endgame.",
              "advantageSide": "Equal",
              "keyThreats": [],
              "candidatePlans": ["Centralize the king to d4"],
              "studyTip": "Activate your rook behind the passed pawn."
            }
        """.trimIndent()

        val parsed = GeminiChessCoachViewModel.parseStructuredAnalysis(rawJson)
        assertEquals("Equal", parsed.advantageSide)
        assertTrue(parsed.tacticalMotifs.isEmpty())
        assertEquals(1, parsed.candidatePlans.size)
    }

    @Test
    fun `firestore DTO domain mappers preserve document IDs and defaults`() {
        val profile = FirestorePublicProfile(
            id = "uid_123",
            userId = "uid_123",
            username = "GrandmasterX",
            blitzRating = 2150L,
        ).toDomain()
        assertEquals("uid_123", profile.id)
        assertEquals(2150L, profile.blitzRating)

        val ticket = FirestoreMatchTicket(
            id = "ticket_99",
            userId = "uid_123",
            status = "waiting",
        ).toDomain()
        assertEquals("ticket_99", ticket.id)
        assertEquals("waiting", ticket.status)

        val game = FirestoreOnlineGame(
            id = "game_77",
            whiteUid = "u1",
            blackUid = "u2",
            participantUids = listOf("u1", "u2"),
            moveCount = 4L,
        ).toDomain()
        assertEquals("game_77", game.id)
        assertEquals(4L, game.moveCount)

        val study = FirestoreCloudStudy(id = "study_5", title = "Sicilian Najdorf", chapterCount = 4L).toDomain()
        assertEquals("study_5", study.id)
        assertEquals(4L, study.chapterCount)

        val tournament = FirestoreTournament(id = "tour_2", name = "Arena Cup", format = "arena").toDomain()
        assertEquals("tour_2", tournament.id)
        assertEquals("arena", tournament.format)
    }
}
