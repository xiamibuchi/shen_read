package io.shenread.core.data.source

import com.google.gson.JsonParser
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.source.ParsedSourceContent
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.data.repository.SourceSessionRepository
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookType
import io.shenread.core.model.book.ChapterBody
import io.shenread.core.model.book.rawValue
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.ExploreKind
import io.shenread.core.model.source.ExploreKinds
import io.shenread.core.model.source.SearchResult
import io.shenread.core.model.source.TocChapter
import io.shenread.engine.SourceEngine
import io.shenread.engine.js.HostServices
import io.shenread.engine.js.JsResponse
import io.shenread.engine.js.JsRuntime
import io.shenread.engine.url.RequestSpec
import io.shenread.engine.url.UrlResolver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [SourceParser] 的规则引擎实现。
 *
 * 流程严格按书源的既有语义：
 * 1. `searchUrl` 规则 → [UrlResolver] 产出请求 → 取响应
 * 2. 用 `ruleSearch.bookList` 选中列表节点
 * 3. 在**每个节点**上分别套 `name` / `author` / `bookUrl` 子规则
 *
 * 第 3 步是关键：子规则必须作用于列表项而不是整页。
 * 拿整页套 `ruleSearch.name` 会取到页面上第一个匹配，
 * 导致所有搜索结果变成同一本书 —— 书源解析最常见的错误。
 */
@Singleton
class RuleSourceParser @Inject constructor(
    private val host: HostServices,
    private val rateLimiter: SourceRateLimiter = SourceRateLimiter(),
    /**
     * 网络请求必须切到 IO。
     *
     * 这里主动 withContext 而不是依赖调用方：OkHttp 的 `execute()` 是阻塞的，
     * 一旦调用方忘了切线程（`viewModelScope.launch` 默认是 Main），
     * 抛出的 `NetworkOnMainThreadException` **message 为 null**，
     * 最终表现为「页面永远空白且没有任何错误提示」——发现页就踩过这个坑。
     */
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** 排版设置；为 null 时（探针/单测）按默认值处理。 */
    private val readerSettings: io.shenread.core.datastore.ReaderSettingsStore? = null,
    private val sessions: SourceSessionRepository? = null,
) : SourceParser {
    /** 调试器构建独立解析器实例时开启，不修改共享解析器。 */
    var strictJs: Boolean = false

    private val discovery by lazy { ExploreSourceRules(host, sessions, rateLimiter, ioDispatcher) }
    private val bookVariables = BookRuleVariables(sessions)

    override suspend fun payAction(source: BookSource, book: Book, chapter: BookChapter): Boolean =
        withContext(ioDispatcher) {
            val action = requireNotNull(source.ruleContent?.payAction?.takeIf(String::isNotBlank)) { "书源没有配置购买操作" }
            val url = requireNotNull(chapter.url) { "当前章节没有地址" }
            val context =
                ScriptChapter(
                    chapter.title,
                    url,
                    book.bookUrl,
                    chapter.index,
                    chapter.isVolume,
                    chapter.isVip,
                    chapter.isPay,
                )
            kotlinx.coroutines.withTimeout(CALLBACK_TIMEOUT_MS) {
                val engine = newEngine(source, book, context).setContent("", url)
                val value = if (action.startsWith("http://") || action.startsWith("https://")) {
                    UrlResolver(engine, url, source.cookieTag).resolve(action).url
                } else {
                    engine.evaluateJs(SourceScriptSupport.script(action), null)?.toString().orEmpty()
                }
                val target = value.toHttpUrlOrNull()
                if (target != null) {
                    host.openBrowser(target.toString(), "章节购买", html = null, cookieTag = source.cookieTag)
                    false
                } else {
                    value.equals("true", true) || value == "1"
                }
            }
        }

    override suspend fun sourceEvent(
        source: BookSource,
        event: String,
        book: Book?,
        chapter: BookChapter?,
        result: String?,
    ): Boolean = withContext(ioDispatcher) {
        if (!source.eventListener) return@withContext false
        val script = source.ruleContent?.callBackJs?.takeIf(String::isNotBlank) ?: return@withContext false
        kotlinx.coroutines.withTimeout(CALLBACK_TIMEOUT_MS) {
            val runtime = JsRuntime(host, true, kotlinx.coroutines.currentCoroutineContext())
            runtime.bind(
                source = SourceScriptSupport.source(source, sessions),
                book = book,
                chapter = chapter,
                baseUrl = source.url,
                cookieTag = source.cookieTag,
            )
            runtime.bindEvent(event)
            SourceScriptSupport.library(source, host, runtime)
            val value = runtime.evalJsOrThrow(SourceScriptSupport.script(script), result)
            value?.toString()?.lowercase() in setOf("true", "1", "yes")
        }
    }

    override suspend fun exploreFilters(source: BookSource, url: String): ExploreKinds = discovery.filters(source, url)

    override suspend fun search(source: BookSource, keyword: String, page: Int): List<SearchResult> {
        val searchUrl = source.searchUrl ?: return emptyList()

        val engine = newEngine(source, emptyBook(source, source.url), searchKey = keyword, page = page)
        val resolved = searchUrl
            .replace("\"searchKey\"", com.google.gson.Gson().toJson(keyword))
            .replace("\"{{key}}\"", com.google.gson.Gson().toJson(keyword))
            .replace("{{key}}", keyword)
            .replace("{{page}}", page.toString())
        val spec = UrlResolver(
            engine,
            baseUrl = source.url,
            cookieTag = source.cookieTag,
        ).resolve(resolved, page = page)
        val response = fetchResponse(source, engine, spec)
        check(response.isSuccessful) { "搜索请求失败：HTTP ${response.statusCode}${response.error?.let { "：$it" }.orEmpty()}" }
        val html = response.body ?: return emptyList()
        val finalUrl = response.finalUrl.ifBlank { spec.url }
        engine.setContent(html, finalUrl)
        val pattern = source.bookUrlPattern?.trim()?.takeUnless { it.equals("NONE", true) || it.isBlank() }
        val directDetail = pattern != null && runCatching { Regex(pattern).matches(finalUrl) }.getOrDefault(false)
        val rule = source.ruleSearch
        val elements = if (directDetail) emptyList() else rule?.bookList?.let { engine.getElementList(it) }.orEmpty()
        return when {
            directDetail -> listOfNotNull(parseBookInfo(source, engine, finalUrl, html))

            elements.isEmpty() && pattern == null && !source.bookUrlPattern?.trim().equals("NONE", true) ->
                listOfNotNull(parseBookInfo(source, engine, finalUrl, html))

            rule != null -> elements.mapNotNull { item ->
                engine.withVariableScope {
                    val itemEngine = engine.fork(item, finalUrl)
                    val name = itemEngine.getString(rule.name)?.trim().orEmpty()
                    val bookUrl = itemEngine.getString(rule.bookUrl)?.trim().orEmpty()
                    if (name.isEmpty() || bookUrl.isEmpty()) return@withVariableScope null
                    val url = absUrl(finalUrl, bookUrl)

                    SearchResult(
                        name = name,
                        author = itemEngine.getString(rule.author)?.trim().orEmpty(),
                        bookUrl = url,
                        intro = itemEngine.getString(rule.intro).trim().takeIf { it.isNotEmpty() },
                        kind = itemEngine.getString(rule.kind).trim().takeIf { it.isNotEmpty() },
                        lastChapter = itemEngine.getString(rule.lastChapter).trim().takeIf { it.isNotEmpty() },
                        wordCount = itemEngine.getString(rule.wordCount).trim().takeIf { it.isNotEmpty() },
                        coverUrl = itemEngine.getString(rule.coverUrl)
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                            ?.let { absUrl(finalUrl, it) },
                    ).let {
                        it.copy(type = SourceItemType.resolve(itemEngine.getString(rule.bookType), it.kind, url))
                    }.also { bookVariables.save(source, it.bookUrl, itemEngine.snapshotVariables()) }
                }
            }.distinctBy { it.bookUrl }

            else -> emptyList()
        }
    }

    override suspend fun bookInfo(source: BookSource, url: String): SearchResult? {
        val engine = newEngine(source, emptyBook(source, url))
        val spec = UrlResolver(engine, baseUrl = source.url, cookieTag = source.cookieTag).resolve(url)
        val response = fetchResponse(source, engine, spec)
        check(response.isSuccessful) { "详情请求失败：HTTP ${response.statusCode}${response.error?.let { "：$it" }.orEmpty()}" }
        val html = response.body ?: return null
        val finalUrl = response.finalUrl.ifBlank { spec.url }
        engine.setContent(html, finalUrl)
        return parseBookInfo(source, engine, finalUrl, html)
    }

    private fun parseBookInfo(source: BookSource, engine: SourceEngine, url: String, html: String = ""): SearchResult? {
        val rule = source.ruleBookInfo ?: return null
        rule.init?.takeIf(String::isNotBlank)?.let { engine.setContent(engine.getElement(it), url) }
        val name = engine.getString(rule.name).trim().takeIf { it.isNotEmpty() } ?: return null
        return SearchResult(
            name = name,
            author = engine.getString(rule.author).trim(),
            bookUrl = url,
            coverUrl = engine.getString(rule.coverUrl).trim().takeIf { it.isNotEmpty() }?.let { absUrl(url, it) },
            intro = engine.getString(rule.intro).trim().takeIf { it.isNotEmpty() },
            tocUrl = engine.getString(rule.tocUrl).trim().takeIf { it.isNotEmpty() }?.let { absUrl(url, it) },
            kind = engine.getString(rule.kind).trim().takeIf { it.isNotEmpty() },
            wordCount = engine.getString(rule.wordCount).trim().takeIf { it.isNotEmpty() },
            lastChapter = engine.getString(rule.lastChapter).trim().takeIf { it.isNotEmpty() },
        ).let {
            it.copy(
                type = SourceItemType.resolve(
                    engine.getString(rule.bookType),
                    it.kind,
                    url,
                    SourceItemType.openGraphValue(html),
                ),
            )
        }
    }

    /** Static inspection only. UI and diagnostics use the suspending full-definition API below. */
    override fun exploreGroups(source: BookSource): List<Pair<String, String>> {
        val raw = source.exploreUrl?.trim().orEmpty()
        if (raw.isBlank() || raw.startsWith("@js:", true) || raw.startsWith("<js>", true)) return emptyList()
        return runCatching { ExploreRuleCodec.decode(raw).filter { it.isLink }.map { it.title to it.url.orEmpty() } }
            .getOrDefault(emptyList())
    }

    override suspend fun exploreKinds(source: BookSource, refresh: Boolean): ExploreKinds =
        discovery.kinds(source, refresh)

    override suspend fun exploreAction(
        source: BookSource,
        kind: ExploreKind,
        value: String?,
        values: Map<String, String>,
    ): ExploreKinds = discovery.action(source, kind, value, values)

    override suspend fun storeExploreValues(source: BookSource, values: Map<String, String>) =
        discovery.storeValues(source, values)

    override suspend fun explore(source: BookSource, groupUrl: String, page: Int): List<SearchResult> =
        withContext(ioDispatcher) {
            val rule = source.ruleExplore?.takeIf { !it.bookList.isNullOrBlank() }
                ?: source.ruleSearch?.let { search ->
                    BookSource.ExploreRule(
                        search.bookList,
                        search.name,
                        search.author,
                        search.bookUrl,
                        search.coverUrl,
                        search.intro,
                        search.kind,
                        search.lastChapter,
                        search.wordCount,
                        search.bookType,
                    )
                } ?: return@withContext emptyList()
            val listRule = rule.bookList?.takeIf { it.isNotBlank() } ?: return@withContext emptyList()

            val engine = discovery.engine(source, page, strictJs)
            val resolver = UrlResolver(engine, baseUrl = source.url, cookieTag = source.cookieTag)
            val initialSpec = resolver.resolve(groupUrl, page = page)

            suspend fun load(spec: RequestSpec) = exploreAttempt {
                val response = fetchResponse(source, engine, spec)
                parseExploreResponse(source, engine, rule, listRule, spec, response)
            }

            val initial = load(initialSpec)
            initial.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return@withContext it }

            val variables = sessions?.variables(source.url).orEmpty()
            val routes = (1..8).mapNotNull { variables["om_s$it"]?.trim()?.takeIf(String::isNotBlank) }
                .distinct()
            suspend fun tryRoute(route: String): List<SearchResult>? {
                val probeUrl = replaceExploreRoute(source.url, route)
                val probeSpec = resolver.resolve(probeUrl, page = 1)
                val probeResponse =
                    exploreAttempt { fetchResponse(source, engine, probeSpec) }.getOrNull() ?: return null
                if (!isUsableRouteProbe(probeResponse)) return null

                val previousLine = variables["om_line"]
                sessions?.putVariable(source.url, "om_line", route.trimEnd('/'))
                val candidateUrl = replaceExploreRoute(groupUrl, route)
                val candidateSpec = resolver.resolve(candidateUrl, page = page)
                val candidate = load(candidateSpec).getOrNull()
                if (!candidate.isNullOrEmpty()) return candidate
                sessions?.putVariable(source.url, "om_line", previousLine.orEmpty())
                return null
            }

            for (route in routes) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                tryRoute(route)?.let { return@withContext it }
            }
            initial.getOrThrow()
        }

    private suspend fun parseExploreResponse(
        source: BookSource,
        engine: SourceEngine,
        rule: BookSource.ExploreRule,
        listRule: String,
        spec: RequestSpec,
        response: io.shenread.engine.url.HttpResult,
    ): List<SearchResult> {
        val reverse = listRule.startsWith("-")
        checkDownloadResponse(response.statusCode, response.headers, response.error)
        val html = response.body ?: return emptyList()
        val finalUrl = response.finalUrl.ifBlank { spec.url }
        engine.setContent(html, finalUrl)
        val rawItems = engine.getElementList(listRule.removePrefix("-").removePrefix("+"))
        if (rawItems.isEmpty() && source.bookUrlPattern.isNullOrBlank()) {
            return listOfNotNull(parseBookInfo(source, engine, finalUrl, html))
        }
        return rawItems.mapNotNull { item ->
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            engine.withVariableScope {
                val itemEngine = engine.fork(item, finalUrl)
                val name = itemEngine.getString(rule.name)?.trim().orEmpty()
                if (name.isEmpty()) return@withVariableScope null
                val bookUrl = itemEngine.getString(rule.bookUrl)?.trim().orEmpty()
                if (bookUrl.isEmpty()) return@withVariableScope null
                val url = absUrl(finalUrl, bookUrl)
                SearchResult(
                    name = name,
                    author = itemEngine.getString(rule.author)?.trim().orEmpty(),
                    bookUrl = url,
                    intro = itemEngine.getString(rule.intro).trim().takeIf { it.isNotEmpty() },
                    kind = itemEngine.getString(rule.kind).trim().takeIf { it.isNotEmpty() },
                    lastChapter = itemEngine.getString(rule.lastChapter).trim().takeIf { it.isNotEmpty() },
                    wordCount = itemEngine.getString(rule.wordCount).trim().takeIf { it.isNotEmpty() },
                    coverUrl = itemEngine.getString(rule.coverUrl)
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { absUrl(finalUrl, it) },
                ).let {
                    it.copy(type = SourceItemType.resolve(itemEngine.getString(rule.bookType), it.kind, url))
                }.also { bookVariables.save(source, it.bookUrl, itemEngine.snapshotVariables()) }
            }
        }.distinctBy { it.bookUrl }.let { if (reverse) it.reversed() else it }
    }

    // Legacy source evaluation can throw both script exceptions and interpreter errors.
    @Suppress("TooGenericExceptionCaught")
    private inline fun <T> exploreAttempt(action: () -> T): Result<T> = try {
        Result.success(action())
    } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
    } catch (error: Throwable) {
        Result.failure(error)
    }

    private fun replaceExploreRoute(url: String, route: String): String {
        val current = url.toHttpUrlOrNull() ?: return url
        val target = route.trimEnd('/').toHttpUrlOrNull() ?: return url
        return target.newBuilder()
            .encodedPath(current.encodedPath)
            .encodedQuery(current.encodedQuery)
            .encodedFragment(current.encodedFragment)
            .build()
            .toString()
    }

    private val exploreProbeSuccessCodes = 200..399

    private fun isUsableRouteProbe(response: io.shenread.engine.url.HttpResult): Boolean {
        if (response.statusCode !in exploreProbeSuccessCodes) return false
        val body = response.body?.trim().orEmpty()
        if (body.isEmpty()) return false
        val lower = body.lowercase()
        return listOf("系统安全验证", "verify_check", "captcha", "access denied", "bot verification")
            .none(lower::contains)
    }

    /**
     * 从详情页取目录页链接。
     *
     * 不实现这一步的后果：`ruleBookInfo.tocUrl` 形同虚设，
     * 所有「目录在独立页面」的书源都只能拿到 0 章。
     * 真实站点探活里 17K / 飞卢 都属于这一类。
     */
    override suspend fun tocPageUrl(source: BookSource, bookUrl: String): String? {
        if (SourceItemType.fromMediaUrl(bookUrl) != null) return null
        val rule = source.ruleBookInfo?.tocUrl?.takeIf { it.isNotBlank() } ?: return null
        val engine = newEngine(source, emptyBook(source, bookUrl))
        val spec = UrlResolver(engine, baseUrl = source.url, cookieTag = source.cookieTag).resolve(bookUrl)
        val response = fetchResponse(source, engine, spec)
        checkDownloadResponse(response.statusCode, response.headers, response.error)
        val html = response.body ?: return null
        val baseUrl = response.finalUrl.ifBlank { bookUrl }

        engine.setContent(html, baseUrl)
        source.ruleBookInfo?.init?.takeIf(String::isNotBlank)?.let { engine.setContent(engine.getElement(it), baseUrl) }
        val link = engine.getString(rule).trim()
        return link.takeIf { it.isNotEmpty() }?.let { absUrl(baseUrl, it) }
    }

    /**
     * 取目录，跟随 `nextTocUrl` 翻页。
     *
     * 长书常常把目录拆成多页（只列最近 100 章这种），不翻页就只能拿到第一页。
     * 翻页必须有 visited 去重 + 页数上限：规则写得不好时 `nextTocUrl`
     * 会一直返回当前页，没有防线就是无限循环。
     */
    override suspend fun toc(source: BookSource, bookUrl: String): List<TocChapter> = parseToc(source, bookUrl, null)

    override suspend fun toc(source: BookSource, bookUrl: String, book: Book): List<TocChapter> =
        parseToc(source, bookUrl, book)

    private suspend fun parseToc(source: BookSource, bookUrl: String, book: Book?): List<TocChapter> {
        if (book != null && bookUrl == book.sourceBookUrl && SourceItemType.isDirectMedia(bookUrl, book.type)) {
            return listOf(TocChapter(book.name, bookUrl))
        }
        val rule = source.ruleToc ?: return emptyList()
        val nextRule = rule.nextTocUrl?.takeIf { it.isNotBlank() }
        val visited = LinkedHashSet<String>()
        val result = ArrayList<TocChapter>()
        val engine = newEngine(source, book ?: emptyBook(source, bookUrl))
        rule.preUpdateJs?.takeIf(String::isNotBlank)?.let { engine.evaluateJs(it, null) }

        val pending = ArrayDeque<Pair<String, Boolean>>()
        pending.add(bookUrl to true)
        while (pending.isNotEmpty() && visited.size < MAX_PAGES) {
            val (pageUrl, followNext) = pending.removeFirst()
            if (!visited.add(pageUrl)) continue
            val next = appendTocPage(source, engine, rule, nextRule.takeIf { followNext }, pageUrl, visited, result)
            next.forEach { pending.add(it to (next.size == 1)) }
        }
        val ordered = if (rule.chapterList?.startsWith("-") == true) result.reversed() else result
        return ordered.mapIndexed { index, chapter ->
            if (rule.formatJs.isNullOrBlank()) {
                chapter
            } else {
                val context = ScriptChapter(
                    chapter.title,
                    chapter.url,
                    book?.bookUrl ?: bookUrl,
                    index,
                    chapter.isVolume,
                    chapter.isVip,
                    chapter.isPay,
                    chapter.updateTime,
                )
                engine.setChapter(context, chapter.title)
                val title = engine.evaluateJs(
                    "var index = ${index + 1}; if(typeof gInt === 'undefined') var gInt = 0;\n${rule.formatJs}",
                    chapter.title,
                )?.toString()
                chapter.copy(title = title?.takeIf(String::isNotBlank) ?: chapter.title)
            }
        }
    }

    /** 抓一页目录追加到 [out]，返回下一页 URL（没有下一页时返回 null）。 */
    private suspend fun appendTocPage(
        source: BookSource,
        engine: SourceEngine,
        rule: BookSource.TocRule,
        nextRule: String?,
        pageUrl: String,
        visited: Set<String>,
        out: MutableList<TocChapter>,
    ): List<String> {
        val spec = UrlResolver(engine, baseUrl = source.url, cookieTag = source.cookieTag).resolve(pageUrl)
        val response = fetchResponse(source, engine, spec)
        checkDownloadResponse(response.statusCode, response.headers, response.error)
        val html = response.body ?: return emptyList()
        val baseUrl = response.finalUrl.ifBlank { pageUrl }

        engine.setContent(html, baseUrl)
        val listRule = rule.chapterList?.removePrefix("-")?.removePrefix("+") ?: return emptyList()

        engine.getElementList(listRule).forEach { item ->
            engine.withVariableScope {
                val itemEngine = engine.fork(item, baseUrl)
                val context = ScriptChapter("", "", pageUrl, out.size)
                itemEngine.setChapter(context, null)
                val title = itemEngine.getString(rule.chapterName)?.trim().orEmpty()
                context.title = title
                itemEngine.setChapter(context, title)
                val url = itemEngine.getString(rule.chapterUrl)?.trim().orEmpty()
                val volume = itemEngine.getString(rule.isVolume).ruleBoolean()
                val resolved = if (url.isBlank() &&
                    volume
                ) {
                    "volume:${out.size}:$title"
                } else {
                    absUrl(baseUrl, url.ifBlank { baseUrl })
                }
                context.url = resolved
                if (title.isNotEmpty()) {
                    out += TocChapter(
                        title,
                        resolved,
                        volume,
                        itemEngine.getString(rule.isVip).ruleBoolean(),
                        itemEngine.getString(rule.isPay).ruleBoolean(),
                        itemEngine.getString(rule.updateTime).ifBlank {
                            null
                        },
                    )
                }
            }
        }
        return nextRule?.let {
            engine.getStringList(it).map(String::trim).filter(String::isNotEmpty)
                .map { link -> absUrl(baseUrl, link) }.filterNot(visited::contains).distinct()
        }.orEmpty()
    }

    /**
     * 取正文，跟随 `nextContentUrl` 拼接分页。
     *
     * 有些站点把一章拆成多页；不拼接就只能读到第一页的开头。
     */
    override suspend fun content(source: BookSource, chapterUrl: String): String? =
        contentBody(source, chapterUrl)?.rawValue()

    override suspend fun contentBody(source: BookSource, chapterUrl: String): ChapterBody? =
        parseContent(source, chapterUrl, null, null).body

    override suspend fun contentWithContext(
        source: BookSource,
        chapterUrl: String,
        book: Book,
        chapter: BookChapter,
    ): ParsedSourceContent = parseContent(source, chapterUrl, book, chapter)

    private suspend fun parseContent(
        source: BookSource,
        chapterUrl: String,
        book: Book?,
        chapter: BookChapter?,
    ): ParsedSourceContent {
        val type = book?.type ?: BookType.fromSource(source.type)
        val rule = effectiveContentRule(source, type)
        val directMedia = book?.sourceBookUrl == chapterUrl && SourceItemType.isDirectMedia(chapterUrl, type)
        if (directMedia || (rule == null && type in setOf(BookType.AUDIO, BookType.VIDEO))) {
            val engine = newEngine(source, book ?: emptyBook(source, chapterUrl))
            return ParsedSourceContent(mediaBody(source, engine, chapterUrl, video = type == BookType.VIDEO))
        }
        if (rule == null) return ParsedSourceContent(null)
        val nextRule = rule.nextContentUrl?.takeIf { it.isNotBlank() }
        val visited = LinkedHashSet<String>()
        val parts = ArrayList<String>()
        val extras = ArrayList<String>()
        val context = ScriptChapter(chapter?.title.orEmpty(), chapterUrl, book?.bookUrl.orEmpty(), chapter?.index ?: 0)
        val engine = newEngine(source, book ?: emptyBook(source, chapterUrl), context)
        var firstPage: SourceEngine? = null

        var pageUrl: String? = chapterUrl
        while (pageUrl != null && visited.size < MAX_PAGES && visited.add(pageUrl)) {
            pageUrl = appendContentPage(source, engine, rule, nextRule, pageUrl, visited, parts, extras, type)
            if (firstPage == null) firstPage = engine.fork()
        }
        if (parts.isEmpty()) return ParsedSourceContent(null)
        val body = assembleContentBody(source, engine, rule, type, parts, extras)
        val title = rule.title?.takeIf(String::isNotBlank)?.let {
            firstPage?.fork()?.getString(it)?.trim()?.ifBlank { null }
        }
        return ParsedSourceContent(body, title)
    }

    private fun assembleContentBody(
        source: BookSource,
        engine: SourceEngine,
        rule: BookSource.ContentRule,
        type: BookType,
        parts: List<String>,
        extras: List<String>,
    ): ChapterBody = when (type) {
        BookType.TEXT -> {
            val joined = (parts + extras).joinToString(NEWLINE)
            val text =
                rule.replaceRegex?.takeIf(String::isNotBlank)?.let { engine.fork(joined).getString(it) } ?: joined
            ChapterBody.Text(text)
        }

        BookType.IMAGE -> ChapterBody.Images(parts)

        BookType.FILE -> ChapterBody.File(parts.first())

        BookType.AUDIO -> mediaBody(
            source,
            engine,
            parts.first(),
            video = false,
            lyric = extras.joinToString(NEWLINE).ifBlank { null },
        )

        BookType.VIDEO -> mediaBody(
            source,
            engine,
            parts.first(),
            video = true,
            danmaku = extras.joinToString(NEWLINE).ifBlank { null },
        )
    }

    private fun mediaBody(
        source: BookSource,
        engine: SourceEngine,
        value: String,
        video: Boolean = BookType.fromSource(source.type) == BookType.VIDEO,
        lyric: String? = null,
        danmaku: String? = null,
    ): ChapterBody.Media {
        val spec = UrlResolver(engine, engine.baseUrl ?: source.url, source.cookieTag).resolve(value)
        val headers = SourceScriptSupport.headers(source.header) { engine.evaluateJs(it, null) } + spec.headers
        return ChapterBody.Media(
            spec.url,
            video = video,
            lyric = lyric,
            danmaku = danmaku,
            headers = headers,
        )
    }

    private fun effectiveContentRule(source: BookSource, type: BookType): BookSource.ContentRule? =
        source.ruleContent?.takeIf { !it.content.isNullOrBlank() }
            ?: source.ruleBookInfo?.downloadUrls
                ?.takeIf { type == BookType.FILE && it.isNotBlank() }
                ?.let { BookSource.ContentRule(content = it) }

    /** 抓一页正文追加到 [out]，返回下一页 URL。 */
    private suspend fun appendContentPage(
        source: BookSource,
        engine: SourceEngine,
        rule: BookSource.ContentRule,
        nextRule: String?,
        pageUrl: String,
        visited: Set<String>,
        out: MutableList<String>,
        extras: MutableList<String>,
        type: BookType,
    ): String? {
        val spec = UrlResolver(engine, baseUrl = source.url, cookieTag = source.cookieTag).resolve(pageUrl)
        val response = fetchResponse(source, engine, spec, rule)
        checkDownloadResponse(response.statusCode, response.headers, response.error)
        val html = response.body ?: return null
        val baseUrl = response.finalUrl.ifBlank { pageUrl }

        engine.setContent(html, baseUrl)
        if (type != BookType.TEXT) {
            val values = engine.getStringList(rule.content.orEmpty()).flatMap {
                if (it.contains("<img", ignoreCase = true)) listOf(it) else it.lines()
            }
            if (type == BookType.IMAGE) {
                values.forEach { value ->
                    if (value.contains("<img", ignoreCase = true)) {
                        org.jsoup.Jsoup.parse(value, baseUrl).select("img").forEach { img ->
                            val url = img.attr("data-src").ifBlank { img.attr("src") }
                            resolveContentUrl(baseUrl, url, true)?.let(out::add)
                        }
                    } else {
                        resolveContentUrl(baseUrl, value, true)?.let(out::add)
                    }
                }
            } else if (type == BookType.FILE) {
                values.firstNotNullOfOrNull { resolveContentUrl(baseUrl, it, false) }?.let(out::add)
            } else {
                values.firstOrNull {
                    val resolved = UrlResolver(engine, baseUrl, source.cookieTag).resolve(it)
                    resolveContentUrl(baseUrl, resolved.url, false) != null
                }?.let(out::add)
            }
            rule.subContent?.let { engine.getString(it).takeIf(String::isNotBlank)?.let(extras::add) }
            return nextRule?.let { nextPageUrl(engine, it, baseUrl, visited) }
        }
        // 规则取回来的「正文」多半带着 <p>/&nbsp;/注释/广告 div。
        // 不净化的话阅读器里会整章挤成一行，或者满屏 &nbsp;。
        // 净化放在这里而不是渲染层：缓存里存的就应该是干净文本，
        // 否则换主题/字号时还要重新净化一遍。
        val settings = currentReaderSettings()
        io.shenread.core.common.text.HtmlFormatter.format(
            engine.getString(rule.content),
            decodeEntities = settings.decodeHtmlEntities,
            indent = settings.paragraphIndent,
        )
            .takeIf { it.isNotEmpty() }
            ?.let(out::add)
        rule.subContent?.let { engine.getString(it).takeIf(String::isNotBlank)?.let(extras::add) }

        return nextRule?.let { nextPageUrl(engine, it, baseUrl, visited) }
    }

    /** 当前排版设置（探针/单测没有 DataStore 时用默认值）。每次读一章查一次，开销可忽略。 */
    private suspend fun currentReaderSettings(): io.shenread.core.model.settings.ReaderSettings {
        val store = readerSettings ?: return io.shenread.core.model.settings.ReaderSettings()
        return runCatching { store.settings.first() }
            .getOrDefault(io.shenread.core.model.settings.ReaderSettings())
    }

    /** 书源声明不使用 Cookie 时返回 null，避免把上一站的登录态带过去。 */
    private val BookSource.cookieTag: String?
        get() = url.takeIf { enabledCookieJar }

    /** 当前书源的规则引擎；源级 `jsLib` 必须先注入，否则规则里的辅助函数全是 undefined。 */
    private suspend fun newEngine(
        source: BookSource,
        book: Book? = null,
        chapter: ScriptChapter? = null,
        searchKey: String? = null,
        page: Int? = null,
    ): SourceEngine {
        val runtime = JsRuntime(host, strictJs, kotlinx.coroutines.currentCoroutineContext())
        searchKey?.let(runtime::setSearchKey)
        page?.let(runtime::setPage)
        val engine = SourceEngine(
            runtime.also { runtime ->
                val variables = sessions?.variables(source.url).orEmpty()
                variables.forEach(runtime::putVariable)
                book?.bookUrl?.let { bookVariables.read(source, it).forEach(runtime::putVariable) }
                runtime.bind(
                    source = SourceScriptSupport.source(source, sessions),
                    book = book,
                    chapter = chapter,
                    title = chapter?.title,
                    baseUrl = source.url,
                    cookieTag = source.cookieTag,
                )
            },
        )
        SourceScriptSupport.library(source, host, runtime, strictJs)
        return engine
    }

    suspend fun debugRule(source: BookSource, url: String, rule: String, input: String): List<String> {
        val engine = newEngine(source)
        val spec = UrlResolver(engine, baseUrl = source.url, cookieTag = source.cookieTag).resolve(url)
        val content = if (input.isNotBlank()) {
            input
        } else {
            val response = fetchResponse(source, engine, spec)
            check(response.isSuccessful) { "请求失败：HTTP ${response.statusCode} ${response.error.orEmpty()}" }
            response.body.orEmpty()
        }
        engine.setContent(content, spec.url)
        return engine.getStringList(rule)
    }

    /**
     * 发请求并执行 `loginCheckJs`。
     *
     * 书源约定：每次拿到响应后都可以跑一段 JS 做登录检测或清理 Cookie。
     * 普通阅读忽略脚本异常；诊断的严格模式保留异常以定位登录检测问题。
     */
    private suspend fun fetchResponse(
        source: BookSource,
        engine: SourceEngine,
        spec: RequestSpec,
        contentRule: BookSource.ContentRule? = null,
    ): io.shenread.engine.url.HttpResult {
        engine.setRequest(spec)
        rateLimiter.acquire(source.url, source.concurrentRate)
        val headers = SourceScriptSupport.headers(source.header) { engine.evaluateJs(it, null) } +
            SourceScriptSupport.headers(SourceScriptSupport.source(source, sessions).getLoginHeader()) {
                engine.evaluateJs(it, null)
            }
        val result = withContext(ioDispatcher) {
            val request = spec.copy(headers = headers + spec.headers)
            if (request.responseAsHex ||
                (!request.useWebView && contentRule?.webJs.isNullOrBlank() && contentRule?.sourceRegex.isNullOrBlank())
            ) {
                host.fetch(request)
            } else {
                host.fetchWebContent(
                    request,
                    contentWebScript(contentRule),
                    contentRule?.sourceRegex,
                )
            }
        }
        val checked = source.loginCheckJs?.takeIf { it.isNotBlank() }?.let { js ->
            engine.evaluateJs(
                SourceScriptSupport.script(js),
                JsResponse(
                    body = result.body,
                    statusCode = result.statusCode,
                    url = result.url,
                    finalUrl = result.finalUrl,
                    headerMap = result.headers,
                    cookieValue = host.getCookie(source.url, result.finalUrl),
                    error = result.error,
                    responseBytes = result.responseBytes,
                    requestSpec = result.request ?: spec,
                ),
            )
        }
        return when (checked) {
            is String -> result.copy(body = checked)
            is io.shenread.engine.url.HttpResult -> checked
            is JsResponse -> checked.toHttpResult()
            else -> result
        }
    }

    private fun contentWebScript(rule: BookSource.ContentRule?): String =
        rule?.webJs?.takeIf(String::isNotBlank) ?: when (rule?.content?.trim()) {
            "audio@src", "video@src" -> {
                val tag = rule.content.orEmpty().substringBefore('@')
                "(function(){var a=document.querySelector('$tag[src]');" +
                    "return a && /^https?:\\/\\//i.test(a.src) ? document.documentElement.outerHTML : null})()"
            }

            else -> "document.documentElement.outerHTML"
        }

    /** 取下一页 URL；跳过已访问的，避免规则自指时死循环。 */
    private fun nextPageUrl(engine: SourceEngine, rule: String, base: String, visited: Set<String>): String? =
        engine.getStringList(rule)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { absUrl(base, it) }
            .firstOrNull { it !in visited }

    /** 翻页页数上限：防止 `nextTocUrl` 指向自身导致无限抓取。 */
    private companion object {
        const val CALLBACK_TIMEOUT_MS = 30_000L
        const val MAX_PAGES = 50

        /** 正文分页之间的连接符。 */
        const val NEWLINE = "\n"
    }

    private fun absUrl(base: String, url: String): String {
        if (url.startsWith("http://", true) || url.startsWith("https://", true)) return url
        return runCatching { java.net.URI(base).resolve(url).toString() }.getOrDefault(url)
    }

    private fun resolveContentUrl(base: String, raw: String, image: Boolean): String? {
        val value = raw.trim().takeIf { it.isNotEmpty() } ?: return null
        if (image && value.startsWith("data:image/", true)) return value
        return (value.toHttpUrlOrNull() ?: base.toHttpUrlOrNull()?.resolve(value))?.toString()
    }

    private fun emptyBook(source: BookSource, url: String): Book = Book(
        id = io.shenread.core.model.book.BookId(url), name = "", author = "", origin = source.url,
        coverUrl = null, intro = null, groupId = 0, totalChapterCount = 0, lastReadChapterTitle = null,
        lastReadAt = null, updatedAt = 0, sourceBookUrl = url, type = BookType.fromSource(source.type),
    )
}

/** Mutable, operation-local legacy chapter view. Never shared between concurrent reads. */
data class ScriptChapter(
    var title: String,
    var url: String,
    val bookUrl: String,
    val index: Int,
    val isVolume: Boolean = false,
    val isVip: Boolean = false,
    val isPay: Boolean = false,
    val updateTime: String? = null,
)

private fun String.ruleBoolean(): Boolean = trim().let {
    it.isNotBlank() && !it.equals("null", true) && !it.matches(Regex("false|no|not|0|0\\.0", RegexOption.IGNORE_CASE))
}
