package io.shenread.core.designsystem.window

import org.junit.Assert.assertEquals
import org.junit.Test

class ShenWindowSizeTest {
    @Test
    fun widthBreakpointsFollowTheAvailableWindow() {
        assertEquals(ShenWindowWidth.Compact, ShenWindowSize.calculate(599f, 800f).width)
        assertEquals(ShenWindowWidth.Medium, ShenWindowSize.calculate(600f, 800f).width)
        assertEquals(ShenWindowWidth.Medium, ShenWindowSize.calculate(839f, 800f).width)
        assertEquals(ShenWindowWidth.Expanded, ShenWindowSize.calculate(840f, 800f).width)
    }

    @Test
    fun heightBreakpointsIncludeShortLandscapeWindows() {
        assertEquals(ShenWindowHeight.Compact, ShenWindowSize.calculate(900f, 479f).height)
        assertEquals(ShenWindowHeight.Medium, ShenWindowSize.calculate(900f, 480f).height)
        assertEquals(ShenWindowHeight.Expanded, ShenWindowSize.calculate(900f, 900f).height)
    }
}
