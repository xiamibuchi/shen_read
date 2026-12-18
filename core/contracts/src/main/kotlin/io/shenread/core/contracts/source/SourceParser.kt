package io.shenread.core.contracts.source

import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.ExploreKind
import io.shenread.core.model.source.ExploreKinds
import io.shenread.core.model.source.SearchResult
import io.shenread.core.model.source.TocChapter

/**
 * 用书源规则解析站点内容。
 *
 * 这是数据层与规则引擎的唯一交界：引擎只认字符串规则，
 * 本类负责「取响应 → 套规则 → 转成领域模型」。
 *
 * 契约独立于引擎和数据实现，领域层无需依赖 HTTP、数据库或 Rhino。
 */
interface SourceParser {
    /** Explicit user action only. A true result means the source reported successful purchase/unlock. */
    suspend fun payAction(
        source: BookSource,
        book: io.shenread.core.model.book.Book,
        chapter: io.shenread.core.model.book.BookChapter,
    ): Boolean = false

    suspend fun sourceEvent(
        source: BookSource,
        event: String,
        book: io.shenread.core.model.book.Book? = null,
        chapter: io.shenread.core.model.book.BookChapter? = null,
        result: String? = null,
    ): Boolean = false

    suspend fun exploreFilters(source: BookSource, url: String): ExploreKinds = ExploreKinds()

    /** Parse a detail URL without needing a keyword or search-list rules. */
    suspend fun bookInfo(source: BookSource, url: String): SearchResult? = null

    suspend fun search(source: BookSource, keyword: String, page: Int = 1): List<SearchResult>

    /**
     * 静态检查用的标题／地址摘要：JSON 或 `名称::地址`（`&&`／换行分隔）。
     * 动态脚本返回空；界面和书源检查必须使用 [exploreKinds]，才能保留布局和控件。
     */
    fun exploreGroups(source: BookSource): List<Pair<String, String>> = emptyList()

    /** Full discovery definitions, including dynamic categories, headers, styles and controls. */
    suspend fun exploreKinds(source: BookSource, refresh: Boolean = false): ExploreKinds =
        ExploreKinds(exploreGroups(source).map { (title, url) -> ExploreKind(title, url) })

    /** Store a control value and execute its action in the source's discovery context. */
    suspend fun exploreAction(
        source: BookSource,
        kind: ExploreKind,
        value: String? = null,
        values: Map<String, String> = emptyMap(),
    ): ExploreKinds = exploreKinds(source)

    suspend fun storeExploreValues(source: BookSource, values: Map<String, String>) = Unit

    /** 抓一个发现页；未声明发现列表规则时，按 Legado 语义回退到搜索规则。 */
    suspend fun explore(source: BookSource, groupUrl: String, page: Int = 1): List<SearchResult> = emptyList()

    /**
     * 取目录页 URL。
     *
     * 很多站的详情页（`bookUrl`）只有简介，章节目录在另一个页面，
     * 需要先套 `ruleBookInfo.tocUrl` 拿到链接。返回 null 表示目录就在详情页。
     *
     * 默认 null：大多数书源的目录就在详情页，没有独立目录页。
     */
    suspend fun tocPageUrl(source: BookSource, bookUrl: String): String? = null

    suspend fun toc(source: BookSource, bookUrl: String): List<TocChapter>

    suspend fun toc(source: BookSource, bookUrl: String, book: io.shenread.core.model.book.Book): List<TocChapter> =
        toc(source, bookUrl)

    suspend fun content(source: BookSource, chapterUrl: String): String?

    /** Typed content for readers and caches; the string API remains for source probes. */
    suspend fun contentBody(source: BookSource, chapterUrl: String): io.shenread.core.model.book.ChapterBody? =
        content(source, chapterUrl)?.let {
            io.shenread.core.model.book.ChapterBody.Text(it)
        }

    suspend fun contentWithContext(
        source: BookSource,
        chapterUrl: String,
        book: io.shenread.core.model.book.Book,
        chapter: io.shenread.core.model.book.BookChapter,
    ): ParsedSourceContent = ParsedSourceContent(contentBody(source, chapterUrl))
}

data class ParsedSourceContent(val body: io.shenread.core.model.book.ChapterBody?, val title: String? = null)
