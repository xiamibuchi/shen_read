package io.shenread.feature.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ChapterContent
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ContinuousPageTurnTest {
    @get:Rule val compose = createComposeRule()

    @Test fun autoTurnScrollsTheContinuousListAndReportsTheAcceptedTurn() {
        lateinit var controls: ReaderPageTurnControls
        var listState: LazyListState? = null
        compose.setContent {
            controls = remember { ReaderPageTurnControls() }
            CompositionLocalProvider(LocalReaderPageTurn provides controls) {
                val state = rememberLazyListState()
                listState = state
                val project = rememberCoroutineScope()
                val document = remember {
                    val text = "连续阅读的一行文字。\n\n".repeat(80)
                    ChapterContent(
                        BookChapter(BookId("continuous-test"), 0, "第一章"),
                        text,
                        revision = "r1",
                        isLocal = true,
                        chapterLength = text.length.toLong(),
                    )
                }
                val window = remember {
                    ContinuousTextWindow(document, 1, project) { _, _ -> error("不需要加载相邻窗口") }
                }
                Column {
                    LazyColumn(state = state, modifier = Modifier.height(300.dp)) {
                        items(80) { Text("第 $it 行") }
                    }
                }
                ContinuousPageTurns(
                    list = state,
                    window = window,
                    selecting = false,
                    restoring = false,
                    viewportHeight = 0,
                    intervalSeconds = 30,
                    scope = project,
                )
            }
        }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(controls.turn(true)) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        val state = requireNotNull(listState)
        compose.runOnIdle {
            assertTrue(state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 0)
        }
    }

    @Test fun smoothAutoTurnMovesByFramesWithoutWaitingForAWholeInterval() {
        lateinit var controls: ReaderPageTurnControls
        var listState: LazyListState? = null
        compose.setContent {
            controls = remember { ReaderPageTurnControls() }
            CompositionLocalProvider(LocalReaderPageTurn provides controls) {
                val state = rememberLazyListState()
                listState = state
                val project = rememberCoroutineScope()
                val document = remember {
                    val text = "连续阅读的一行文字。\n\n".repeat(80)
                    ChapterContent(
                        BookChapter(BookId("continuous-test"), 0, "第一章"),
                        text,
                        revision = "r1",
                        isLocal = true,
                        chapterLength = text.length.toLong(),
                    )
                }
                val window = remember {
                    ContinuousTextWindow(document, 1, project) { _, _ -> error("不需要加载相邻窗口") }
                }
                Column {
                    LazyColumn(state = state, modifier = Modifier.height(300.dp)) {
                        items(80) { Text("第 $it 行") }
                    }
                }
                ContinuousPageTurns(
                    list = state,
                    window = window,
                    selecting = false,
                    restoring = false,
                    viewportHeight = 0,
                    intervalSeconds = 2,
                    scope = project,
                )
            }
        }
        compose.waitForIdle()
        val state = requireNotNull(listState)
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { controls.startAutoTurn() }
        repeat(30) { compose.mainClock.advanceTimeByFrame() }
        compose.runOnIdle {
            assertTrue(state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 0)
        }
    }
}
