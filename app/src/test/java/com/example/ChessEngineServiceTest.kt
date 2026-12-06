package com.example

import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.chess.ChessBoardState
import com.example.chess.ChessEngineService
import com.example.chess.EngineServiceState
import com.example.chess.MoveGenerator
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ChessEngineServiceTest {

    @Test
    fun `ChessEngineService binds and runs analysis on dedicated background worker thread`(): Unit = runBlocking {
        val controller = Robolectric.buildService(ChessEngineService::class.java).create()
        val binder = controller.get().onBind(Intent()) as ChessEngineService.LocalBinder
        val service = binder.getService()

        service.startPositionAnalysis(
            state = ChessBoardState.standard(),
            maxDepth = 2,
            multiPv = 2,
            includeThreatArrow = false,
        )

        var attempts = 0
        while (service.engineLines.value.isEmpty() && attempts < 80) {
            delay(50)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            attempts++
        }

        assertTrue("Expected engine lines from ChessEngineService", service.engineLines.value.isNotEmpty())
        val workerName = service.workerThreadName.value
        assertTrue(
            "Expected dedicated service worker thread, got: $workerName",
            workerName.startsWith(ChessEngineService.WORKER_THREAD_PREFIX),
        )
        assertFalse("Engine must never execute on main thread: $workerName", workerName.contains("(main)"))

        controller.destroy()
        assertEquals(EngineServiceState.STOPPED, service.serviceState.value)
    }

    @Test
    fun `ChessEngineService runs full game review off main thread and restores idle state`(): Unit = runBlocking {
        val controller = Robolectric.buildService(ChessEngineService::class.java).create()
        val service = (controller.get().onBind(Intent()) as ChessEngineService.LocalBinder).getService()

        var state = ChessBoardState.standard()
        val moves = listOf("e2e4", "e7e5", "g1f3", "b8c6").map { uci ->
            val mv = MoveGenerator.legalMoves(state).first { it.uci == uci }
            state = MoveGenerator.applyMoveUnchecked(state, mv)
            mv
        }

        val report = service.runFullGameReview(
            initialState = ChessBoardState.standard(),
            moves = moves,
            useOpeningBook = true,
            lowMemoryModeOverride = true,
        )

        assertNotNull(report)
        assertEquals(4, report.moves.size)
        assertEquals(EngineServiceState.IDLE, service.serviceState.value)
        assertTrue(service.workerThreadName.value.startsWith(ChessEngineService.WORKER_THREAD_PREFIX))

        controller.destroy()
    }

    @Test
    fun `ChessEngineService handles stop intent cleanly`() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val stopIntent = Intent(ctx, ChessEngineService::class.java).apply {
            action = ChessEngineService.ACTION_STOP_ENGINE
        }
        val controller = Robolectric.buildService(ChessEngineService::class.java, stopIntent).create().startCommand(0, 1)
        val service = controller.get()

        assertEquals(EngineServiceState.STOPPED, service.serviceState.value)
        assertFalse(service.isSearching.value)

        controller.destroy()
    }
}
