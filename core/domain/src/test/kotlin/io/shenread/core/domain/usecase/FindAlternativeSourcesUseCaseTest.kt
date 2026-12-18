package io.shenread.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.BookSourceState
import io.shenread.core.contracts.repository.ImportResult
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.SearchResult
import io.shenread.core.model.source.TocChapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * 换源候选的匹配规则测试。
 *
 * **换错书比不换更糟**：同名不同作者的书比比皆是，
 * 匹配过宽会让用户点一下就换成另一本书。
 */
class FindAlternativeSourcesUseCaseTest {
    @Test
    fun `unknown source types cannot silently become text alternatives`() = runTest {
        val parser = FakeParser(mapOf("unknown" to listOf(SearchResult("剑来", "烽火戏诸侯", "unknown/book"))))
        val useCase = FindAlternativeSourcesUseCase(
            FakeSources(listOf(source("unknown").copy(type = 999))),
            parser,
            Dispatchers.Unconfined,
        )
        assertThat(useCase(book())).isEmpty()
        assertThat(parser.requests).isEmpty()
    }

    @Test
    fun `text books never offer audio sources with the same name`() = runTest {
        val useCase = FindAlternativeSourcesUseCase(
            FakeSources(listOf(source("audio").copy(type = 1), source("text"))),
            FakeParser(
                mapOf(
                    "audio" to listOf(SearchResult("剑来", "烽火戏诸侯", "audio-book", null)),
                    "text" to listOf(SearchResult("剑来", "烽火戏诸侯", "text-book", null)),
                ),
            ),
            Dispatchers.Unconfined,
        )
        assertThat(useCase(book()).map { it.sourceUrl }).containsExactly("text")
    }

    private class FakeSources(private val list: List<BookSource>) : BookSourceRepository {
        override fun observeAll(): Flow<List<BookSource>> = flowOf(list)
        override fun observeAllIncludingDisabled(): Flow<List<BookSourceState>> = flowOf(
            list.map {
                BookSourceState(it, true)
            },
        )

        override suspend fun getSource(sourceUrl: String): BookSource? = list.firstOrNull { it.url == sourceUrl }
        override suspend fun import(json: String): ImportResult = ImportResult(0, 0, emptyList())
        override suspend fun count(): Int = list.size
        override suspend fun setEnabled(sourceUrl: String, enabled: Boolean) = Unit
        override suspend fun delete(sourceUrl: String) = Unit

        override suspend fun exportAll(): String = "[]"
    }

    private class FakeParser(private val hits: Map<String, List<SearchResult>>, private val failure: String? = null) :
        SourceParser {
        val requests = mutableListOf<String>()
        override suspend fun search(source: BookSource, keyword: String, page: Int): List<SearchResult> {
            requests += source.url
            check(source.url != failure) { "网络暂不可用" }
            return hits[source.url].orEmpty()
        }

        override suspend fun toc(source: BookSource, bookUrl: String): List<TocChapter> = emptyList()
        override suspend fun content(source: BookSource, chapterUrl: String): String? = null
    }

    private fun book(name: String = "剑来", author: String = "烽火戏诸侯", origin: String = "current") = Book(
        id = BookId("https://current/1"),
        name = name,
        author = author,
        origin = origin,
        coverUrl = null,
        intro = null,
        groupId = 0,
        totalChapterCount = 0,
        lastReadChapterTitle = null,
        lastReadAt = null,
        updatedAt = 0,
    )

    private fun source(url: String) = BookSource(url = url, name = url)

    @Test
    fun `explicit source selection only searches that source and reports its failure`() = runTest {
        val parser = FakeParser(
            mapOf("good" to listOf(SearchResult("剑来", "烽火戏诸侯", "https://good/1"))),
            failure = "bad",
        )
        val useCase = FindAlternativeSourcesUseCase(
            FakeSources(listOf(source("current"), source("bad"), source("good"))),
            parser,
            Dispatchers.Unconfined,
        )
        assertThat(useCase(book(), setOf("good")).map { it.sourceUrl }).containsExactly("good")
        assertThat(parser.requests).containsExactly("good")
        val error = runCatching { useCase(book(), setOf("bad")) }.exceptionOrNull()
        assertThat(error).isInstanceOf(IllegalStateException::class.java)
        assertThat(error?.message).isEqualTo("网络暂不可用")
        assertThat(parser.requests).containsExactly("good", "bad").inOrder()
    }

    @Test
    fun `excludes the current source`() = runTest {
        val useCase = FindAlternativeSourcesUseCase(
            FakeSources(listOf(source("current"), source("other"))),
            FakeParser(
                mapOf(
                    "current" to { listOf(SearchResult("剑来", "烽火戏诸侯", "https://current/1")) },
                    "other" to { listOf(SearchResult("剑来", "烽火戏诸侯", "https://other/1")) },
                ).mapValues { (_, v) -> v() }.mapValues { it.value },
            ),
            Dispatchers.Unconfined,
        )

        val alternatives = useCase(book())
        assertThat(alternatives.map { it.sourceUrl }).containsExactly("other")
    }

    @Test
    fun `rejects same title with different author`() = runTest {
        val useCase = FindAlternativeSourcesUseCase(
            FakeSources(listOf(source("other"))),
            FakeParser(mapOf("other" to listOf(SearchResult("剑来", "别人写的", "https://other/1")))),
            Dispatchers.Unconfined,
        )

        assertThat(useCase(book())).isEmpty()
    }

    @Test
    fun `accepts author after removing authorship suffix`() = runTest {
        val useCase = FindAlternativeSourcesUseCase(
            FakeSources(listOf(source("other"))),
            FakeParser(mapOf("other" to listOf(SearchResult("剑来", "烽火戏诸侯 著", "https://other/1")))),
            Dispatchers.Unconfined,
        )

        assertThat(useCase(book())).hasSize(1)
    }

    @Test
    fun `rejects author whose name only contains the expected author`() = runTest {
        val useCase = FindAlternativeSourcesUseCase(
            FakeSources(listOf(source("other"))),
            FakeParser(mapOf("other" to listOf(SearchResult("剑来", "烽火戏诸侯新传", "https://other/1")))),
            Dispatchers.Unconfined,
        )

        assertThat(useCase(book())).isEmpty()
    }

    @Test
    fun `ignores whitespace differences in title`() = runTest {
        val useCase = FindAlternativeSourcesUseCase(
            FakeSources(listOf(source("other"))),
            FakeParser(mapOf("other" to listOf(SearchResult(" 剑 来 ", "烽火戏诸侯", "https://other/1")))),
            Dispatchers.Unconfined,
        )

        assertThat(useCase(book())).hasSize(1)
    }

    @Test
    fun `failing source is skipped not propagated`() = runTest {
        val useCase = FindAlternativeSourcesUseCase(
            FakeSources(listOf(source("bad"), source("good"))),
            object : SourceParser {
                override suspend fun search(source: BookSource, keyword: String, page: Int): List<SearchResult> =
                    if (source.url ==
                        "bad"
                    ) {
                        throw IllegalStateException("挂了")
                    } else {
                        listOf(SearchResult("剑来", "烽火戏诸侯", "https://good/1"))
                    }

                override suspend fun toc(source: BookSource, bookUrl: String): List<TocChapter> = emptyList()
                override suspend fun content(source: BookSource, chapterUrl: String): String? = null
            },
            Dispatchers.Unconfined,
        )

        assertThat(useCase(book()).map { it.sourceUrl }).containsExactly("good")
    }
}
