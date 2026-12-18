package io.shenread.feature.reader

import com.google.common.truth.Truth.assertThat
import io.shenread.core.common.animation.ReaderRetryBackoff
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ChapterContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class ContinuousTextWindowTest {
    @Test fun extendingAcrossVolumeHeadersDoesNotLoadHeadersOrLoopAtTheBookEnds() = runTest {
        val chapters = listOf(0, 1, 2, 3, 4, 5).map { index ->
            BookChapter(BookId("book"), index, "章$index", isVolume = index !in setOf(1, 4))
        }
        val calls = mutableListOf<Pair<Int, Long>>()
        fun adjacent(content: ChapterContent, previous: Boolean) =
            adjacentReadableTextWindow(content, previous, chapters)
        val forward = ContinuousTextWindow(document(1), chapters.size, this, adjacent = ::adjacent) { index, offset ->
            calls += index to offset
            document(index)
        }
        forward.extend(false)
        runCurrent()
        forward.extend(false)
        runCurrent()
        assertThat(calls).containsExactly(4 to 0L)
        assertThat(forward.documents.map { it.chapter.index }).containsExactly(1, 4).inOrder()
        assertThat(forward.loadState(false)).isEqualTo(AdjacentLoad.Idle)
        calls.clear()
        val backward = ContinuousTextWindow(document(4), chapters.size, this, adjacent = ::adjacent) { index, offset ->
            calls += index to offset
            document(index)
        }
        backward.extend(true)
        runCurrent()
        backward.extend(true)
        runCurrent()
        assertThat(calls).containsExactly(1 to Long.MAX_VALUE)
        assertThat(backward.documents.map { it.chapter.index }).containsExactly(1, 4).inOrder()
        assertThat(backward.loadState(true)).isEqualTo(AdjacentLoad.Idle)
    }

    private fun document(index: Int, text: String = "段落\n") = ChapterContent(
        BookChapter(
            BookId("book"),
            index,
            "章" + index,
        ),
        text,
        revision = "r",
    )

    @Test fun chunkingPreservesParagraphsAndExactOffsetsIncludingEmptyAndVeryLongParagraphs() {
        for (text in listOf("", "段\n".repeat(10000), "长".repeat(20000) + "\n末段")) {
            val blocks = continuousTextBlocks(document(0, text))
            assertThat(blocks.joinToString("") { it.text }).isEqualTo(text)
            assertThat(blocks.first().start).isEqualTo(0)
            assertThat(blocks.last().end).isEqualTo(text.length)
            blocks.zipWithNext().forEach { (before, after) ->
                assertThat(before.end).isEqualTo(after.start)
                assertThat(text[before.end - 1]).isEqualTo('\n')
            }
        }
    }

    @Test fun adjacencyUsesOriginalWindowLengthAndThePreviousChapterEnd() {
        val content = document(1, "替换后").copy(windowOffset = 100, originalText = "原文", chapterLength = 200)
        assertThat(adjacentTextWindow(content, false, 3)).isEqualTo(1 to 102L)
        assertThat(adjacentTextWindow(content, true, 3)).isEqualTo(1 to 99L)
        assertThat(adjacentTextWindow(document(1), true, 3)).isEqualTo(0 to Long.MAX_VALUE)
        assertThat(adjacentTextWindow(document(0), true, 3)).isNull()
        assertThat(adjacentTextWindow(document(2), false, 3)).isNull()
    }

    @Test fun advancingAndReversingKeepsAtMostFiveWindowsAndStableKeys() = runTest {
        val window = ContinuousTextWindow(document(0), 20, this) { index, _ -> document(index) }
        repeat(12) {
            window.focus(window.documents.last())
            window.extend(false)
            runCurrent()
            assertThat(window.documents.size).isAtMost(ContinuousTextWindow.MAX_WINDOWS)
        }
        assertThat(window.documents.last().chapter.index).isEqualTo(12)
        val retained = window.blocks.map { it.key }
        window.focus(window.documents.first())
        window.extend(true)
        runCurrent()
        assertThat(window.documents.size).isAtMost(ContinuousTextWindow.MAX_WINDOWS)
        assertThat(window.blocks.map { it.key }.intersect(retained.toSet())).isNotEmpty()
    }

    @Test fun aFullWindowOnlyLoadsNeighborsItCanRetain() = runTest {
        val requested = mutableListOf<Int>()
        val window = ContinuousTextWindow(document(4), 10, this) { index, _ ->
            requested += index
            document(index)
        }
        repeat(2) {
            window.extend(true)
            window.extend(false)
            runCurrent()
        }
        assertThat(window.documents.map { it.chapter.index }).containsExactly(2, 3, 4, 5, 6).inOrder()
        requested.clear()
        repeat(3) {
            window.extend(true)
            window.extend(false)
            runCurrent()
        }
        assertThat(requested).isEmpty()

        window.focus(window.documents[3])
        window.extend(false)
        runCurrent()
        assertThat(window.documents.map { it.chapter.index }).containsExactly(3, 4, 5, 6, 7).inOrder()

        window.focus(window.documents[1])
        window.extend(true)
        runCurrent()
        assertThat(window.documents.map { it.chapter.index }).containsExactly(2, 3, 4, 5, 6).inOrder()
        assertThat(requested).containsExactly(7, 2).inOrder()
    }

    @Test fun failedAdjacentReadPreservesVisibleContentAndCanBeRetried() = runTest {
        var attempts = 0
        val clock = { ReaderRetryBackoff { testScheduler.currentTime } }
        val window = ContinuousTextWindow(document(0), 3, this, retryBackoff = clock) { index, _ ->
            if (attempts++ == 0) throw IOException("暂时离线")
            document(index)
        }
        window.extend(false)
        runCurrent()
        assertThat(window.loadState(false)).isEqualTo(AdjacentLoad.Failed("暂时离线"))
        assertThat(window.documents.map { it.chapter.index }).containsExactly(0)
        window.extend(false, AdjacentLoadTrigger.Scroll)
        runCurrent()
        assertThat(attempts).isEqualTo(1)
        window.extend(false, AdjacentLoadTrigger.Retry)
        advanceTimeBy(999)
        assertThat(attempts).isEqualTo(1)
        advanceTimeBy(1)
        runCurrent()
        assertThat(window.loadState(false)).isEqualTo(AdjacentLoad.Idle)
        assertThat(window.documents.map { it.chapter.index }).containsExactly(0, 1).inOrder()
    }

    @Test fun aSuccessfulPreviousLoadCannotClearTheNextFailureAndDragsRespectBackoff() = runTest {
        val finishPrevious = CompletableDeferred<Unit>()
        var forwardAttempts = 0
        val clock = { ReaderRetryBackoff { testScheduler.currentTime } }
        val window = ContinuousTextWindow(document(1), 3, this, retryBackoff = clock) { index, _ ->
            if (index == 0) finishPrevious.await()
            if (index == 2 && ++forwardAttempts <= 2) throw IOException("网络异常")
            document(index)
        }
        window.extend(true)
        window.extend(false)
        runCurrent()
        finishPrevious.complete(Unit)
        runCurrent()
        assertThat(window.loadState(false)).isEqualTo(AdjacentLoad.Failed("网络异常"))
        advanceTimeBy(1_000)
        repeat(3) { window.extend(false, AdjacentLoadTrigger.Scroll) }
        runCurrent()
        assertThat(forwardAttempts).isEqualTo(2)
        advanceTimeBy(1_999)
        window.extend(false, AdjacentLoadTrigger.Scroll)
        runCurrent()
        assertThat(forwardAttempts).isEqualTo(2)
        advanceTimeBy(1)
        window.extend(false, AdjacentLoadTrigger.Scroll)
        runCurrent()
        assertThat(window.documents.map { it.chapter.index }).containsExactly(0, 1, 2).inOrder()
    }

    @Test fun anInFlightOrMissingChapterIsNeverRequestedAgainByADrag() = runTest {
        var attempts = 0
        val window = ContinuousTextWindow(document(0), 2, this) { index, _ ->
            attempts++
            delay(1_000)
            document(index)
        }
        window.extend(false)
        runCurrent()
        repeat(3) { window.extend(false, AdjacentLoadTrigger.Scroll) }
        assertThat(attempts).isEqualTo(1)
        assertThat(window.loadState(false)).isEqualTo(AdjacentLoad.Loading)
        advanceTimeBy(1_000)
        runCurrent()
        window.extend(false, AdjacentLoadTrigger.Scroll)
        runCurrent()
        assertThat(attempts).isEqualTo(1)
        assertThat(window.loadState(false)).isEqualTo(AdjacentLoad.Idle)
    }

    @Test fun aTimedOutChapterStopsLoadingAndTheNextDragCanRetry() = runTest {
        var attempts = 0
        val clock = { ReaderRetryBackoff { testScheduler.currentTime } }
        val window = ContinuousTextWindow(document(0), 2, this, retryBackoff = clock) { index, _ ->
            if (++attempts == 1) delay(CHAPTER_LOAD_TIMEOUT_MS + 1)
            document(index)
        }
        window.extend(false)
        advanceTimeBy(CHAPTER_LOAD_TIMEOUT_MS)
        runCurrent()
        assertThat(window.loadState(false)).isEqualTo(AdjacentLoad.Failed("章节加载超时"))
        advanceTimeBy(1_000)
        window.extend(false, AdjacentLoadTrigger.Scroll)
        runCurrent()
        assertThat(window.documents.map { it.chapter.index }).containsExactly(0, 1).inOrder()
    }
}
