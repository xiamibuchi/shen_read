package io.shenread.feature.reader

import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.feature.reader.page.PaginatedTextView
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SelectionMenuReleaseTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun heldLongPressKeepsToolbarHiddenAndReleaseDrawsItWithoutAnotherWindow() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var selected by mutableStateOf<IntRange?>(null)
        lateinit var reader: PaginatedTextView
        var selectedLatch = CountDownLatch(1)
        var drawnLatch = CountDownLatch(1)
        var releasedAt = 0L
        var drawnAt = 0L
        compose.setContent {
            ShenReadTheme {
                Box(
                    Modifier.fillMaxSize().drawWithContent {
                        drawContent()
                        if (selected != null && drawnAt == 0L) {
                            drawnAt = SystemClock.uptimeMillis()
                            drawnLatch.countDown()
                        }
                    },
                ) {
                    AndroidView(
                        factory = { context ->
                            PaginatedTextView(context).also {
                                reader = it
                                it.text = "长按选择正文，松开手指才显示工具栏。".repeat(100)
                                it.onSelectionChanged = { range -> if (range != null) selectedLatch.countDown() }
                                it.onSelectionConfirmed = { range -> selected = range }
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (selected != null) {
                        ReaderSelectionMenu(reader.selectionBoundsInWindow(), {}, {}, {}, {}, {}, {}, {})
                    }
                }
            }
        }
        compose.waitUntil(10_000) { !reader.isPaginating && reader.width > 0 }
        val times = mutableListOf<Long>()
        repeat(3) {
            compose.runOnIdle {
                selected = null
                reader.clearSelection()
                selectedLatch = CountDownLatch(1)
                drawnLatch = CountDownLatch(1)
                drawnAt = 0L
            }
            val down = SystemClock.uptimeMillis()
            instrumentation.runOnMainSync { touch(reader, down, MotionEvent.ACTION_DOWN) }
            assertTrue("Long press did not select text", selectedLatch.await(2, TimeUnit.SECONDS))
            compose.onNodeWithTag("reader-selection-menu").assertDoesNotExist()
            assertTrue(SystemClock.uptimeMillis() - down >= ViewConfiguration.getLongPressTimeout())
            instrumentation.runOnMainSync {
                releasedAt = SystemClock.uptimeMillis()
                touch(reader, down, MotionEvent.ACTION_UP)
            }
            compose.waitForIdle()
            assertTrue("Toolbar was not drawn after release", drawnLatch.await(2, TimeUnit.SECONDS))
            compose.onNodeWithTag("reader-selection-menu").assertIsDisplayed()
            times += drawnAt - releasedAt
        }
        Log.i("SelectionReleaseLatency", "release-to-draw-ms=$times")
    }

    private fun touch(reader: PaginatedTextView, down: Long, action: Int) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 160f, 160f, 0)
        reader.dispatchTouchEvent(event)
        event.recycle()
    }
}
