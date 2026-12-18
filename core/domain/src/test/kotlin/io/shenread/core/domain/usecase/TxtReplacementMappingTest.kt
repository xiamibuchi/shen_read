package io.shenread.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.mockk
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.contracts.repository.ReplaceRuleRepository
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ChapterContent
import io.shenread.core.model.settings.ReplaceRule
import kotlinx.coroutines.test.runTest
import org.junit.Test

class TxtReplacementMappingTest {
    @Test fun nonTextContentDoesNotConsultReplacementRules() = runTest {
        val chapters = mockk<ChapterRepository>()
        val books = mockk<BookRepository>()
        val id = BookId("audio")
        val content = ChapterContent(
            BookChapter(id, 0, "第一集"),
            "",
            body = io.shenread.core.model.book.ChapterBody.Media("https://x/a?foo=&amp;bar=1"),
        )
        coEvery { chapters.getContent(id, 0) } returns content
        assertThat(LoadChapterUseCase(chapters, books, apply)(id, 0).getOrThrow()).isEqualTo(content)
        io.mockk.coVerify(exactly = 0) { repository.getEnabledFor(any()) }
    }
    private val repository = mockk<ReplaceRuleRepository>()
    private val apply = ApplyReplaceRulesUseCase(repository)

    @Test fun literalAndCapturingGroupRulesComposeAndRetainOriginalAnchor() = runTest {
        coEvery { repository.getEnabledFor(any()) } returns listOf(
            ReplaceRule(id = 1, name = "删除水印", pattern = "广告", replacement = "", isRegex = false),
            ReplaceRule(id = 2, name = "展开人名", pattern = "(甲)(乙)", replacement = "$2--$1", isRegex = true),
        )
        val original = "广告前甲乙尾部"
        val (text, mapping) = apply.withMapping(original, "source")
        assertThat(text).isEqualTo("前乙--甲尾部")
        assertThat(mapping.toDisplay(original.indexOf("尾部"))).isEqualTo(text.indexOf("尾部"))
        assertThat(mapping.toOriginal(text.indexOf("尾部"))).isEqualTo(original.indexOf("尾部"))
    }

    @Test fun malformedRuleDoesNotInvalidateOtherRulesOrMapping() = runTest {
        coEvery { repository.getEnabledFor(any()) } returns listOf(
            ReplaceRule(id = 1, name = "错误正则", pattern = "[", replacement = "X", isRegex = true),
            ReplaceRule(id = 2, name = "正常规则", pattern = "广告", replacement = "", isRegex = false),
        )
        val (text, mapping) = apply.withMapping("广告正文", null)
        assertThat(text).isEqualTo("正文")
        assertThat(mapping.toOriginal(1)).isEqualTo(3)
    }

    @Test fun everyLocalFormatBypassesRulesEvenWhenCalledDirectly() = runTest {
        for (origin in listOf("loc_book", "loc_book:epub", "loc_book:mobi")) {
            assertThat(apply("广告标题", origin, ApplyReplaceRulesUseCase.Target.Title)).isEqualTo("广告标题")
            assertThat(apply.withMapping("广告正文", origin).first).isEqualTo("广告正文")
            assertThat(apply.hasContentRules(origin)).isFalse()
        }
        io.mockk.coVerify(exactly = 0) { repository.getEnabledFor(any()) }
    }

    @Test fun localWindowAndTitleNeverConsultReplacementRules() = runTest {
        val chapters = mockk<ChapterRepository>()
        val books = mockk<BookRepository>()
        val id = BookId("local:test")
        coEvery { chapters.getContent(id, 0) } returns
            ChapterContent(BookChapter(id, 0, "全文"), "窗口正文", chapterLength = 1000000, isLocal = true)
        coEvery { books.getBook(id) } returns null
        coEvery { repository.getEnabledFor(any()) } returns
            listOf(ReplaceRule(id = 1, name = "跨段落", pattern = "(?s)^.*$", replacement = "正文", isRegex = true))
        val result = LoadChapterUseCase(chapters, books, apply)(id, 0)
        val loaded = result.getOrThrow()
        assertThat(loaded.text).isEqualTo("窗口正文")
        assertThat(loaded.chapter.title).isEqualTo("全文")
        assertThat(loaded.applyReplacements).isFalse()
        io.mockk.coVerify(exactly = 0) { repository.getEnabledFor(any()) }
        io.mockk.coVerify(exactly = 0) { books.getBook(any()) }
    }
}
