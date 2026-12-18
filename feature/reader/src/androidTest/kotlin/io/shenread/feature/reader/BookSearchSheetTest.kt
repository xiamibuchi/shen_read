package io.shenread.feature.reader

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import io.shenread.core.model.book.BookSearchHit
import io.shenread.core.model.book.BookSearchQuery
import io.shenread.core.model.book.BookSearchResult
import io.shenread.core.model.book.ReadingLocator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BookSearchSheetTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var state by mutableStateOf(BookSearchUiState())
    private var selected: BookSearchHit? = null
    private var cancelled = 0
    private var dismissed = 0
    private var downloads = 0
    private var stoppedDownloads = 0
    private var nextPages = 0
    private var downloadState by mutableStateOf<BookSearchDownloadState?>(null)
    private val excerpt = "前文 <3 目标 & 后文"
    private val hit = BookSearchHit(
        "hit-one",
        "第三章",
        excerpt,
        excerpt.indexOf("目标"),
        excerpt.indexOf("目标") + 2,
        ReadingLocator("r1", 10, 2),
    )

    private fun show(
        initial: BookSearchUiState = BookSearchUiState(),
        currentIndex: Int? = 2,
        isLocal: Boolean = true,
        enableDownloads: Boolean = false,
    ) {
        state = initial
        compose.setContent {
            MaterialTheme {
                BookSearchSheet(
                    state, currentIndex, isLocal,
                    onQueryChange = { state = BookSearchUiState(query = it) },
                    onHit = { selected = it },
                    onCancel = {
                        cancelled++
                        state = state.copy(searching = false, cancelled = true)
                    },
                    onDismiss = { dismissed++ },
                    downloadState = downloadState,
                    onDownload = if (enableDownloads) ({ downloads++ }) else null,
                    onCancelDownload = if (enableDownloads) ({ stoppedDownloads++ }) else null,
                    onNextPage = { nextPages++ },
                )
            }
        }
    }

    @Test fun searchOccupiesTheWholeWindowAndKeepsResultsAboveTheKeyboard() {
        show()
        val bounds = compose.onNodeWithTag("book-search-screen").fetchSemanticsNode().boundsInRoot
        assertEquals(0f, bounds.left, 1f)
        assertEquals(0f, bounds.top, 1f)
        assertEquals(compose.activity.window.decorView.width.toFloat(), bounds.width, 1f)
        assertEquals(compose.activity.window.decorView.height.toFloat(), bounds.height, 1f)
        compose.onNodeWithTag("book-search-query").assertIsFocused()
        compose.onNodeWithText("书内搜索").assertDoesNotExist()
        compose.onNodeWithText("0 / 128").assertDoesNotExist()
        compose.onNodeWithTag("book-search-clear").assertDoesNotExist()
        compose.onNodeWithTag("book-search-query").performTextInput("目标")
        compose.onNodeWithTag("book-search-results").assertIsDisplayed()
        compose.onNodeWithTag("book-search-clear").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals("", state.query.text) }
        compose.onNodeWithTag("book-search-clear").assertDoesNotExist()
        compose.onNodeWithTag("book-search-query").assertIsFocused().performTextInput("继续输入")
        compose.onNodeWithTag("book-search-clear").assertIsDisplayed()
        compose.onNodeWithText("关闭").performClick()
        compose.runOnIdle { assertEquals(1, dismissed) }
    }

    @Test fun keywordLimitScopeAndCaseAreActualQueryChanges() {
        show()
        compose.onNodeWithTag("book-search-query").performTextInput("a".repeat(BookSearchQuery.MAX_LENGTH + 10))
        compose.runOnIdle { assertEquals(BookSearchQuery.MAX_LENGTH, state.query.text.length) }
        compose.onNodeWithText("当前章").performClick()
        compose.runOnIdle { assertEquals(2, state.query.chapterIndex) }
        compose.onNodeWithText("区分大小写").performClick()
        compose.runOnIdle { assertTrue(state.query.matchCase) }
        compose.onNodeWithText("全书").performClick()
        compose.runOnIdle { assertEquals(null, state.query.chapterIndex) }
        compose.onNodeWithTag(
            "book-search-query",
        ).performTextReplacement("a".repeat(BookSearchQuery.MAX_LENGTH - 1) + "😀")
        compose.runOnIdle { assertFalse(state.query.text.last().isHighSurrogate()) }
    }

    @Test fun snippetKeepsLiteralTextAndOnlyTheMatchHasHighlightAndSelectionCallback() {
        show(
            BookSearchUiState(
                query = BookSearchQuery("目标"),
                result = BookSearchResult(listOf(hit), 1, 1, 1, finished = true),
            ),
        )
        val snippet = compose.onNodeWithText(excerpt, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsProperties.Text].single { it.text == excerpt }
        assertEquals(excerpt, snippet.text)
        assertEquals(1, snippet.spanStyles.size)
        assertEquals(hit.matchStart, snippet.spanStyles.single().start)
        assertEquals(hit.matchEnd, snippet.spanStyles.single().end)
        compose.onNodeWithTag("book-search-hit:${hit.id}").performClick()
        compose.runOnIdle { assertEquals(hit, selected) }
    }

    @Test fun streamingCoverageAndStopKeepAlreadyFoundResultsWithoutNetworkActions() {
        show(
            BookSearchUiState(
                query = BookSearchQuery("目标"),
                result = BookSearchResult(
                    listOf(hit),
                    scannedChapters = 2,
                    totalChapters = 5,
                    cachedChapters = 3,
                    skippedChapters = 2,
                ),
                searching = true,
            ),
            isLocal = false,
        )
        compose.onNodeWithText("已搜索 2 / 5 章", substring = true).assertIsDisplayed()
        compose.onNodeWithText("跳过 2 章", substring = true).assertIsDisplayed()
        compose.onNodeWithText("停止搜索").performClick()
        compose.onNodeWithText("已停止，找到 1 处", substring = true).assertIsDisplayed()
        compose.onNodeWithText("停止搜索").assertDoesNotExist()
        compose.onNodeWithTag("book-search-hit:${hit.id}").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, cancelled) }
    }

    @Test fun finishedEmptyFailureAndLimitAreDifferentVisibleStates() {
        show(
            BookSearchUiState(
                query = BookSearchQuery("找不到"),
                result = BookSearchResult(scannedChapters = 1, totalChapters = 1, finished = true),
            ),
        )
        compose.onNodeWithText("未找到匹配内容", substring = true).assertIsDisplayed()
        compose.runOnIdle {
            state = state.copy(
                result = state.result.copy(
                    hits = listOf(hit),
                    error = "章节读取失败",
                    limited = true,
                ),
            )
        }
        compose.onNodeWithText("搜索未完成：章节读取失败").assertIsDisplayed()
        compose.onNodeWithText("后面还有匹配内容", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("book-search-hit:${hit.id}").assertIsDisplayed()
    }

    @Test fun missingCurrentChapterDisablesScopeAndCloseInvokesDismiss() {
        show(currentIndex = null)
        compose.onNodeWithText("当前章").assertIsNotEnabled()
        compose.onNodeWithText("输入关键词搜索正文").assertIsDisplayed()
        compose.onNodeWithText("关闭").performClick()
        compose.runOnIdle { assertEquals(1, dismissed) }
    }

    @Test fun onlineDownloadRequiresAKeywordAndExplicitClickAndCanBeStoppedAndRetried() {
        show(isLocal = false, enableDownloads = true)
        compose.onNodeWithTag("book-search-download").assertDoesNotExist()
        compose.onNodeWithTag("book-search-query").performTextInput("目标")
        compose.onNodeWithTag("book-search-query").performImeAction()
        compose.onNodeWithText("下载未缓存章节后搜索", substring = true).assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, downloads) }
        compose.onNodeWithTag("book-search-download").performClick()
        compose.runOnIdle {
            assertEquals(1, downloads)
            downloadState = BookSearchDownloadState(running = true, completed = 2, total = 5, message = "正在下载缺章")
        }
        compose.onNodeWithText("已下载 2 / 5 章，失败 0 章").assertIsDisplayed()
        compose.onNodeWithTag("book-search-download").assertDoesNotExist()
        compose.onNodeWithTag("book-search-stop-download").performClick()
        compose.runOnIdle {
            assertEquals(1, stoppedDownloads)
            downloadState = BookSearchDownloadState(completed = 3, total = 5, failed = 2, message = "部分章节下载失败")
        }
        compose.onNodeWithText("部分章节下载失败").assertIsDisplayed()
        compose.onNodeWithText("重试联网搜索").performClick()
        compose.runOnIdle { assertEquals(2, downloads) }
    }

    @Test fun scrollingToTheEndLoadsOnceAndStopsOnCancellationFailureOrTheLastBatch() {
        val query = BookSearchQuery("目标")
        val hits = (0..99).map { hit.copy(id = "hit-$it") }
        val cursor = query.cursor("r1", 2, 500)
        show(
            BookSearchUiState(
                query = query,
                result = BookSearchResult(hits = hits, finished = true, nextCursor = cursor),
            ),
        )
        compose.onNodeWithTag("book-search-hit:hit-99").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, nextPages) }
        compose.onNodeWithTag("book-search-results").performScrollToNode(hasTestTag("book-search-footer"))
        compose.waitUntil { nextPages == 1 }
        compose.runOnIdle { state = state.copy(searching = true) }
        compose.runOnIdle { state = state.copy(searching = false) }
        compose.runOnIdle { assertEquals(1, nextPages) }
        compose.runOnIdle {
            state = state.copy(cancelled = true, result = state.result.copy(nextCursor = query.cursor("r1", 3, 1000)))
        }
        compose.runOnIdle { assertEquals(1, nextPages) }
        compose.runOnIdle { state = state.copy(cancelled = false, result = state.result.copy(error = "失败")) }
        compose.runOnIdle { assertEquals(1, nextPages) }
        compose.runOnIdle { state = state.copy(result = state.result.copy(error = null, nextCursor = null)) }
        compose.runOnIdle { assertEquals(1, nextPages) }
        compose.onNodeWithText("上一批").assertDoesNotExist()
        compose.onNodeWithText("继续搜索").assertDoesNotExist()
    }

    @Test fun aNewQueryAndRetryCanLoadTheSameCursorAgain() {
        val query = BookSearchQuery("目标")
        val cursor = query.cursor("r1", 2, 500)
        show(BookSearchUiState(query = query, result = BookSearchResult(finished = true, nextCursor = cursor)))
        compose.waitUntil { nextPages == 1 }
        compose.runOnIdle { state = state.copy(query = BookSearchQuery("新词")) }
        compose.waitUntil { nextPages == 2 }
        compose.runOnIdle { state = state.copy(searchId = 1) }
        compose.waitUntil { nextPages == 3 }
    }

    @Test fun resultHasThreeLinesIncludingBlankLinesAndDoesNotShowAChapterTitle() {
        val text = "目标\n\n\n第四行"
        show(
            BookSearchUiState(
                query = BookSearchQuery("目标"),
                result = BookSearchResult(hits = listOf(hit.copy(excerpt = text, matchStart = 0, matchEnd = 2))),
            ),
        )
        compose.onNodeWithText("第三章").assertDoesNotExist()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(
            text,
            useUnmergedTree = true,
        ).performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(layouts)
        }
        assertEquals(3, layouts.single().lineCount)
        assertEquals("", text.substring(layouts.single().getLineStart(1), layouts.single().getLineEnd(1)).trimEnd('\n'))
    }

    @Test fun localBookNeverOffersNetworkDownloadEvenWhenCallbacksExist() {
        show(BookSearchUiState(query = BookSearchQuery("目标")), enableDownloads = true)
        compose.onNodeWithTag("book-search-download").assertDoesNotExist()
        compose.onNodeWithTag("book-search-stop-download").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, downloads) }
    }
}
