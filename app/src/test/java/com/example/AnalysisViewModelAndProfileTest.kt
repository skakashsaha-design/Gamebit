package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import com.example.chess.ChessEngine
import com.example.chess.EngineEvaluation
import com.example.chess.UciChessEngine
import com.example.data.local.AppSettings
import com.example.ui.screens.ProfileAndLookupTab
import com.example.ui.theme.ChessHubTheme
import com.example.viewmodel.AnalysisViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp")
class AnalysisViewModelAndProfileTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeStockfishBridgeEngine : ChessEngine {
        override val engineName: String = "FakeStockfishJNI"
        private val _eval = MutableStateFlow<EngineEvaluation?>(null)
        override val evaluationFlow: StateFlow<EngineEvaluation?> = _eval.asStateFlow()
        private val _searching = MutableStateFlow(false)
        override val isSearching: StateFlow<Boolean> = _searching.asStateFlow()
        private val _raw = MutableStateFlow<List<String>>(emptyList())
        override val rawOutputFlow: StateFlow<List<String>> = _raw.asStateFlow()

        var initialized = false
        var lastPositionFen: String? = null
        var stopped = false

        override suspend fun initialize(): Result<Unit> {
            initialized = true
            return Result.success(Unit)
        }

        override suspend fun position(fen: String, movesUci: List<String>) {
            lastPositionFen = fen
        }

        override suspend fun go(depth: Int, moveTimeMs: Long?, multiPv: Int): Flow<EngineEvaluation> = flow {
            _searching.value = true
            val result = EngineEvaluation(
                centipawnScore = 42,
                bestMoveUci = "e7e5",
                bestMoveSan = "e5",
                depth = depth,
                nodes = 12_500L,
                nps = 250_000L,
                pvUci = listOf("e7e5", "g1f3"),
                pvSan = listOf("e5", "Nf3"),
            )
            _eval.value = result
            emit(result)
            _searching.value = false
        }

        override suspend fun stop() {
            stopped = true
            _searching.value = false
        }
    }

    @Test
    fun `AnalysisViewModel interacts with ChessEngine interface and exposes centipawn and bestMove flows`(): Unit = runBlocking {
        val fakeEngine = FakeStockfishBridgeEngine()
        val vm = AnalysisViewModel(engine = fakeEngine, autoAnalyzeOnBoardChange = true)

        assertTrue(vm.playUciMove("e2e4"))
        assertEquals(listOf("e4"), vm.moveHistorySan.value)

        var tries = 0
        while (vm.centipawnScore.value == null && tries < 60) {
            delay(25)
            tries++
        }

        assertTrue(fakeEngine.initialized)
        assertNotNull(fakeEngine.lastPositionFen)
        assertEquals(42, vm.centipawnScore.value)
        assertEquals("e7e5", vm.bestMove.value)
        assertEquals("e5", vm.bestMoveSan.value)

        vm.stopAnalysis()
        delay(30)
        assertTrue(fakeEngine.stopped)
        assertTrue(vm.undoMove())
        assertTrue(vm.moveHistorySan.value.isEmpty())
    }

    @Test
    fun `UciChessEngine implements ChessEngine interface for initialize position go stop`(): Unit = runBlocking {
        val engine: ChessEngine = UciChessEngine(lowMemoryMode = true)
        assertTrue(engine.initialize().isSuccess)
        engine.position("startpos", listOf("e2e4", "e7e5"))
        var latest: EngineEvaluation? = null
        engine.go(depth = 1, moveTimeMs = 500L, multiPv = 1).collect { eval ->
            latest = eval
        }
        assertNotNull(latest)
        assertNotNull(latest?.bestMoveUci)
        engine.stop()
        engine.shutdown()
    }

    @Test
    fun `ProfileAndLookupTab renders full profile hierarchy in order`() {
        composeRule.setContent {
            ChessHubTheme(darkTheme = true) {
                ProfileAndLookupTab(
                    isOnline = false,
                    settings = AppSettings(
                        localDisplayName = "arko_chess",
                        localFirstName = "Arko",
                        localLastName = "Sen",
                        localBio = "Endgame specialist",
                        countryIso = "BD",
                        fideFederation = "BAN",
                    ),
                    myProfile = null,
                    externalSummary = null,
                    onRequestSignIn = {},
                    onUpdateProfile = { _, _, _, _, _ -> },
                    onUpdateLocalIdentity = { _, _ -> },
                    onAvatarSelected = {},
                    onLookupExternalPlayer = { _, _ -> },
                    onImportExternalPgn = {},
                    onSignOut = {},
                )
            }
        }

        composeRule.onNodeWithTag("profile_lazy_column").performScrollToIndex(0)
        listOf(
            "profile_hero_card",
            "profile_username_text",
            "profile_full_name_text",
            "profile_bio_text",
            "profile_fair_play_badge",
            "profile_country_badge",
        ).forEach { tag ->
            composeRule.onNodeWithTag(tag).assertIsDisplayed()
        }

        val orderedSections = listOf(
            2 to "profile_ratings_card",
            3 to "profile_friends_card",
            4 to "profile_awards_card",
            5 to "profile_achievements_card",
            6 to "profile_local_history_card",
        )
        orderedSections.forEach { (index, tag) ->
            composeRule.onNodeWithTag("profile_lazy_column").performScrollToIndex(index)
            composeRule.onNodeWithTag(tag).assertIsDisplayed()
        }
    }
}
