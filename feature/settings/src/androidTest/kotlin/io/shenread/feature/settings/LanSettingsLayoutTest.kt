package io.shenread.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.shenread.core.contracts.repository.LanTransferKind
import io.shenread.core.lan.LanLocalTransfer
import io.shenread.core.lan.LanPeer
import io.shenread.core.lan.LanTransferDirection
import io.shenread.core.lan.LanTransferState
import io.shenread.core.lan.LanTransferTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LanSettingsLayoutTest {
    @get:Rule val compose = createComposeRule()
    private val peers = listOf("手机", "平板", "浏览器").mapIndexed { index, name ->
        LanPeer("peer-$index", name, "unused", 0)
    }

    @Test fun addressButtonsKeepAGapWithLargeTextOnANarrowScreen() {
        compose.setContent {
            MaterialTheme {
                val density = LocalDensity.current.density
                CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 1.6f)) {
                    Box(Modifier.width(280.dp)) { LanAddressActions("http://shenread.local", "http://192.168.1.2") }
                }
            }
        }
        val copy = compose.onNodeWithText("复制地址").fetchSemanticsNode().boundsInRoot
        val qr = compose.onNodeWithText("地址二维码").fetchSemanticsNode().boundsInRoot
        assertTrue("按钮应分开排列或换行", qr.left > copy.right || qr.top > copy.bottom)
    }

    @Test fun draggingFollowsTheFingerThenCommitsTheNewOrder() {
        var result = emptyList<String>()
        compose.setContent {
            MaterialTheme { LanPeerList(peers, { result = it }, {}, {}, {}) }
        }
        val first = compose.onNodeWithContentDescription("长按拖动排序 手机")
        val start = first.fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithContentDescription("长按拖动排序 平板").fetchSemanticsNode().boundsInRoot.center
        val root = compose.onNodeWithTag("lan-paired-devices").fetchSemanticsNode().boundsInRoot.topLeft
        compose.onNodeWithTag("lan-paired-devices").performTouchInput {
            down(start.center - root)
            advanceEventTime(800)
            moveBy(Offset(0f, 20f))
        }
        assertTrue("拖动项应随手指移动", first.fetchSemanticsNode().boundsInRoot.top > start.top)
        compose.onNodeWithTag("lan-paired-devices").performTouchInput {
            moveTo(second - root)
            advanceEventTime(100)
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf("peer-1", "peer-0", "peer-2"), result)
        compose.onAllNodes(isToggleable()).assertCountEquals(0)
    }

    @Test fun cancelledDragRestoresTheOrderWithoutSaving() {
        var saves = 0
        compose.setContent { MaterialTheme { LanPeerList(peers, { saves++ }, {}, {}, {}) } }
        val first = compose.onNodeWithContentDescription("长按拖动排序 手机").fetchSemanticsNode().boundsInRoot.center
        val second = compose.onNodeWithContentDescription("长按拖动排序 平板").fetchSemanticsNode().boundsInRoot.center
        val root = compose.onNodeWithTag("lan-paired-devices").fetchSemanticsNode().boundsInRoot.topLeft
        compose.onNodeWithTag("lan-paired-devices").performTouchInput {
            down(first - root)
            advanceEventTime(800)
            moveTo(second - root)
            cancel()
        }
        compose.waitForIdle()
        assertEquals(0, saves)
        val restoredFirst = compose.onNodeWithText("手机").fetchSemanticsNode().boundsInRoot
        val restoredSecond = compose.onNodeWithText("平板").fetchSemanticsNode().boundsInRoot
        assertTrue(restoredFirst.top < restoredSecond.top)
    }

    @Test fun moreMenuCanStillMoveADeviceWithoutDragging() {
        var result = emptyList<String>()
        compose.setContent { MaterialTheme { LanPeerList(peers, { result = it }, {}, {}, {}) } }
        compose.onNodeWithContentDescription("平板更多操作").performClick()
        compose.onNodeWithText("上移").performClick()
        assertEquals(listOf("peer-1", "peer-0", "peer-2"), result)
    }

    @Test fun boundedDeviceListCanScrollToTheLastPairedDevice() {
        val many = (1..20).map { LanPeer("peer-$it", "设备 $it", "unused", 0) }
        compose.setContent { MaterialTheme { LanPeerList(many, {}, {}, {}, {}) } }
        compose.onNodeWithTag("lan-paired-devices").performScrollToIndex(19)
        compose.onNodeWithText("设备 20").assertIsDisplayed()
    }

    @Test fun transferActionsAlignRightAndLongTitlesStaySeparateOnPhones() {
        val row = LanLocalTransfer(
            "peer",
            "我的阅读平板",
            LanTransferTask(
                "task", LanTransferDirection.IMPORT, LanTransferState.VERIFIED, LanTransferKind.BOOK,
                "这是一本名称较长的图书备份，用来确认窄屏下信息和操作仍然清晰", "book.lgrb",
                1024, 1024, emptyList(), 1, 1, null, null, null, null,
            ),
        )
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(280.dp)) {
                    LanTransferLayout(row) {
                        OutlinedButton(onClick = {}) { Text("导入图书") }
                        OutlinedButton(onClick = {}) { Text("取消任务") }
                    }
                }
            }
        }
        val title = compose.onNodeWithText(row.task.title).fetchSemanticsNode().boundsInRoot
        val action = compose.onNodeWithText("取消任务").fetchSemanticsNode().boundsInRoot
        assertTrue(action.top > title.bottom)
        assertEquals(title.right, action.right, 1f)
        compose.onNodeWithText("接收自 我的阅读平板").assertIsDisplayed()
    }
}
