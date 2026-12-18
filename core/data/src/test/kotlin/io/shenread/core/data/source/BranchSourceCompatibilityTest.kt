package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import io.shenread.core.data.repository.RoomBookSourceRepository
import io.shenread.core.model.source.BookSource
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.test.runTest
import org.junit.Test

class BranchSourceCompatibilityTest {
    @Test fun sigmaCallbackNamesKeepTheirBookChapterAndResultBindings() = runTest {
        val events = listOf(
            "addBookShelf", "delBookShelf", "startRead", "endRead", "saveRead",
            "startShelfRefresh", "endShelfRefresh", "clickCustomButton", "longClickCustomButton",
            "clickBookName", "longClickBookName", "clickAuthor", "longClickAuthor",
            "clickBookLabel", "longClickBookLabel", "clickShareBook", "clickCopyBookUrl",
            "clickCopyTocUrl", "clickCopyPlayUrl", "clickClearCache",
        )
        val logs = mutableListOf<String>()
        val host = object : HostServices by HostServices.Empty {
            override fun log(message: String) {
                logs += message
            }
        }
        val source = BookSource(
            "https://events.test",
            "Sigma 回调",
            eventListener = true,
            ruleContent = BookSource.ContentRule(
                callBackJs = "java.log(event+'|'+book.bookUrl+'|'+chapter.index+'|'+result);true;",
            ),
        )
        val book = io.shenread.core.model.book.Book(
            io.shenread.core.model.book.BookId("stable-id"), "书名", "作者", source.url,
            null, null, 0, 1, null, null, 0, sourceBookUrl = source.url + "/book",
        )
        val chapter = io.shenread.core.model.book.BookChapter(book.id, 0, "章节")
        val parser = RuleSourceParser(host)
        events.forEach { event -> assertThat(parser.sourceEvent(source, event, book, chapter, "payload")).isTrue() }
        assertThat(logs).containsExactlyElementsIn(events.map { "$it|https://events.test/book|0|payload" }).inOrder()
    }

    @Test fun remoteLibraryIsAvailableToCallbacksAndDisabledEventsMakeNoRequests() = runTest {
        val requests = mutableListOf<String>()
        val host = object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                requests += spec.url
                return HttpResult(spec.url, spec.url, "function handled(e){ return e === 'clickCustomButton'; }", 200)
            }
        }
        val source = RoomBookSourceRepository.parseSourceDefinition(
            """{
            "bookSourceUrl":"https://callbacks.test","bookSourceName":"回调",
            "eventListener":true,"customButton":true,
            "jsLib":"{\"helper\":\"https://libs.test/callback.js\"}",
            "ruleContent":{"callBackJs":"handled(event)"},
            "exploreScreen":"{\"类型\":[\"全部\",\"玄幻\"]}"
        }""",
        )
        val parser = RuleSourceParser(host)
        assertThat(source.customButton).isTrue()
        assertThat(parser.sourceEvent(source.copy(eventListener = false), "clickCustomButton")).isFalse()
        assertThat(requests).isEmpty()
        assertThat(parser.sourceEvent(source, "clickCustomButton")).isTrue()
        assertThat(parser.sourceEvent(source, "startRead")).isFalse()
        assertThat(requests).containsExactly("https://libs.test/callback.js")
        val filters = parser.exploreFilters(source, "https://callbacks.test/list")
        assertThat(filters.items.single().chars).containsExactly("全部", "玄幻").inOrder()
        assertThat(filters.values["类型"]).isEqualTo("全部")
    }

    @Test fun loginCheckCanReplaceResponseBodyBeforeParsing() = runTest {
        val host = object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec) = HttpResult(spec.url, spec.url, "wrong", 200)
        }
        val source = BookSource(
            "https://login.test",
            "登录处理",
            loginCheckJs =
                "if (result.statusCode != 200) throw 'status'; '<div id=\"body\">登录正文</div>';",
            ruleContent = BookSource.ContentRule(content = "#body@text"),
        )
        assertThat(RuleSourceParser(host).content(source, "https://login.test/chapter")).contains("登录正文")
    }

    @Test fun headerScriptSupportsJsTagsAndObjectResults() {
        val result = SourceScriptSupport.headers("<js>headers()</js>") {
            assertThat(it).isEqualTo("headers()")
            mapOf("Authorization" to "example")
        }
        assertThat(result).containsEntry("Authorization", "example")
    }
}
