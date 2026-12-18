package io.shenread.feature.reader

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.book.*
import kotlinx.coroutines.test.runTest
import org.junit.Test

class BookSearchNavigationTest {
    private val chapter = BookChapter(BookId("local:book"), 2, "第三章")
    private val content = ChapterContent(
        chapter,
        "前文跨",
        revision = "r1",
        canonicalStart = 1000,
        windowOffset = 300,
        chapterLength = 1000,
        isLocal = true,
    )
    private val next = content.copy(
        text = "块目标后文",
        originalText = "块目标后文",
        body = ChapterBody.Text("块目标后文"),
        windowOffset = 303,
    )
    private val hit = BookSearchHit(
        "cross",
        chapter.title,
        "跨块目标",
        0,
        4,
        ReadingLocator("r1", 1302, chapter.index, endOffset = 1306, offsetInChapter = 302),
    )

    @Test fun crossingHitCompletesWithOneReadAndPreservesTheOriginalWindowCoordinates() = runTest {
        val offsets = mutableListOf<Long>()
        val result = completeBookSearchWindow(content, hit) {
            offsets += it
            next
        }
        assertThat(offsets).containsExactly(303L)
        assertThat(result.text).isEqualTo("前文跨块目标后文")
        assertThat(result.originalText).isEqualTo(result.text)
        assertThat(result.body).isEqualTo(ChapterBody.Text(result.text))
        assertThat(result.canonicalStart).isEqualTo(1000L)
        assertThat(result.windowOffset).isEqualTo(300L)
        assertThat(result.chapterLength).isEqualTo(1000L)
        assertThat(result.locatorAt(2, 6).offset).isEqualTo(hit.locator.offset)
        assertThat(result.locatorAt(2, 6).endOffset).isEqualTo(hit.locator.endOffset)
    }

    @Test fun extensionIsLimitedToTheMatchAndAtMost128CharactersOfContext() = runTest {
        val large = "块目标" + "文".repeat(10_000)
        val result = completeBookSearchWindow(content, hit) {
            next.copy(text = large, originalText = large, body = ChapterBody.Text(large))
        }
        assertThat(result.text.length - content.text.length).isEqualTo(3 + 128)
        assertThat(result.text.length - content.text.length).isAtMost(256)
    }

    @Test fun changedOrNoncontiguousNextWindowsAreRejected() = runTest {
        val invalid = listOf(
            next.copy(revision = "r2"),
            next.copy(sourceKey = "different"),
            next.copy(chapter = chapter.copy(index = 1)),
            next.copy(windowOffset = 304),
            next.copy(canonicalStart = 0),
            next.copy(chapterLength = 2000),
            next.copy(isLocal = false),
            next.copy(text = "块", originalText = "块", body = ChapterBody.Text("块")),
        )
        invalid.forEach { candidate ->
            var failed = false
            try {
                completeBookSearchWindow(content, hit) { candidate }
            } catch (
                _: IllegalArgumentException,
            ) {
                failed = true
            }
            assertThat(failed).isTrue()
        }
    }

    @Test fun ordinaryAndInapplicableReadingNeverLoadsAnotherWindow() = runTest {
        val inside = hit.copy(locator = hit.locator.copy(endOffset = 1303))
        assertThat(completeBookSearchWindow(content, null) { error("unexpected read") }).isSameInstanceAs(content)
        assertThat(completeBookSearchWindow(content, inside) { error("unexpected read") }).isSameInstanceAs(content)
        val variants = listOf(
            content.copy(isLocal = false),
            content.copy(body = ChapterBody.Images(listOf("image"))),
            content.copy(offsetMap = TextOffsetMap(listOf(listOf(TextEdit(0, 1, 2))))),
        )
        variants.forEach { value ->
            assertThat(completeBookSearchWindow(value, hit) { error("unexpected read") }).isSameInstanceAs(value)
        }
        val different = hit.copy(locator = hit.locator.copy(chapterIndex = 1))
        assertThat(completeBookSearchWindow(content, different) { error("unexpected read") }).isSameInstanceAs(content)
    }

    @Test fun malformedOversizedHitIsRejectedBeforeAnyRead() = runTest {
        val oversized = hit.copy(locator = hit.locator.copy(endOffset = 1700))
        var failed = false
        try {
            completeBookSearchWindow(content, oversized) { error("unexpected read") }
        } catch (
            _: IllegalArgumentException,
        ) {
            failed = true
        }
        assertThat(failed).isTrue()
    }
}
