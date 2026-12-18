package io.shenread.core.model.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTurnSettingsTest {
    @Test fun newReadingsStartAtThirtySecondsWithVolumeKeysEnabled() {
        val defaults = ReaderSettings()
        assertEquals(30, defaults.autoTurnIntervalSeconds)
        assertTrue(defaults.volumeKeyPageTurn)
        assertEquals(
            listOf(2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 20, 25, 30, 40, 50, 60, 90, 120),
            ReaderSettings.AUTO_TURN_INTERVAL_OPTIONS,
        )
    }

    @Test fun storedIntervalsSnapToAnOfferedOption() {
        assertEquals(2, ReaderSettings.autoTurnIntervalOption(1))
        assertEquals(7, ReaderSettings.autoTurnIntervalOption(7))
        assertEquals(9, ReaderSettings.autoTurnIntervalOption(9))
        assertEquals(30, ReaderSettings.autoTurnIntervalOption(31))
        assertEquals(120, ReaderSettings.autoTurnIntervalOption(Int.MAX_VALUE))
        assertEquals(
            50,
            ReaderSettings(autoTurnIntervalSeconds = 47).normalized().autoTurnIntervalSeconds,
        )
    }

    @Test fun normalizingKeepsTheVolumeKeyChoice() {
        val value = ReaderSettings(volumeKeyPageTurn = false).normalized()
        assertEquals(false, value.volumeKeyPageTurn)
    }
}
