package com.example

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.example.auth.findActivity
import com.example.chess.ChessBoardState
import com.example.chess.ChessEngine
import com.example.chess.EngineAddonProfile
import com.example.chess.MoveGenerator
import com.example.chess.NnueWeightsProfile
import com.example.chess.UciChessEngine
import com.example.data.local.AppSettings
import com.example.data.remote.DailyPuzzleDoc
import com.example.data.remote.NetworkPingReport
import com.example.data.remote.PingEndpointResult
import com.example.data.remote.PingQuality
import com.example.data.remote.RatingHistoryPoint
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.ProfileAndLookupTab
import com.example.ui.screens.SettingsAndAboutScreen
import com.example.ui.theme.ChessBoardThemes
import com.example.ui.theme.ChessHubTheme
import com.example.ui.theme.ChessPieceStyles
import com.example.viewmodel.GeminiChessCoachViewModel
import com.example.viewmodel.PlayMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.SocketTimeoutException
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp")
class GamebitFeaturesUpgradeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `engine addon profiles and NNUE weights run fast within time cap`() = runBlocking {
        val weights = NnueWeightsProfile(
            fileName = "test-small.nnue",
            internalPath = "/tmp/test-small.nnue",
            sizeBytes = 2048L,
            formatInfo = "SF-NNUE • 2.0 KB • #abcd1234",
            sha256Short = "abcd1234",
            squareWeights = IntArray(64) { if (it in 24..39) 6 else 0 },
        )
        val stockfish = ChessEngine(
            lowMemoryMode = false,
            engineAddonId = EngineAddonProfile.STOCKFISH_NNUE.id,
            nnueWeights = weights,
            threads = 2,
            hashMb = 16,
        )
        val maia = ChessEngine(
            lowMemoryMode = false,
            engineAddonId = EngineAddonProfile.MAIA_HUMAN.id,
            nnueWeights = null,
            threads = 1,
            hashMb = 8,
        )

        val fen = "r1bqkbnr/pppp1ppp/2n5/4p3/2B1P3/5N2/PPPP1PPP/RNBQK2R b KQkq - 3 3"
        val board = ChessBoardState.fromFen(fen).getOrThrow()

        val t0 = System.currentTimeMillis()
        val sfLine = stockfish.evaluateBest(board, depth = 3, timeLimitMs = 450L)
        val elapsedSf = System.currentTimeMillis() - t0
        assertNotNull(sfLine)
        assertTrue(MoveGenerator.legalMoves(board).any { it.uci == sfLine!!.pvMoves.first().uci })
        assertTrue("Expected Stockfish-NNUE time cap under 1200ms, took ${elapsedSf}ms", elapsedSf < 1200L)

        val maiaLine = maia.evaluateBest(board, depth = 2, timeLimitMs = 400L)
        assertNotNull(maiaLine)
        assertTrue(MoveGenerator.legalMoves(board).any { it.uci == maiaLine!!.pvMoves.first().uci })

        val uci = UciChessEngine(initialAddonId = EngineAddonProfile.STOCKFISH_NNUE.id, initialNnueWeights = weights)
        val uciInfo = uci.sendCommand("uci")
        assertTrue(uciInfo.any { it.contains("Stockfish NNUE Hybrid") })
        assertTrue(uciInfo.any { it.contains("Use NNUE type check default true") })
        uci.sendCommand("setoption name EngineAddon value maia_human")
        assertEquals(EngineAddonProfile.MAIA_HUMAN.id, uci.optionEngineAddon)
    }

    @Test
    fun `findActivity unwraps nested ContextWrapper and returns null for Application context`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        val wrappedTwice = ContextWrapper(ContextWrapper(activity))

        assertSame(activity, wrappedTwice.findActivity())

        val appCtx = ApplicationProvider.getApplicationContext<Context>()
        assertNull(appCtx.findActivity())
    }

    @Test
    fun `Gemini formatGeminiError maps network timeout quota and appcheck clearly`() {
        val offlineMsg = GeminiChessCoachViewModel.formatGeminiError(UnknownHostException("generativelanguage.googleapis.com"))
        assertTrue(offlineMsg.contains("Network", ignoreCase = true) || offlineMsg.contains("connection", ignoreCase = true))

        val timeoutMsg = GeminiChessCoachViewModel.formatGeminiError(SocketTimeoutException("Read timed out"))
        assertTrue(timeoutMsg.contains("timed out", ignoreCase = true))

        val quotaMsg = GeminiChessCoachViewModel.formatGeminiError(RuntimeException("HTTP 429 quota exceeded"))
        assertTrue(quotaMsg.contains("busy", ignoreCase = true) || quotaMsg.contains("limit", ignoreCase = true))

        val appCheckMsg = GeminiChessCoachViewModel.formatGeminiError(RuntimeException("403 App Check token rejected"))
        assertTrue(appCheckMsg.contains("App Check", ignoreCase = true) || appCheckMsg.contains("denied", ignoreCase = true))
    }

    @Test
    fun `HomeScreen renders interactive Daily Puzzle card and board themes count expanded cleanly`() {
        assertTrue(ChessBoardThemes.size >= 8)
        assertEquals("high_contrast", ChessBoardThemes[ChessBoardThemes.lastIndex - 1].id)
        assertEquals("colorblind", ChessBoardThemes.last().id)
        assertTrue(ChessPieceStyles.size >= 9)

        val puzzle = DailyPuzzleDoc(
            id = "test_daily_1",
            puzzleDate = "2026-12-07",
            title = "Back-Rank Mate Test",
            fen = "6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 1",
            solutionUci = listOf("d1d8"),
            rating = 1420,
            themes = listOf("Mate in 1", "Back Rank"),
            hint = "Slide the rook to the eighth rank.",
            explanation = "Rd8# delivers an immediate back-rank checkmate.",
        )

        composeRule.setContent {
            ChessHubTheme(darkTheme = true) {
                HomeScreen(
                    isOnline = false,
                    settings = AppSettings(reducedAnimations = true),
                    myProfile = null,
                    recentGames = emptyList(),
                    activeLocalMoveCount = 0,
                    tournaments = emptyList(),
                    isMusicPlaying = false,
                    onQuickPlayPreset = { _, _, _: PlayMode -> },
                    onNavigateToTab = {},
                    onOpenPuzzleMode = {},
                    onOpenReviewForGame = {},
                    onOpenSettings = {},
                    onOpenMusicPlayer = {},
                    onOpenNewsReader = {},
                    onToggleHomeCard = {},
                    onReorderHomeCard = { _, _ -> },
                    onSwitchToOnlineSignIn = {},
                    dailyPuzzle = puzzle,
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("card_daily_puzzle").assertIsDisplayed()
        composeRule.onNodeWithTag("home_daily_puzzle_board").assertIsDisplayed()
        composeRule.onNodeWithText("Back-Rank Mate Test").assertIsDisplayed()
        composeRule.onNodeWithText("Hint").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Hint: Slide the rook to the eighth rank.").assertIsDisplayed()
    }

    @Test
    fun `ProfileAndLookupTab displays EloProgressChartCard inside profile_ratings_card`() {
        val history = listOf(
            RatingHistoryPoint("2026-12-01", "blitz", 1210, 10),
            RatingHistoryPoint("2026-12-03", "blitz", 1245, 35),
            RatingHistoryPoint("2026-12-07", "blitz", 1290, 45),
        )

        composeRule.setContent {
            ChessHubTheme(darkTheme = true) {
                ProfileAndLookupTab(
                    isOnline = true,
                    settings = AppSettings(localDisplayName = "arko_chess"),
                    myProfile = null,
                    externalSummary = null,
                    onRequestSignIn = {},
                    onUpdateProfile = { _, _, _, _, _ -> },
                    onUpdateLocalIdentity = { _, _ -> },
                    onAvatarSelected = {},
                    onLookupExternalPlayer = { _, _ -> },
                    onImportExternalPgn = {},
                    onSignOut = {},
                    ratingHistory = history,
                )
            }
        }

        composeRule.onNodeWithTag("profile_lazy_column").performScrollToNode(hasTestTag("profile_ratings_card"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("profile_ratings_card").assertIsDisplayed()
        composeRule.onNodeWithTag("profile_elo_progress_chart").assertIsDisplayed()
    }

    @Test
    fun `SettingsAndAboutScreen renders customization manager, engine manager, NNUE card, and ping card`() {
        var resetClicked = false
        var selectedEngine = ""
        var pingClicked = false
        val report = NetworkPingReport(
            measuredAtMs = 1_700_000_000_000L,
            averageLatencyMs = 42L,
            quality = PingQuality.EXCELLENT,
            endpoints = listOf(
                PingEndpointResult("Firebase & Cloud", "https://www.gstatic.com/generate_204", 35L, true, "HTTP 204"),
                PingEndpointResult("Lichess API", "https://lichess.org/api/tv/channels", 49L, true, "HTTP 200"),
            ),
        )

        composeRule.setContent {
            ChessHubTheme(darkTheme = true) {
                SettingsAndAboutScreen(
                    settings = AppSettings(
                        boardThemeId = "obsidian_gold",
                        pieceStyleId = "gothic",
                        preferredEngineId = EngineAddonProfile.GAMEBIT_STANDARD.id,
                    ),
                    isLowRamDevice = false,
                    onBack = {},
                    onDarkThemeChange = {},
                    onHighContrastChange = {},
                    onBoardThemeChange = {},
                    onPieceStyleChange = {},
                    onShowCoordsChange = {},
                    onShowLegalChange = {},
                    onShowLastMoveChange = {},
                    onMoveAnimationChange = {},
                    onReducedAnimationsChange = {},
                    onAnimationSpeedChange = {},
                    onLowMemoryChange = {},
                    onAutoQueenChange = {},
                    onConfirmMoveChange = {},
                    onPremoveChange = {},
                    onCoordNotationChange = {},
                    onSoundChange = {},
                    onSoundVolumeChange = {},
                    onSfxFlagChange = { _, _ -> },
                    onHapticsChange = {},
                    onBotVoiceChange = {},
                    onTrainerVoiceChange = {},
                    onVoiceVolumeChange = {},
                    onMusicEnabledChange = {},
                    onMusicVolumeChange = {},
                    onMusicScopeChange = { _, _ -> },
                    onLowMemAudioChange = {},
                    onOpenMusicPlayer = {},
                    onEvalBarChange = {},
                    onBestMoveArrowChange = {},
                    onThreatArrowChange = {},
                    onAllowBoardArrowsChange = {},
                    onEngineDepthChange = {},
                    onEngineMultiPvChange = {},
                    onOpeningBookChange = {},
                    onOpeningRecogChange = {},
                    onGambitRecogChange = {},
                    onEndgameRecogChange = {},
                    onAllowChatChange = {},
                    onSocialFeedChange = {},
                    onNotificationsChange = {},
                    onFontScaleChange = {},
                    onLanguageChange = {},
                    onClearNewsCache = {},
                    onPreferredEngineChange = { selectedEngine = it },
                    onResetCustomization = { resetClicked = true },
                    pingReport = report,
                    isPinging = false,
                    onRunPingDiagnostics = { pingClicked = true },
                )
            }
        }

        composeRule.onNodeWithTag("settings_customization_manager_card").assertIsDisplayed()
        composeRule.onNodeWithTag("reset_customization_btn").performClick()
        assertTrue(resetClicked)

        composeRule.onNodeWithTag("settings_lazy_column").performScrollToNode(hasTestTag("settings_engine_addon_card"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_engine_addon_card").assertIsDisplayed()
        composeRule.onNodeWithTag("select_engine_stockfish_nnue").performClick()
        assertEquals("stockfish_nnue", selectedEngine)

        composeRule.onNodeWithTag("settings_lazy_column").performScrollToNode(hasTestTag("settings_nnue_addon_card"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_nnue_addon_card").assertIsDisplayed()

        composeRule.onNodeWithTag("settings_lazy_column").performScrollToNode(hasTestTag("settings_ping_card"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_ping_card").assertIsDisplayed()
        composeRule.onNodeWithText("49 ms (HTTP 200)").assertIsDisplayed()
        composeRule.onNodeWithTag("run_ping_test_btn").performClick()
        assertTrue(pingClicked)
    }
}
