package io.shenread.feature.reader

import android.graphics.Rect
import android.view.Choreographer
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.data.dictionary.DictionaryEntry
import io.shenread.core.designsystem.theme.ShenReadTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Samples panel geometry on every display frame; the reader must not create any extra Android windows. */
class SelectionPopupTransitionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var composeRoot: ViewRootForTest

    @Test fun lightAndDarkTransitionsHaveOnlyOneResizeAndNoMissingFrames() {
        var dark by mutableStateOf(false)
        var lookup by mutableStateOf(false)
        var phase by mutableIntStateOf(0)
        var anchor by mutableStateOf(Rect(100, 200, 240, 250))
        var height = 0
        val entry = DictionaryEntry("汉汉", "阅读", listOf("yuè dú"), List(40) { "释义 $it：阅读让人看见更广阔的世界。" })
        compose.setContent {
            height = LocalView.current.rootView.height
            composeRoot = LocalView.current as ViewRootForTest
            ShenReadTheme(darkTheme = dark) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    Text(
                        "山间来信\n\n清晨，阳光落在书页上。阅读让人看见更广阔的世界。\n\n".repeat(12),
                        modifier = Modifier.padding(20.dp),
                        color = MaterialTheme.colorScheme.onBackground,
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    ReaderSelectionMenu(
                        anchor, {}, {}, {}, {}, { lookup = !lookup }, {}, {},
                        nativeSelection = true,
                        closeLookup = { lookup = false },
                        lookupContent = if (lookup) {
                            { host ->
                                host {
                                    DictionaryPopoverContent(
                                        "阅读",
                                        when (phase) {
                                            0 -> null
                                            1 -> emptyList()
                                            else -> listOf(entry)
                                        },
                                        phase == 3,
                                        DictionaryPanelHeight,
                                        {},
                                        {},
                                        {},
                                    )
                                }
                            }
                        } else {
                            null
                        },
                    )
                }
            }
        }
        for (isDark in listOf(false, true)) {
            for (y in listOf(200, 1000, height / 2, height - 250)) {
                compose.runOnIdle {
                    dark = isDark
                    anchor = Rect(100, y, 240, y + 50)
                    phase = 0
                }
                val toolbar = compose.onNodeWithTag("reader-selection-menu").fetchSemanticsNode().positionOnScreen
                val closed = frames().last()
                val opening = frames { lookup = true }
                val open = opening.last()
                assertSingleResize("$isDark/$y/open", opening, closed, open)
                val toolbarNode = compose.onNodeWithTag("reader-selection-menu").fetchSemanticsNode()
                if (y == 1000) {
                    assertEquals(
                        "Enough room below the toolbar: its position must not move",
                        toolbar,
                        toolbarNode.positionOnScreen,
                    )
                }
                val dictionaryNode = compose.onNodeWithTag("dictionary-popover").fetchSemanticsNode()
                assertTrue(
                    dictionaryNode.positionOnScreen.y >= toolbarNode.positionOnScreen.y + toolbarNode.size.height,
                )
                for (result in 0..3) {
                    val resultFrames = frames { phase = result }
                    assertTrue("Result changed window geometry: $resultFrames", resultFrames.all { it == open })
                    compose.onNodeWithText("文内搜索").assertIsDisplayed()
                }
                compose.runOnIdle { phase = 2 }
                if (y == height / 2) screenshot(if (isDark) "dark-dictionary" else "light-dictionary")
                val closing = frames { lookup = false }
                assertSingleResize("$isDark/$y/close", closing, open, closed)
                assertEquals(
                    toolbar,
                    compose.onNodeWithTag("reader-selection-menu").fetchSemanticsNode().positionOnScreen,
                )
                val openingMore = tapFrames(compose.onNodeWithTag("reader-selection-more"))
                val more = openingMore.last()
                assertSingleResize("$isDark/$y/more", openingMore, closed, more)
                compose.onNodeWithText("分享").assertIsDisplayed()
                if (y == height / 2) screenshot(if (isDark) "dark-more" else "light-more")
                val fromMore = tapFrames(compose.onNodeWithText("查词"))
                assertSingleResize("$isDark/$y/more-to-lookup", fromMore, more, open)
                compose.onNodeWithTag("reader-selection-more-panel").assertDoesNotExist()
                val toMore = tapFrames(compose.onNodeWithTag("reader-selection-more"))
                assertSingleResize("$isDark/$y/lookup-to-more", toMore, open, more)
                val closingMore = tapFrames(compose.onNodeWithTag("reader-selection-more"))
                assertSingleResize("$isDark/$y/close-more", closingMore, more, closed)
            }
        }
    }

    private fun assertSingleResize(label: String, frames: List<WindowFrame>, before: WindowFrame, after: WindowFrame) {
        assertTrue("$label missing popup: $frames", frames.all { it.visible })
        assertTrue("$label intermediate geometry: $frames", frames.all { it == before || it == after })
        val changes = frames.zipWithNext().count { (a, b) -> a != b }
        assertTrue("$label resized $changes times: $frames", changes <= 1)
    }

    private fun frames(action: () -> Unit = {}): List<WindowFrame> {
        val samples = mutableListOf<WindowFrame>()
        val done = CountDownLatch(1)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val choreographer = Choreographer.getInstance()
            val callback = object : Choreographer.FrameCallback {
                override fun doFrame(frameTimeNanos: Long) {
                    val panel = findPanel(composeRoot.semanticsOwner.rootSemanticsNode)
                    val rect = panel?.boundsInWindow
                    samples += WindowFrame(
                        if (rect == null) {
                            emptyList()
                        } else {
                            listOf(
                                WindowBounds(
                                    rect.left.toInt(),
                                    rect.top.toInt(),
                                    rect.width.toInt(),
                                    rect.height.toInt(),
                                ),
                            )
                        },
                        panel != null && composeRoot.view.isShown && composeRoot.view.alpha == 1f,
                    )
                    check(WindowInspector.getGlobalWindowViews().none { it.javaClass.simpleName == "PopupLayout" })
                    if (samples.size < 16) choreographer.postFrameCallback(this) else done.countDown()
                }
            }
            choreographer.postFrameCallback(callback)
            action()
        }
        compose.waitForIdle()
        assertTrue("Frame sampling timed out", done.await(5, TimeUnit.SECONDS))
        compose.waitForIdle()
        return samples
    }

    private fun tapFrames(node: SemanticsNodeInteraction): List<WindowFrame> {
        val target = node.fetchSemanticsNode()
        val center = target.positionOnScreen + androidx.compose.ui.geometry.Offset(
            target.size.width / 2f,
            target.size.height / 2f,
        )
        return frames {
            val popup = composeRoot.view
            val location = IntArray(2).also(popup::getLocationOnScreen)
            val time = android.os.SystemClock.uptimeMillis()
            for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                val event = android.view.MotionEvent.obtain(
                    time,
                    time,
                    action,
                    center.x - location[0],
                    center.y - location[1],
                    0,
                )
                popup.dispatchTouchEvent(event)
                event.recycle()
            }
        }
    }

    private fun findPanel(node: SemanticsNode): SemanticsNode? {
        if (node.config.contains(SemanticsProperties.TestTag) &&
            node.config[SemanticsProperties.TestTag] == "reader-selection-panel"
        ) {
            return node
        }
        return node.children.firstNotNullOfOrNull { findPanel(it) }
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val descriptor = instrumentation.uiAutomation.executeShellCommand(
            "screencap -p /sdcard/Download/selection-$name.png",
        )
        android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
    }

    private data class WindowBounds(val x: Int, val y: Int, val width: Int, val height: Int)

    private data class WindowFrame(val windows: List<WindowBounds>, val visible: Boolean)
}
