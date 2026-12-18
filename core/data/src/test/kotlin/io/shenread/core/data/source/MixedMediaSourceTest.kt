package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import io.shenread.core.data.repository.RoomBookSourceRepository
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookType
import io.shenread.core.model.book.ChapterBody
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.test.runTest
import org.junit.Test

class MixedMediaSourceTest {
    private val source = RoomBookSourceRepository.parseSourceDefinition(
        """
        {
          "bookSourceUrl": "https://mixed.test",
          "bookSourceName": "混合源",
          "searchUrl": "/search",
          "ruleSearch": {"bookList": "li", "name": "a@text", "bookUrl": "a@href", "bookType": "a@data-type"},
          "ruleExplore": {"bookList": "li", "name": "a@text", "bookUrl": "a@href", "kind": "a@data-kind"},
          "ruleBookInfo": {"name": "h1@text", "bookType": "h1@data-type"},
          "ruleContent": {"content": "main@text"}
        }
        """.trimIndent(),
    )
    private val host = object : HostServices by HostServices.Empty {
        override suspend fun fetch(spec: RequestSpec): HttpResult {
            val body = when (spec.url.substringAfter("mixed.test")) {
                "/search", "/explore" -> """
                    <li><a href="/novel" data-type="text" data-kind="连载">小说</a></li>
                    <li><a href="/listen" data-type="1" data-kind="有声书">有声书</a></li>
                    <li><a href="/watch" data-type="video/mp4" data-kind="电影">电影</a></li>
                    <li><a href="https://cdn.test/episode.m4a?token=fixture">单集</a></li>
                """.trimIndent()

                "/watch" -> """<meta property="og:type" content="video.movie"><h1>电影</h1>"""

                "/listen" -> """<h1 data-type="audio">有声书</h1>"""

                "/novel" -> """<h1>小说</h1>"""

                "/read" -> "<main>这一章的文字</main>"

                "/audio" -> "<main>https://cdn.test/listen.mp3</main>"

                "/video" -> "<main>https://cdn.test/watch.mp4</main>"

                else -> error("Unexpected request ${spec.url}")
            }
            return HttpResult(spec.url, spec.url, body, 200)
        }
    }
    private val parser = RuleSourceParser(host)

    @Test fun searchExploreAndDetailsResolveEachItem() = runTest {
        val types = listOf(BookType.TEXT, BookType.AUDIO, BookType.VIDEO, BookType.AUDIO)
        assertThat(parser.search(source, "关键词").map { it.type }).containsExactlyElementsIn(types).inOrder()
        assertThat(parser.explore(source, "/explore").map { it.effectiveType(source.type) })
            .containsExactlyElementsIn(types).inOrder()
        assertThat(parser.explore(source.copy(ruleExplore = null), "/explore").map { it.type })
            .containsExactlyElementsIn(types).inOrder()
        assertThat(parser.bookInfo(source, "https://mixed.test/listen")?.type).isEqualTo(BookType.AUDIO)
        assertThat(parser.bookInfo(source, "https://mixed.test/watch")?.type).isEqualTo(BookType.VIDEO)
        assertThat(parser.bookInfo(source, "https://mixed.test/novel")?.type).isNull()
    }

    @Test fun sameSourceParsesTextAudioVideoAndDirectMediaUsingSavedItemType() = runTest {
        val results = parser.search(source, "关键词")
        val pages = listOf("read", "audio", "video")
        val expected = listOf(
            ChapterBody.Text("　　这一章的文字"),
            ChapterBody.Media("https://cdn.test/listen.mp3"),
            ChapterBody.Media("https://cdn.test/watch.mp4", video = true),
        )
        for ((index, page) in pages.withIndex()) {
            val result = results[index]
            val book = onlineBook(result.bookUrl, result.name, result.effectiveType(source.type))
            val url = "https://mixed.test/$page"
            val body = parser.contentWithContext(source, url, book, BookChapter(book.id, 0, book.name, false, url)).body
            assertThat(body).isEqualTo(expected[index])
        }

        val direct = results.last()
        val book = onlineBook(direct.bookUrl, direct.name, direct.effectiveType(source.type))
        val item = parser.toc(source, direct.bookUrl, book).single()
        val chapter = BookChapter(book.id, 0, item.title, false, item.url)
        assertThat(parser.contentWithContext(source, item.url, book, chapter).body)
            .isEqualTo(ChapterBody.Media(direct.bookUrl))
    }

    private fun onlineBook(url: String, title: String, type: BookType) =
        Book(BookId(url), title, "", source.url, null, null, 0, 0, null, null, 0, type = type)
}
