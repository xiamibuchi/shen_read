package io.shenread.feature.reader

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderPageTurnControlsTest {
    private fun handlers(
        next: () -> Boolean = { true },
        previous: () -> Boolean = { true },
        canNext: () -> Boolean = { true },
        paused: () -> Boolean = { false },
    ) = ReaderPageTurnControls.Handlers(next, previous, canNext, paused)

    @Test fun withoutASurfaceNothingTurnsAndSetupStaysHidden() {
        val controls = ReaderPageTurnControls()
        assertFalse(controls.supported)
        assertFalse(controls.canForward)
        assertFalse(controls.turn(true))
        assertFalse(controls.paused())
    }

    @Test fun turnsFollowTheVisibleSurfaceAndItsBoundary() {
        val controls = ReaderPageTurnControls()
        var forward = 0
        var backward = 0
        var boundary = true
        var paused = false
        controls.bind(
            handlers(
                next = {
                    forward++
                    boundary
                },
                previous = {
                    backward++
                    true
                },
                canNext = { boundary },
                paused = { paused },
            ),
        )
        assertTrue(controls.supported)
        assertTrue(controls.canForward)
        assertTrue(controls.turn(true))
        assertTrue(controls.turn(false))
        assertEquals(1, forward)
        assertEquals(1, backward)
        boundary = false
        assertFalse(controls.canForward)
        assertFalse(controls.turn(true))
        paused = true
        assertTrue(controls.paused())
    }

    @Test fun pausingKeepsTheModeArmedUntilResumedOrStopped() {
        val controls = ReaderPageTurnControls()
        controls.toggleAutoTurnPause()
        assertFalse(controls.pausedByUser)
        controls.startAutoTurn()
        assertTrue(controls.autoTurn)
        assertFalse(controls.pausedByUser)
        controls.toggleAutoTurnPause()
        assertTrue(controls.pausedByUser)
        controls.toggleAutoTurnPause()
        assertFalse(controls.pausedByUser)
        controls.toggleAutoTurnPause()
        controls.stopAutoTurn()
        assertFalse(controls.autoTurn)
        assertFalse(controls.pausedByUser)
        controls.startAutoTurn()
        assertFalse(controls.pausedByUser)
    }

    @Test fun aUserPauseSkipsTheTickUntilResumedAndStopDisarmsIt() = runTest {
        val controls = ReaderPageTurnControls()
        var turns = 0
        controls.bind(
            handlers(next = {
                turns++
                true
            }),
        )
        controls.startAutoTurn()
        controls.toggleAutoTurnPause()
        assertEquals(AutoTurnStep.WAITING, autoTurnStep(controls))
        assertEquals(0, turns)
        controls.toggleAutoTurnPause()
        assertEquals(AutoTurnStep.WAITING, autoTurnStep(controls))
        assertEquals(1, turns)
        controls.stopAutoTurn()
        assertEquals(AutoTurnStep.INACTIVE, autoTurnStep(controls))
    }

    @Test fun sleepTimerExpiresAgainstTheInjectedClockAndStopsWithTheMode() {
        var now = 0L
        val controls = ReaderPageTurnControls(now = { now })
        controls.startAutoTurn()
        controls.setStopTimer(30)
        assertEquals(30, controls.stopAfterMinutes)
        assertEquals(30 * 60_000L, controls.stopTimerRemainingMillis())
        now += 29 * 60_000L
        assertEquals(60_000L, controls.stopTimerRemainingMillis())
        controls.clearStopTimer()
        assertEquals(0, controls.stopAfterMinutes)
        assertNull(controls.stopTimerRemainingMillis())
        controls.setStopTimer(15)
        controls.stopAutoTurn()
        assertEquals(0, controls.stopAfterMinutes)
        assertNull(controls.stopTimerRemainingMillis())
    }

    @Test fun theChromeEntryRequestsTheVisibleSettingsSheetOncePerTap() {
        val controls = ReaderPageTurnControls()
        assertEquals(0, controls.settingsRequest)
        controls.openSettings()
        controls.openSettings()
        assertEquals(2, controls.settingsRequest)
    }

    @Test fun aReplacedSurfaceOwnsTheHandlersUntilItLeaves() {
        val controls = ReaderPageTurnControls()
        var old = 0
        var current = 0
        val leaving = handlers(next = {
            old++
            true
        })
        val entering = handlers(next = {
            current++
            true
        })
        controls.bind(leaving)
        controls.bind(entering)
        controls.unbind(leaving)
        assertTrue(controls.supported)
        controls.turn(true)
        assertEquals(0, old)
        assertEquals(1, current)
        controls.unbind(entering)
        assertFalse(controls.supported)
    }
}
