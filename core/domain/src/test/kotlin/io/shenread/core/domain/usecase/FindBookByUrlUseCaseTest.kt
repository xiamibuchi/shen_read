package io.shenread.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.SearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Test

class FindBookByUrlUseCaseTest {
    private val sources = mockk<BookSourceRepository>()
    private val parser = mockk<SourceParser>()
    private val useCase = FindBookByUrlUseCase(sources, parser, Dispatchers.Unconfined)
    private val url = "https://detail.test/book/1"

    @Test fun `cross domain pattern precedes host fallback and malformed regex is isolated`() = runTest {
        val pattern = BookSource("https://other.test", "跨域源", bookUrlPattern = "https://detail[.]test/book/.*")
        val host = BookSource("https://detail.test", "同域源", bookUrlPattern = "[")
        val disabled = pattern.copy(url = "https://disabled", enabled = false)
        val none = host.copy(url = "https://detail.test/none", bookUrlPattern = "NONE")
        every { sources.observeVisible() } returns flowOf(listOf(host, disabled, none, pattern))
        coEvery { sources.resolveSource(any(), any()) } coAnswers { firstArg() }
        coEvery { parser.bookInfo(any(), url) } returns SearchResult("书", "作者", url)
        val hits = useCase(url)
        assertThat(hits.map { it.sourceName }).containsExactly("跨域源", "同域源").inOrder()
        coVerify(exactly = 0) { parser.bookInfo(disabled, any()) }
        coVerify(exactly = 0) { parser.bookInfo(none, any()) }
    }

    @Test fun `unsupported URL is reported before issuing requests`() = runTest {
        every { sources.observeVisible() } returns flowOf(emptyList())
        assertThat(runCatching { useCase(url) }.exceptionOrNull()?.message).contains("没有已启用")
        coVerify(exactly = 0) { parser.bookInfo(any(), any()) }
    }

    @Test fun `invalid URL is rejected`() = runTest {
        assertThat(runCatching { useCase("file:///private") }.exceptionOrNull()?.message).contains("http")
    }

    @Test fun `explicit source from a script precedes automatic candidates`() = runTest {
        val preferred = BookSource("https://script.test", "脚本指定", enabled = false)
        val automatic = BookSource("https://detail.test", "自动匹配")
        every { sources.observeVisible() } returns flowOf(listOf(automatic, preferred))
        assertThat(useCase.candidates(url, preferred.url)).containsExactly(preferred, automatic).inOrder()
    }
}
