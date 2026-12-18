package io.shenread.feature.reader

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.book.BookSearchHit
import io.shenread.core.model.book.BookSearchQuery
import io.shenread.core.model.book.BookSearchResult
import io.shenread.core.model.book.ReadingLocator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class BookSearchControllerTest {
    private fun hit(offset: Long) = BookSearchHit(
        offset.toString(),
        "第一章",
        "目标",
        0,
        2,
        ReadingLocator("r", offset, 0),
    )

    @Test fun continuationAppendsResultsAndChangingKeywordsStartsOver() = runTest {
        val calls = mutableListOf<BookSearchQuery>()
        val controller = BookSearchController(backgroundScope) { query ->
            flow {
                calls += query
                val offset = query.continuation?.offset ?: 0
                emit(
                    BookSearchResult(
                        hits = listOf(hit(offset)),
                        finished = true,
                        nextCursor = query.cursor("snapshot", 0, offset + 500),
                        limited = true,
                    ),
                )
            }
        }
        controller.update(BookSearchQuery("目标"))
        advanceTimeBy(301)
        runCurrent()
        controller.nextPage()
        advanceTimeBy(301)
        runCurrent()
        assertThat(controller.state.value.result.hits.map { it.id }).containsExactly("0", "500").inOrder()
        controller.update(controller.state.value.query.copy(text = "新关键词"))
        advanceTimeBy(301)
        runCurrent()
        assertThat(calls.last().continuation).isNull()
        assertThat(controller.state.value.result.hits.map { it.id }).containsExactly("0")
    }

    @Test fun adjacentNavigationCrossesBatchesAndReturnsToThePreviousBatchLastHit() = runTest {
        val controller = BookSearchController(backgroundScope) { query ->
            flow {
                val offset = query.continuation?.offset ?: 0
                emit(
                    BookSearchResult(
                        hits = listOf(hit(offset), hit(offset + 1)),
                        finished = true,
                        nextCursor = query.cursor("snapshot", 0, offset + 500),
                        limited = true,
                    ),
                )
            }
        }
        val opened = mutableListOf<String>()
        val open: (BookSearchHit) -> Unit = { selected ->
            opened += selected.id
            controller.select(selected)
            controller.close()
        }
        controller.update(BookSearchQuery("目标"))
        advanceTimeBy(301)
        runCurrent()
        controller.select(hit(0))
        controller.step(true, open)
        controller.step(true, open)
        advanceTimeBy(301)
        runCurrent()
        assertThat(opened).containsExactly("1", "500").inOrder()
        controller.step(false, open)
        advanceTimeBy(301)
        runCurrent()
        assertThat(opened).containsExactly("1", "500", "1").inOrder()
        assertThat(controller.state.value.result.hits).hasSize(4)
    }

    @Test fun stoppedContinuationCannotAutoNavigateOrReplaceANewerQuery() = runTest {
        var navigated = false
        val controller = BookSearchController(backgroundScope) { query ->
            flow {
                if (query.continuation != null) kotlinx.coroutines.awaitCancellation()
                emit(
                    BookSearchResult(
                        hits = listOf(hit(0)),
                        finished = true,
                        nextCursor = query.cursor("snapshot", 0, 500),
                    ),
                )
            }
        }
        controller.update(BookSearchQuery("目标"))
        advanceTimeBy(301)
        runCurrent()
        controller.nextPage { navigated = true }
        advanceTimeBy(301)
        runCurrent()
        controller.cancel()
        controller.update(BookSearchQuery("新词"))
        advanceTimeBy(301)
        runCurrent()
        assertThat(navigated).isFalse()
        assertThat(controller.state.value.query.text).isEqualTo("新词")
    }

    @Test fun typingStartsOnlyTheLatestQueryAfterDebounce() = runTest {
        val calls = mutableListOf<String>()
        val controller = BookSearchController(backgroundScope) { query ->
            flow {
                calls += query.text
                emit(BookSearchResult(finished = true))
            }
        }
        controller.update(BookSearchQuery("旧词"))
        advanceTimeBy(150)
        controller.update(BookSearchQuery("新词"))
        advanceTimeBy(300)
        runCurrent()
        assertThat(calls).containsExactly("新词")
        assertThat(controller.state.value.searching).isFalse()
        controller.update(BookSearchQuery())
        advanceTimeBy(500)
        assertThat(calls).hasSize(1)
        assertThat(controller.state.value.result.hits).isEmpty()
    }

    @Test fun stoppingKeepsCoverageAndCancelsUpstreamEvenWhenCalledTwice() = runTest {
        var closed = false
        val controller = BookSearchController(backgroundScope) {
            flow {
                try {
                    emit(BookSearchResult(scannedChapters = 2, totalChapters = 10, cachedChapters = 5))
                    awaitCancellation()
                } finally {
                    closed = true
                }
            }
        }
        controller.update(BookSearchQuery("正文"))
        advanceTimeBy(300)
        runCurrent()
        controller.cancel()
        controller.cancel()
        runCurrent()
        assertThat(closed).isTrue()
        assertThat(controller.state.value.cancelled).isTrue()
        assertThat(controller.state.value.result.scannedChapters).isEqualTo(2)
        assertThat(controller.state.value.result.error).isNull()
    }

    @Test fun failuresRemainVisibleAndTheSameQueryCanBeRetried() = runTest {
        var fail = true
        val controller = BookSearchController(backgroundScope) {
            flow {
                if (fail) throw IOException("正文暂不可读")
                emit(BookSearchResult(finished = true, scannedChapters = 1, totalChapters = 1))
            }
        }
        val query = BookSearchQuery("正文")
        controller.update(query)
        advanceTimeBy(300)
        runCurrent()
        assertThat(controller.state.value.result.error).isEqualTo("正文暂不可读")
        assertThat(controller.state.value.searching).isFalse()
        fail = false
        controller.update(query)
        advanceTimeBy(300)
        runCurrent()
        assertThat(controller.state.value.result.error).isNull()
        assertThat(controller.state.value.result.scannedChapters).isEqualTo(1)
    }

    @Test fun contentInvalidationClosesResultsAndReopeningRunsAFreshSearch() = runTest {
        var calls = 0
        val controller = BookSearchController(backgroundScope) {
            flow {
                calls++
                emit(BookSearchResult(finished = true))
            }
        }
        controller.open()
        controller.update(BookSearchQuery("正文"))
        advanceTimeBy(300)
        runCurrent()
        controller.invalidate()
        assertThat(controller.visible.value).isFalse()
        assertThat(controller.state.value.result.error).contains("已变化")
        controller.open()
        advanceTimeBy(300)
        runCurrent()
        assertThat(calls).isEqualTo(2)
        assertThat(controller.state.value.result.error).isNull()
    }

    @Test fun repeatedBottomSignalsLoadEachCursorOnceAndStreamingResultsDoNotDuplicate() = runTest {
        val calls = mutableListOf<BookSearchQuery>()
        val controller = BookSearchController(backgroundScope) { query ->
            flow {
                calls += query
                if (query.continuation == null) {
                    emit(BookSearchResult(hits = listOf(hit(0)), finished = true, nextCursor = query.cursor("r", 0, 1)))
                } else {
                    emit(BookSearchResult(hits = listOf(hit(0), hit(1))))
                    kotlinx.coroutines.delay(100)
                    emit(BookSearchResult(hits = listOf(hit(0), hit(1), hit(2)), finished = true))
                }
            }
        }
        controller.update(BookSearchQuery("目标"))
        advanceTimeBy(301)
        runCurrent()
        repeat(10) { controller.nextPage() }
        runCurrent()
        assertThat(controller.state.value.result.hits.map { it.id }).containsExactly("0", "1").inOrder()
        repeat(10) { controller.nextPage() }
        advanceTimeBy(101)
        runCurrent()
        repeat(10) { controller.nextPage() }
        assertThat(calls).hasSize(2)
        assertThat(controller.state.value.result.hits.map { it.id }).containsExactly("0", "1", "2").inOrder()
    }

    @Test fun aNonAdvancingCursorStopsAutomaticLoadingWithAnError() = runTest {
        var calls = 0
        val controller = BookSearchController(backgroundScope) { query ->
            flow {
                calls++
                emit(
                    BookSearchResult(
                        hits = listOf(hit(calls.toLong())),
                        finished = true,
                        nextCursor = query.cursor("r", 0, 1),
                    ),
                )
            }
        }
        controller.update(BookSearchQuery("目标"))
        advanceTimeBy(301)
        runCurrent()
        controller.nextPage()
        runCurrent()
        repeat(10) { controller.nextPage() }
        assertThat(calls).isEqualTo(2)
        assertThat(controller.state.value.result.hits).hasSize(2)
        assertThat(controller.state.value.result.nextCursor).isNull()
        assertThat(controller.state.value.result.error).contains("进度未更新")
    }

    @Test fun cancellationAndFailureKeepEarlierHitsAndBlockAutomaticContinuation() = runTest {
        val controller = BookSearchController(backgroundScope) { query ->
            flow {
                if (query.continuation != null) throw IOException("续搜失败")
                emit(BookSearchResult(hits = listOf(hit(0)), finished = true, nextCursor = query.cursor("r", 0, 1)))
            }
        }
        controller.update(BookSearchQuery("目标"))
        advanceTimeBy(301)
        runCurrent()
        controller.nextPage()
        runCurrent()
        assertThat(controller.state.value.result.hits).containsExactly(hit(0))
        assertThat(controller.state.value.result.error).isEqualTo("续搜失败")
        controller.nextPage()
        assertThat(controller.state.value.searching).isFalse()
        controller.update(BookSearchQuery("目标"))
        advanceTimeBy(301)
        runCurrent()
        controller.nextPage()
        controller.close()
        controller.nextPage()
        assertThat(controller.state.value.searching).isFalse()
        assertThat(controller.state.value.cancelled).isTrue()
        assertThat(controller.state.value.result.hits).containsExactly(hit(0))
    }

    @Test fun extendingACompletedEmptyLiteralSkipsSearchButExplicitRetryStillRuns() = runTest {
        val calls = mutableListOf<String>()
        val empty = BookSearchResult(finished = true, scannedChapters = 3, totalChapters = 3, cachedChapters = 3)
        val controller = BookSearchController(backgroundScope) { query ->
            flow {
                calls += query.text
                emit(empty)
            }
        }
        controller.update(BookSearchQuery("aa"))
        advanceTimeBy(301)
        runCurrent()
        val originalSearchId = controller.state.value.searchId
        controller.update(BookSearchQuery("aax"))
        assertThat(controller.state.value.searching).isFalse()
        assertThat(controller.state.value.searchId).isGreaterThan(originalSearchId)
        controller.update(BookSearchQuery("aaxy"))
        advanceTimeBy(301)
        runCurrent()
        assertThat(calls).containsExactly("aa")
        assertThat(controller.state.value.query.text).isEqualTo("aaxy")
        assertThat(controller.state.value.result).isEqualTo(empty)
        controller.update(controller.state.value.query)
        advanceTimeBy(301)
        runCurrent()
        assertThat(calls).containsExactly("aa", "aaxy").inOrder()
    }

    @Test fun incompleteFailedSkippedOrLimitedEmptyResultsNeverSuppressAnExtendedSearch() = runTest {
        val complete = BookSearchResult(finished = true, scannedChapters = 3, totalChapters = 3)
        val cases = listOf(
            complete.copy(finished = false),
            complete.copy(error = "读取失败"),
            complete.copy(skippedChapters = 1),
            complete.copy(scannedChapters = 2),
            complete.copy(totalChapters = 0, scannedChapters = 0),
            complete.copy(limited = true),
            complete.copy(nextCursor = BookSearchQuery("aa").cursor("r", 0, 1)),
            complete.copy(hits = listOf(hit(0))),
        )
        for (result in cases) {
            val calls = mutableListOf<String>()
            val controller = BookSearchController(backgroundScope) { query ->
                flow {
                    calls += query.text
                    emit(result)
                }
            }
            controller.update(BookSearchQuery("aa"))
            advanceTimeBy(301)
            runCurrent()
            controller.update(BookSearchQuery("aax"))
            advanceTimeBy(301)
            runCurrent()
            assertThat(calls).containsExactly("aa", "aax").inOrder()
        }
    }

    @Test fun shorteningEditingScopeAndCaseChangesAlwaysRunANewSearch() = runTest {
        val changes = listOf(
            BookSearchQuery("a"),
            BookSearchQuery("abx"),
            BookSearchQuery("xaa"),
            BookSearchQuery("aax", matchCase = true),
            BookSearchQuery("aax", chapterIndex = 1),
        )
        for (query in changes) {
            val calls = mutableListOf<BookSearchQuery>()
            val controller = BookSearchController(backgroundScope) { next ->
                flow {
                    calls += next
                    emit(BookSearchResult(finished = true, scannedChapters = 3, totalChapters = 3))
                }
            }
            controller.update(BookSearchQuery("aa"))
            advanceTimeBy(301)
            runCurrent()
            controller.update(query)
            advanceTimeBy(301)
            runCurrent()
            assertThat(calls).containsExactly(BookSearchQuery("aa"), query).inOrder()
        }
    }

    @Test fun contentInvalidationAndClearingDiscardThePreviousEmptyResult() = runTest {
        val calls = mutableListOf<String>()
        val controller = BookSearchController(backgroundScope) { query ->
            flow {
                calls += query.text
                emit(BookSearchResult(finished = true, scannedChapters = 3, totalChapters = 3))
            }
        }
        controller.update(BookSearchQuery("aa"))
        advanceTimeBy(301)
        runCurrent()
        controller.invalidate()
        controller.update(BookSearchQuery("aax"))
        advanceTimeBy(301)
        runCurrent()
        controller.update(BookSearchQuery())
        controller.update(BookSearchQuery("aaxy"))
        advanceTimeBy(301)
        runCurrent()
        assertThat(calls).containsExactly("aa", "aax", "aaxy").inOrder()
    }
}
