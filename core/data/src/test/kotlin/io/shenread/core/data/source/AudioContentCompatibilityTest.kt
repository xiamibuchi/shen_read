package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.book.ChapterBody
import io.shenread.core.model.source.BookSource
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.test.runTest
import org.junit.Test

class AudioContentCompatibilityTest {
    @Test fun browserValidAudioPathsWithSquareBracketsAreNotDiscardedByUriValidation() = runTest {
        val host = object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec): HttpResult = HttpResult(
                spec.url,
                spec.url,
                "<audio src='https://cdn.test/[album]/001.mp3'></audio>",
                200,
            )
        }
        val source = BookSource(
            "https://audio.test",
            "带方括号的音频",
            type = 1,
            ruleContent = BookSource.ContentRule(content = "audio@src"),
        )
        assertThat(RuleSourceParser(host).contentBody(source, "https://audio.test/chapter"))
            .isEqualTo(ChapterBody.Media("https://cdn.test/[album]/001.mp3"))
    }

    @Test fun searchVariablesFollowTheirBookIntoSeparateTocCallsWithoutLeakingBetweenItems() = runTest {
        val calls = mutableListOf<String>()
        val host = object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                calls += spec.url
                val body = when {
                    spec.url.endsWith("search") -> """[{"id":12,"title":"一"},{"id":34,"title":"二"}]"""
                    else -> """{"items":[{"title":"章节","url":"https://cdn.test/free.mp3"}]}"""
                }
                return HttpResult(spec.url, spec.url, body, 200)
            }
        }
        val source = BookSource(
            "https://audio.test",
            "书籍变量",
            type = 1,
            searchUrl = "/search",
            ruleSearch = BookSource.SearchRule(
                bookList = "$[*]",
                name = "title@put:{book:id}",
                bookUrl = "https://audio.test/book/{\$.id}",
                lastChapter = "@js:java.put('json',JSON.stringify(result));''",
            ),
            ruleBookInfo = BookSource.BookInfoRule(tocUrl = "https://audio.test/toc/@get:{book}"),
            ruleToc = BookSource.TocRule(chapterList = "items", chapterName = "title", chapterUrl = "url"),
        )
        val parser = RuleSourceParser(host).apply { strictJs = true }
        val hits = parser.search(source, "书", 1)
        assertThat(hits.map { parser.tocPageUrl(source, it.bookUrl) })
            .containsExactly("https://audio.test/toc/12", "https://audio.test/toc/34").inOrder()
        val jsonSource = source.copy(
            ruleToc = BookSource.TocRule(
                chapterList = "@js:[java.get('json')]",
                chapterName = "title",
                chapterUrl = "https://cdn.test/{\$.id}.mp3",
            ),
        )
        val jsonHits = parser.search(jsonSource, "书", 1)
        assertThat(parser.toc(jsonSource, jsonHits.first().bookUrl).map { it.title }).containsExactly("一")
    }

    @Test fun batchTocPagesAreVisitedOnceWithoutReapplyingTheBatchScript() = runTest {
        val calls = mutableListOf<String>()
        val host = object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                calls += spec.url
                val name = spec.url.substringAfterLast('/')
                return HttpResult(spec.url, spec.url, """{"items":[{"name":"$name","url":"/$name.mp3"}]}""", 200)
            }
        }
        val source = BookSource(
            "https://audio.test",
            "多页目录",
            type = 1,
            ruleToc = BookSource.TocRule(
                chapterList = "items",
                chapterName = "name",
                chapterUrl = "url",
                nextTocUrl = "@js: [baseUrl + '/two', baseUrl + '/three']",
            ),
        )
        val chapters = RuleSourceParser(host).toc(source, "https://audio.test/one")
        assertThat(chapters.map { it.title }).containsExactly("one", "two", "three").inOrder()
        assertThat(
            calls,
        ).containsExactly("https://audio.test/one", "https://audio.test/one/two", "https://audio.test/one/three")
    }

    @Test fun emptyAudioRuleUsesTheChapterAddressAndKeepsPerChapterHeaders() = runTest {
        val source =
            BookSource("https://audio.test", "直播", type = 1, ruleContent = BookSource.ContentRule(content = ""))
        val body = RuleSourceParser(HostServices.Empty).contentBody(
            source,
            """https://cdn.test/live.m3u8,{"headers":{"Referer":"https://audio.test"}}""",
        )
        assertThat(body).isEqualTo(
            ChapterBody.Media("https://cdn.test/live.m3u8", headers = mapOf("Referer" to "https://audio.test")),
        )
    }

    @Test fun webViewRequestOptionsAreHonoredWithoutChangingOrdinaryRequests() = runTest {
        var rendered = false
        val host = object : HostServices by HostServices.Empty {
            override suspend fun fetchWebContent(spec: RequestSpec, script: String?, sourceRegex: String?): HttpResult {
                rendered = spec.useWebView
                return HttpResult(spec.url, spec.url, "<audio src='https://cdn.test/episode.mp3'></audio>", 200)
            }
        }
        val source = BookSource(
            "https://audio.test",
            "网页音频",
            type = 1,
            ruleContent = BookSource.ContentRule(content = "audio@src"),
        )
        val body = RuleSourceParser(host).contentBody(source, """https://audio.test/episode,{"webView":true}""")
        assertThat(rendered).isTrue()
        assertThat((body as ChapterBody.Media).url).isEqualTo("https://cdn.test/episode.mp3")
    }
}
