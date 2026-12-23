package io.shenread.core.data.repository

import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.data.source.SourceCheckOptions
import io.shenread.core.data.source.SourceCheckResult
import io.shenread.core.data.source.SourceRateLimiter
import io.shenread.core.data.source.SourceStage
import io.shenread.core.data.source.SourceStageResult
import io.shenread.core.data.source.isCurrent
import io.shenread.core.data.source.sourceCheckFingerprint
import io.shenread.core.data.source.summary
import io.shenread.core.model.source.BookSource
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Test

class SourceCheckWorkflowTest {
    private val sessions = mockk<SourceSessionRepository>(relaxed = true) {
        every { variables(any()) } returns emptyMap()
        every { exploreValues(any()) } returns emptyMap()
        every { exploreCache(any()) } returns null
    }
    private val source = BookSource(
        "https://check.test",
        "检查源",
        searchUrl = "/search?q={{key}}",
        ruleSearch = BookSource.SearchRule(
            bookList = "class.book",
            name = "tag.a@text",
            bookUrl = "tag.a@href",
            checkKeyWord = "已知书名",
        ),
        ruleToc = BookSource.TocRule(
            chapterList = "class.entry",
            chapterName = "text",
            chapterUrl = "href",
            isVolume = "@js:result.hasClass('volume')",
            isVip = "@js:result.hasClass('vip')",
        ),
        ruleContent = BookSource.ContentRule(content = "id.content@text"),
    )

    private class FixtureHost : HostServices by HostServices.Empty {
        val requested = mutableListOf<String>()
        override suspend fun fetch(spec: RequestSpec): HttpResult {
            requested += spec.url
            val body = when {
                spec.url.contains("/search") || spec.url.endsWith("/explore") ->
                    "<div class='book'><a href='/book'>测试书</a></div>"

                spec.url.endsWith("/book") ->
                    """
                    <a class='entry volume' href='/volume'>第一卷</a>
                    <a class='entry vip' href='/paid'>付费章节</a>
                    <a class='entry' href='/free'>免费章节</a>
                """

                spec.url.endsWith("/free") -> "<div id='content'>可阅读正文</div>"

                else -> ""
            }
            return HttpResult(spec.url, spec.url, body, 200)
        }
    }

    private fun repository(source: BookSource, host: HostServices): SourceDiagnosticsRepository {
        val sources = mockk<BookSourceRepository> { coEvery { getSource(source.url) } returns source }
        return SourceDiagnosticsRepository(sources, host, sessions, SourceRateLimiter(), Dispatchers.IO)
    }

    @Test fun sourceKeywordIsPreferredAndCanBeOverriddenWithoutTreatingDebugCommandsAsTitles() = runBlocking {
        val host = FixtureHost()
        val repository = repository(source, host)
        val options = SourceCheckOptions(keyword = "用户关键词", stages = setOf(SourceStage.SEARCH))
        val known = repository.check(source.url, options) {}
        val user = repository.check(source.url, options.copy(useSourceKeyword = false)) {}
        assertThat(known.results.single().status).isEqualTo("通过")
        assertThat(known.results.single().detail).contains("已知书名")
        assertThat(user.results.single().detail).contains("用户关键词")
        val debugSource = source.copy(ruleSearch = source.ruleSearch!!.copy(checkKeyWord = "https://check.test/book"))
        assertThat(sourceCheckKeyword(debugSource, options)).isEqualTo("用户关键词")
    }

    @Test fun dynamicDiscoveryControlsDoNotPreventCheckingTheFirstRealCategory() = runBlocking {
        val dynamic = source.copy(
            exploreUrl = "@js:JSON.stringify([" +
                "{title:'筛选',type:'select',chars:['默认']},{title:'分类',url:'/explore'}])",
        )
        val host = FixtureHost()
        val checked = repository(dynamic, host).check(
            dynamic.url,
            SourceCheckOptions(stages = setOf(SourceStage.EXPLORE)),
        ) {}
        assertThat(checked.results.single().status).isEqualTo("通过")
        assertThat(checked.results.single().detail).contains("分类")
        assertThat(host.requested.single()).isEqualTo("https://check.test/explore")
    }

    @Test fun cleanupKeepsDiscoveryWhenSearchFailsAndChecksTheRemainingStages() = runBlocking {
        val discovery = source.copy(exploreUrl = "分类::/explore")
        val fixture = FixtureHost()
        val host = object : HostServices by fixture {
            override suspend fun fetch(spec: RequestSpec): HttpResult =
                if (spec.url.contains("/search")) HttpResult(spec.url, spec.url, "", 404) else fixture.fetch(spec)
        }
        val result = repository(discovery, host).check(discovery.url, SourceCheckOptions(cleanup = true)) {}
        assertThat(result.verdict).isEqualTo(io.shenread.core.data.source.SourceCleanupVerdict.USABLE)
        assertThat(
            result.results.first {
                it.stage == SourceStage.SEARCH
            }.failureKind,
        ).isEqualTo("ENDPOINT_UNAVAILABLE")
        assertThat(result.results.first { it.stage == SourceStage.CONTENT }.status).isEqualTo("通过")
        assertThat(result.summary().passed).isTrue()
    }

    @Test fun cleanupTreatsEmptySearchResultsAsReviewAndNoEntryPointAsUnusable() = runBlocking {
        val host = object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec): HttpResult = HttpResult(spec.url, spec.url, "", 200)
        }
        val options = SourceCheckOptions(cleanup = true)
        val review = repository(source, host).check(source.url, options) {}
        assertThat(review.verdict).isEqualTo(io.shenread.core.data.source.SourceCleanupVerdict.REVIEW)
        val unconfigured = source.copy(searchUrl = null)
        val invalid = repository(unconfigured, host).check(unconfigured.url, options) {}
        assertThat(invalid.verdict).isEqualTo(io.shenread.core.data.source.SourceCleanupVerdict.UNUSABLE)
    }

    @Test fun interactiveDiscoveryWithoutALinkIsPendingAndDoesNotMarkDependentStagesAsBroken() = runBlocking {
        val interactive = source.copy(exploreUrl = """@js:JSON.stringify([{title:'筛选',type:'select',chars:['默认']}])""")
        val host = FixtureHost()
        val checked = repository(interactive, host).check(
            interactive.url,
            SourceCheckOptions(
                stages = setOf(SourceStage.EXPLORE, SourceStage.INFO, SourceStage.TOC, SourceStage.CONTENT),
            ),
        ) {}
        assertThat(checked.results.map { it.status }).containsExactly("待交互", "待交互", "待交互", "待交互")
        assertThat(checked.summary().passed).isFalse()
        assertThat(checked.summary().inconclusive).isTrue()
        assertThat(host.requested).isEmpty()
    }

    @Test fun contentCheckSkipsVolumeHeadingsAndPrefersAFreeChapter() = runBlocking {
        val host = FixtureHost()
        val contextual = source.copy(
            ruleContent = BookSource.ContentRule(
                content = "@js:if(!book || String(chapter.title) !== '免费章节' || Number(book.totalChapterCount) !== 3) " +
                    "throw new Error('缺少图书章节上下文'); '可阅读正文'",
            ),
        )
        val checked = repository(contextual, host).check(
            source.url,
            SourceCheckOptions(
                bookUrl = "https://check.test/book",
                stages = setOf(SourceStage.TOC, SourceStage.CONTENT),
            ),
        ) {}
        assertThat(checked.results.map { it.status }).containsExactly("通过", "通过")
        assertThat(host.requested).contains("https://check.test/free")
        assertThat(host.requested).doesNotContain("https://check.test/volume")
        assertThat(host.requested).doesNotContain("https://check.test/paid")
    }

    @Test fun summaryDoesNotClaimAnEmptyOrPartialFailedCheckIsUsable() {
        val empty = SourceCheckResult(source.url, source.name, emptyList()).summary()
        assertThat(empty.passed).isFalse()
        val failed = SourceCheckResult(
            source.url,
            source.name,
            listOf(
                SourceStageResult(SourceStage.SEARCH, "通过", "找到书", 10),
                SourceStageResult(SourceStage.CONTENT, "失败", "无正文", 20),
            ),
            checkedAt = 42,
        ).summary()
        assertThat(failed.passed).isFalse()
        assertThat(failed.elapsedMs).isEqualTo(30)
        assertThat(failed.checkedAt).isEqualTo(42)
        assertThat(failed.message).isEqualTo("正文失败")
    }

    @Test fun draftDebugExecutesUnsavedRulesWithoutReplacingTheSavedSource() = runBlocking {
        val host = FixtureHost()
        val repository = repository(source, host)
        val draft = """{
            "bookSourceUrl":"https://check.test","bookSourceName":"草稿源","searchUrl":"/search?q={{key}}",
            "ruleSearch":{"bookList":"class.book","name":"@js:'草稿结果'","bookUrl":"tag.a@href"}
        }"""
        val unsaved = repository.debugDraft(draft, SourceStage.SEARCH, "测试", "", "", 3)
        assertThat(unsaved.output).contains("草稿结果")
        assertThat(unsaved.logs.any { it.contains("HTTP 200") }).isTrue()
        val saved = repository.debug(source.url, SourceStage.SEARCH, "测试", "", "", 3)
        assertThat(saved.output).contains("测试书")
        assertThat(saved.output).doesNotContain("草稿结果")
    }

    @Test fun webContentDebugKeepsItsRenderedResponseAndRequestTrace() = runBlocking {
        val fixture = FixtureHost()
        val host = object : HostServices by fixture {
            override suspend fun fetchWebContent(spec: RequestSpec, script: String?, sourceRegex: String?): HttpResult =
                fixture.fetch(spec)
        }
        val rendered = source.copy(ruleContent = source.ruleContent!!.copy(webJs = "document.body.innerHTML"))
        val result = repository(rendered, host).debug(
            rendered.url,
            SourceStage.CONTENT,
            "https://check.test/free",
            "",
            "",
            3,
        )
        assertThat(result.output).contains("可阅读正文")
        assertThat(result.response).contains("id='content'")
        assertThat(result.logs.any { it.startsWith("WebView GET") }).isTrue()
    }

    @Test fun editingRulesInvalidatesCheckButReorderingFieldsAndChangingGroupsDoesNot() {
        val original = source.copy(
            rawJson = """{
            "bookSourceUrl":"https://check.test","bookSourceName":"原名","bookSourceGroup":"原组",
            "ruleContent":{"content":"id.content@text"},"header":"{\"token\":\"old\"}"
        }""",
        )
        val reorganized = original.copy(
            rawJson = """{
            "header":"{\"token\":\"old\"}","ruleContent":{"content":"id.content@text"},
            "bookSourceGroup":"新组","bookSourceName":"新名","bookSourceUrl":"https://check.test"
        }""",
        )
        val checked = SourceCheckResult(
            original.url,
            original.name,
            listOf(SourceStageResult(SourceStage.CONTENT, "通过", "正文", 1)),
            sourceFingerprint = sourceCheckFingerprint(original),
        ).summary()
        assertThat(checked.isCurrent(reorganized)).isTrue()
        val changedRule = original.copy(rawJson = original.rawJson!!.replace("id.content", "id.other"))
        assertThat(checked.isCurrent(changedRule)).isFalse()
        assertThat(checked.isCurrent(original.copy(rawJson = original.rawJson!!.replace("old", "new")))).isFalse()
        assertThat(checked.copy(sourceFingerprint = null).isCurrent(original)).isFalse()
    }
}

