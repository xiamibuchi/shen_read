package io.shenread.core.datastore

import io.shenread.core.model.settings.ReaderSettings
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTurnPreferencesTest {
    @Test fun turnPreferencesRoundTripAndLegacyFilesKeepDefaults() {
        val settings = ReaderSettings(autoTurnIntervalSeconds = 40, volumeKeyPageTurn = false)
        val decoded = ReaderAppearanceCodec.decode(ReaderAppearanceCodec.encode(settings))
        assertEquals(40, decoded.autoTurnIntervalSeconds)
        assertFalse(decoded.volumeKeyPageTurn)

        val legacy = ReaderAppearanceCodec.decode(JSONObject("""{"size":18,"pageTurn":"SLIDE"}"""))
        assertEquals(ReaderSettings.DEFAULT_AUTO_TURN_INTERVAL_SECONDS, legacy.autoTurnIntervalSeconds)
        assertTrue(legacy.volumeKeyPageTurn)
    }

    @Test fun bookOverridesNeverPinGlobalTurnPreferences() {
        val global = ReaderSettings(autoTurnIntervalSeconds = 60, volumeKeyPageTurn = true)
        val updated = global.copy(autoTurnIntervalSeconds = 90, volumeKeyPageTurn = false)
        val overrides = JSONObject()
        ReaderAppearanceCodec.editBookOverrides(overrides, global, updated, false)
        assertFalse(overrides.has("autoTurnInterval"))
        assertFalse(overrides.has("volumeKeyPageTurn"))

        val effective = ReaderAppearanceCodec.withBookOverrides(global, overrides)
        assertEquals(60, effective.autoTurnIntervalSeconds)
        assertTrue(effective.volumeKeyPageTurn)
    }
}
