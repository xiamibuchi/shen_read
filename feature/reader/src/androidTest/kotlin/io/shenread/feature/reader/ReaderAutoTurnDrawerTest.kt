package io.shenread.feature.reader

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.shenread.core.model.book.PlaybackKind
import io.shenread.core.model.book.PlaybackSession
import io.shenread.core.model.settings.ReaderSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ReaderAutoTurnDrawerTest {
    @get:Rule val compose = createComposeRule()

    @Test fun floatingPanelControlsPauseIntervalTimerAndStop() {
        val controls = ReaderPageTurnControls()
        var settings by mutableStateOf(ReaderSettings())
        compose.setContent {
            MaterialTheme {
                val reader = LocalLifecycleOwner.current
                Box {
                    PlaybackControlsOverlay(reader, PlaybackSession()) {
                        CompositionLocalProvider(LocalReaderPageTurn provides controls) {
                            ReaderProgressLabel("1/2", Color.Black, Modifier.fillMaxWidth())
                            ReaderAutoTurnLayer(
                                controls,
                                settings,
                                paused = true,
                                onIntervalChange = { settings = settings.copy(autoTurnIntervalSeconds = it) },
                                notify = {},
                            )
                        }
                    }
                }
            }
        }
        val battery = compose.onNodeWithTag("reader-time-battery")
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val footerNode = compose.onNodeWithTag("reader-page-footer")
        val footer = footerNode.fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { controls.startAutoTurn() }
        compose.onNodeWithTag("reader-time-battery").assertIsDisplayed()
        compose.onNodeWithTag("reader-reading-progress").assertIsDisplayed()
        assertEquals(footer, footerNode.fetchSemanticsNode().boundsInRoot)
        assertEquals(battery, compose.onNodeWithTag("reader-time-battery").fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithTag("playback-bubble").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("暂停自动翻页").performClick()
        compose.onNodeWithText("自动翻页").assertIsDisplayed()
        compose.onNodeWithContentDescription("继续自动翻页").performClick()
        compose.onNodeWithText("30 秒").assertIsDisplayed()
        compose.onNodeWithText("慢").assertIsDisplayed()
        compose.onNodeWithText("快").assertIsDisplayed()
        compose.onNodeWithText("15 分钟").assertDoesNotExist()
        val selectTimer = compose.onNodeWithTag("auto-turn-timer-select")
        val timerOptions = hasAnyAncestor(hasTestTag("auto-turn-timer-menu")) and hasClickAction()
        selectTimer.performClick()
        compose.onAllNodes(timerOptions).assertCountEquals(5)
        listOf("不定时", "15 分钟", "30 分钟", "1 小时", "2 小时").forEach { label ->
            compose.onNode(timerOptions and hasText(label)).assertIsDisplayed()
        }
        compose.onNodeWithText("5 小时").assertDoesNotExist()
        compose.onNode(timerOptions and hasText("30 分钟")).performClick()
        compose.onNodeWithTag("auto-turn-timer-menu").assertDoesNotExist()
        compose.onNodeWithText("剩余 30 分钟").assertIsDisplayed()
        selectTimer.performClick()
        compose.onNode(timerOptions and hasText("不定时")).performClick()
        compose.onNodeWithText("剩余 30 分钟").assertDoesNotExist()
        compose.onNodeWithText("慢").performClick()
        compose.onNodeWithText("40 秒").assertIsDisplayed()
        compose.onNodeWithText("快").performClick()
        compose.onNodeWithText("30 秒").assertIsDisplayed()
        compose.onNodeWithText("关闭").performClick()
        compose.onNodeWithTag("playback-mini").assertDoesNotExist()
        compose.onNodeWithTag("reader-time-battery").assertIsDisplayed()
    }

    @Test fun onlyCollapsedBubbleCanMoveThePanelAnchor() {
        val controls = ReaderPageTurnControls()
        compose.setContent {
            MaterialTheme {
                val position = remember { PlaybackBubblePosition() }
                val interval = rememberUpdatedState(30)
                val update = rememberUpdatedState<(Int) -> Unit>({})
                PlaybackBubble(BubbleMode.AUTO_TURN, position, PaddingValues()) { collapse ->
                    AutoTurnBubblePanel(AutoTurnBubbleControls(controls, interval, update), collapse)
                }
            }
        }
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val bubble = compose.onNodeWithTag("playback-bubble")
        val firstBubble = bubble.fetchSemanticsNode().boundsInRoot
        bubble.performClick()
        val panel = compose.onNodeWithTag("playback-mini")
        val firstPanel = panel.fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("playback-panel-header").performTouchInput {
            down(center)
            moveBy(Offset(-root.width * .55f, -root.height * .24f), delayMillis = 300)
            up()
        }
        assertEquals(firstPanel, panel.fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithContentDescription("收起控件").performClick()
        assertEquals(firstBubble, bubble.fetchSemanticsNode().boundsInRoot)
        bubble.performTouchInput {
            down(center)
            moveBy(Offset(-root.width * .7f, -root.height * .35f), delayMillis = 300)
            up()
        }
        val movedBubble = bubble.fetchSemanticsNode().boundsInRoot
        assertTrue(movedBubble.center.x < root.center.x)
        assertTrue(movedBubble.top < firstBubble.top)
        bubble.performClick()
        val reopened = panel.fetchSemanticsNode().boundsInRoot
        assertTrue(reopened.left < firstPanel.left)
        assertTrue(reopened.top < firstPanel.top)
    }

    @Test fun oneFloatingControlFollowsActiveModeAndReader() {
        val controls = ReaderPageTurnControls()
        var inReader by mutableStateOf(true)
        var playback by mutableStateOf(PlaybackSession(kind = PlaybackKind.SPEECH, contentId = "book"))
        compose.setContent {
            MaterialTheme {
                Box {
                    PlaybackControlsOverlay(LocalLifecycleOwner.current.takeIf { inReader }, playback) {
                        RegisterAutoTurnControls(controls, ReaderSettings().autoTurnIntervalSeconds) {}
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("朗读").assertIsDisplayed()
        compose.runOnIdle {
            playback = PlaybackSession(kind = PlaybackKind.MEDIA, contentId = "audio", backgroundPlayback = true)
            controls.startAutoTurn()
        }
        compose.onNodeWithContentDescription("自动翻页").assertIsDisplayed()
        compose.onNodeWithContentDescription("后台播放").assertDoesNotExist()
        compose.runOnIdle { inReader = false }
        compose.onNodeWithContentDescription("后台播放").assertIsDisplayed()
        compose.runOnIdle { check(!controls.autoTurn) }
    }
}
