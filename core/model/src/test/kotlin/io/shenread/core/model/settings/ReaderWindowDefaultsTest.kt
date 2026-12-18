package io.shenread.core.model.settings

import org.junit.Assert.*
import org.junit.Test

class ReaderWindowDefaultsTest {
    @Test fun defaultFollowsWindowClassWhileExplicitSizesNeverChange() {
        val defaults = ReaderSettings()
        assertEquals(18f, defaults.forReaderWindow(320).textSizeSp, 0f)
        assertEquals(18f, defaults.forReaderWindow(599).textSizeSp, 0f)
        assertEquals(22f, defaults.forReaderWindow(600).textSizeSp, 0f)
        assertEquals(22f, defaults.forReaderWindow(692).textSizeSp, 0f)
        assertEquals(18f, defaults.forReaderWindow(320).textSizeSp, 0f)
        for (width in listOf(320, 692, 1105)) {
            assertEquals(18f, defaults.copy(useDefaultTextSize = false).forReaderWindow(width).textSizeSp, 0f)
            assertEquals(24f, defaults.copy(textSizeSp = 24f).forReaderWindow(width).textSizeSp, 0f)
        }
    }
}
