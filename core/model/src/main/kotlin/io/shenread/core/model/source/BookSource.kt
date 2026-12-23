package io.shenread.core.model.source

import io.shenread.core.model.book.BookType

/**
 * 书源。
 *
 * ## 关于 [rawJson]
 *
 * 书源 JSON 有 20+ 个字段。**拆成 Kotlin 属性一定会漏** ——
 * 之前就漏过 `ruleBookInfo` / `exploreUrl` / `loginUrl` 等 13 个，
 * 后果是导入后详情页与发现页直接失效，而且不报错。
 *
 * 因此约定：**原始 JSON 逐字保存**（[rawJson]），导入/导出都走它；
 * 下面的结构化字段只是「当前代码要用到的部分」的视图，不作为唯一真相。
 *
 * 新增字段时：加到结构化字段里方便使用，但**不要**因此去掉 rawJson。
 */
data class BookSource(
    val url: String,
    val name: String,
    /**
     * 登录页地址。有值时源管理页显示「登录」入口。
     *
     * 为空表示该书源不需要登录（绝大多数源都是这样）。
     */
    val loginUrl: String? = null,
    /** 登录表单声明（`loginUi`），JSON。为空表示需要走 WebView 手动登录。 */
    val loginUi: String? = null,
    /** 书源级请求头，JSON 字符串。 */
    val header: String? = null,
    /** 搜索 URL 规则，含 `{{key}}` / `{{page}}` 占位与 `,{json}` 选项。 */
    val searchUrl: String? = null,
    /** 发现页 URL 规则。 */
    val exploreUrl: String? = null,
    val ruleSearch: SearchRule? = null,
    val ruleBookInfo: BookInfoRule? = null,
    val ruleExplore: ExploreRule? = null,
    val ruleToc: TocRule? = null,
    val ruleContent: ContentRule? = null,
    /** 源级共享 JS 库：在每条规则求值前注入，脚本可直接调用其中函数。 */
    val jsLib: String? = null,
    /** 是否启用；禁用的源不参与搜索与发现。 */
    val enabled: Boolean = true,
    /** 限速，形如 `500ms` / `1s` / `2/3s`；空表示不限。 */
    val concurrentRate: String? = null,
    /** Identifies supported detail URLs and searches redirected to book detail pages. */
    val bookUrlPattern: String? = null,
    /** 是否使用 Cookie（少数源必须关掉）。 */
    val enabledCookieJar: Boolean = true,

    /**
     * 登录检测 / 响应后处理 JS，每次拿到响应后执行，`result` 是响应对象。
     *
     * 常见用法是 `cookie.removeCookie(url)` 清掉站点塞的限流 Cookie，
     * 或检查是否被踢下线。脚本抛异常不影响主流程，正文照常返回。
     */
    val loginCheckJs: String? = null,
    /** 书源类型：0 文本 / 1 音频 / 2 图片(漫画) / 3 文件 / 4 视频。 */
    val type: Int = 0,
    /** 原始书源 JSON；导出与「字段保真」以它为准。 */
    val rawJson: String? = null,
    val exploreScreen: String? = null,
    val eventListener: Boolean = false,
    val customButton: Boolean = false,
    /** JS applied to downloaded cover bytes before bitmap decoding. */
    val coverDecodeJs: String? = null,
    /** 本地 source 变量初值，供 source.getVariable() 使用。 */
    val variable: String? = null,
    /** Source-specific discovery switch, independent of the source's search switch. */
    val enabledExplore: Boolean = true,
    val group: String? = null,
    val customOrder: Int = 0,
    val lastUpdateTime: Long = 0,
    val respondTime: Long = 180000,
    val weight: Int = 0,
    val ruleReview: ReviewRule? = null,
    /** Local definition version for management rows that do not load the rule document. */
    val localRevision: Long? = null,
) {
    /** Preserves Sigma's review extension schema, including fields upstream marks as future actions. */
    data class ReviewRule(
        val reviewUrl: String? = null,
        val avatarRule: String? = null,
        val contentRule: String? = null,
        val postTimeRule: String? = null,
        val reviewQuoteUrl: String? = null,
        val voteUpUrl: String? = null,
        val voteDownUrl: String? = null,
        val postReviewUrl: String? = null,
        val postQuoteUrl: String? = null,
        val deleteUrl: String? = null,
    )

    /** Legacy names used by source scripts. */
    val bookSourceUrl: String get() = url
    val bookSourceName: String get() = name
    fun getKey(): String = url

    data class SearchRule(
        val bookList: String? = null,
        val name: String? = null,
        val author: String? = null,
        val bookUrl: String? = null,
        val coverUrl: String? = null,
        val intro: String? = null,
        val kind: String? = null,
        val lastChapter: String? = null,
        val wordCount: String? = null,
        val checkKeyWord: String? = null,
        val bookType: String? = null,
    )

    data class BookInfoRule(
        val name: String? = null,
        val author: String? = null,
        val coverUrl: String? = null,
        val intro: String? = null,
        val kind: String? = null,
        val lastChapter: String? = null,
        /** 目录页 URL；为空表示目录就在详情页。 */
        val tocUrl: String? = null,
        val wordCount: String? = null,
        val downloadUrls: String? = null,
        val init: String? = null,
        val bookType: String? = null,
    )

    /** 发现页规则。条目结构与搜索一致，但列表来自 `exploreUrl` 而不是关键词。 */
    data class ExploreRule(
        val bookList: String? = null,
        val name: String? = null,
        val author: String? = null,
        val bookUrl: String? = null,
        val coverUrl: String? = null,
        val intro: String? = null,
        val kind: String? = null,
        val lastChapter: String? = null,
        val wordCount: String? = null,
        val bookType: String? = null,
    )

    data class TocRule(
        val chapterList: String? = null,
        val chapterName: String? = null,
        val chapterUrl: String? = null,
        /** 目录下一页 URL。 */
        val nextTocUrl: String? = null,
        val preUpdateJs: String? = null,
        val formatJs: String? = null,
        val isVolume: String? = null,
        val isVip: String? = null,
        val isPay: String? = null,
        val updateTime: String? = null,
    )

    data class ContentRule(
        val content: String? = null,
        /** 正文下一页规则；为空表示单页。 */
        val nextContentUrl: String? = null,
        val subContent: String? = null,
        val imageDecode: String? = null,
        val replaceRegex: String? = null,
        val title: String? = null,
        val webJs: String? = null,
        val sourceRegex: String? = null,
        val callBackJs: String? = null,
        val payAction: String? = null,
    )
}

/** 搜索到的一本书（尚未入库）。 */
data class SearchResult(
    val name: String,
    val author: String,
    val bookUrl: String,
    val coverUrl: String? = null,
    val intro: String? = null,
    val tocUrl: String? = null,
    val kind: String? = null,
    val wordCount: String? = null,
    val lastChapter: String? = null,
    val type: BookType? = null,
) {
    fun effectiveType(sourceType: Int): BookType = type ?: BookType.fromSource(sourceType)
}

/** 目录里的一章（尚未入库）。 */
data class TocChapter(
    val title: String,
    val url: String,
    val isVolume: Boolean = false,
    val isVip: Boolean = false,
    val isPay: Boolean = false,
    val updateTime: String? = null,
)
