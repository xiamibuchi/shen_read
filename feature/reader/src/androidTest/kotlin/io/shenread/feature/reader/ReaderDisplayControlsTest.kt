package io.shenread.feature.reader

import android.content.Intent
import android.os.BatteryManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import io.shenread.core.model.settings.ReaderScreenTimeout
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.core.ui.component.SettingsFormRow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

class ReaderDisplayControlsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun autoTurnControlsHoldAndReleaseTheReaderWindowFlag() {
        val controls = ReaderPageTurnControls()
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        var mounted by mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalReaderPageTurn provides controls) {
                if (mounted) rememberScreenLease(ReaderScreenTimeout.SYSTEM)
            }
        }
        fun assertAwake(expected: Boolean) {
            compose.runOnIdle { assertEquals(expected, compose.activity.window.attributes.flags and flag != 0) }
        }
        assertAwake(false)
        compose.runOnIdle { controls.startAutoTurn() }
        assertAwake(true)
        compose.runOnIdle { controls.toggleAutoTurnPause() }
        assertAwake(false)
        compose.runOnIdle { controls.toggleAutoTurnPause() }
        assertAwake(true)
        compose.runOnIdle { controls.stopAutoTurn() }
        assertAwake(false)
        compose.runOnIdle { controls.startAutoTurn() }
        assertAwake(true)
        compose.runOnIdle { mounted = false }
        assertAwake(false)
    }

    @Test fun chapterAndClockDefaultOnAndClockAppearsOnTheFooterLeft() {
        var settings by mutableStateOf(ReaderSettings())
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(320.dp).fillMaxHeight()) {
                    CompositionLocalProvider(LocalReaderDisplaySettings provides settings) {
                        ReaderChrome("验收书", "32%", {}, {}, {}, {}, {}, {}, chapter = "第一章")
                    }
                }
            }
        }
        compose.onNodeWithText("第一章").assertIsDisplayed()
        compose.onNodeWithTag("reader-time-battery").assertIsDisplayed()
        compose.runOnIdle { settings = settings.copy(showChapterName = false, showTimeBattery = true) }
        compose.onNodeWithText("第一章").assertDoesNotExist()
        val status = compose.onNodeWithTag("reader-time-battery").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val progress = compose.onNodeWithTag("reader-reading-progress").fetchSemanticsNode().boundsInRoot
        assertTrue(status.right < progress.left)
        compose.runOnIdle { settings = settings.copy(showTimeBattery = false) }
        compose.onNodeWithTag("reader-time-battery").assertDoesNotExist()
    }

    @Test fun settingValueAndChevronAreCentredWithOnlyFourDpBetweenThem() {
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(320.dp)) {
                    SettingsFormRow("翻页方式", value = "覆盖", onClick = {})
                }
            }
        }
        val value = compose.onNodeWithTag(
            "setting-value-翻页方式",
            useUnmergedTree = true,
        ).fetchSemanticsNode().boundsInRoot
        val chevron = compose.onNodeWithTag(
            "setting-chevron-翻页方式",
            useUnmergedTree = true,
        ).fetchSemanticsNode().boundsInRoot
        val gap = with(compose.density) { 4.dp.toPx() }
        assertEquals(gap, chevron.left - value.right, 1f)
        assertTrue(abs(value.center.y - chevron.center.y) <= 1f)
    }

    @Test fun screenTimeAndRotationAreMoreActionsAndDoNotDismissTheToolbar() {
        val chrome = ReaderChromeState().apply { visible = true }
        var opened = false
        var landscape by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(320.dp).fillMaxHeight()) {
                    CompositionLocalProvider(
                        LocalReaderChrome provides chrome,
                        LocalReaderScreenTimeAction provides { opened = true },
                        LocalReaderOrientation provides ReaderOrientation(landscape) { landscape = !landscape },
                    ) {
                        ReaderMoreContent { ReaderBookMenu(null, { chrome.visible = false }, {}, {}, {}) }
                        ReaderChrome("验收书", "32%", {}, {}, {}, {}, {}, {}, onToggleDayNight = {})
                    }
                }
            }
        }
        compose.onNodeWithTag("reader-orientation").assertDoesNotExist()
        compose.onNodeWithTag("reader-screen-timeout-open").assertDoesNotExist()
        compose.onNodeWithText("更多").performClick()
        compose.onNodeWithTag("reader-screen-timeout-open").performClick()
        compose.runOnIdle {
            assertTrue(opened)
            assertTrue(chrome.visible)
        }
        compose.onNodeWithTag("reader-orientation").performClick()
        compose.onNodeWithText("竖屏").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(landscape)
            assertTrue(chrome.visible)
        }
    }

    @Test fun oneDepartingReaderCannotReleaseTheOtherReadersScreenLease() {
        compose.runOnIdle {
            val window = compose.activity.window
            val original = window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val a = Any()
            val b = Any()
            try {
                ReaderWindowAwakeOwners.add(window, a)
                ReaderWindowAwakeOwners.update(window, a, true)
                ReaderWindowAwakeOwners.add(window, b)
                ReaderWindowAwakeOwners.update(window, b, true)
                ReaderWindowAwakeOwners.remove(window, a)
                assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
                ReaderWindowAwakeOwners.update(window, b, false)
                assertEquals(0, window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } finally {
                ReaderWindowAwakeOwners.remove(window, a)
                ReaderWindowAwakeOwners.remove(window, b)
                if (original) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    @Test fun batterySnapshotHandlesScaleChargingAndMissingValues() {
        val battery = Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, 49)
            .putExtra(
                BatteryManager.EXTRA_SCALE,
                50,
            ).putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_CHARGING)
        val status = readerDeviceStatus(compose.activity, battery)
        assertEquals(98, status.battery)
        assertTrue(status.charging)
        assertTrue(status.time.isNotBlank())
        assertEquals(status.battery, readerDeviceStatus(compose.activity, null, status).battery)
        assertNull(readerDeviceStatus(compose.activity, Intent()).battery)
    }
}
