package io.shenread.core.data.repository

import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.data.source.ExploreRuleCodec
import io.shenread.core.data.source.RuleSourceParser
import io.shenread.core.data.source.SourceCheckOptions
import io.shenread.core.data.source.SourceCheckResult
import io.shenread.core.data.source.SourceDebugResult
import io.shenread.core.data.source.SourceRateLimiter
import io.shenread.core.data.source.SourceStage
import io.shenread.core.data.source.SourceStageResult
import io.shenread.core.data.source.cleanupVerdict
import io.shenread.core.data.source.sourceCheckFingerprint
import io.shenread.core.data.source.sourceCleanupStages
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookType
import io.shenread.core.model.book.ChapterBody
import io.shenread.core.model.book.rawValue
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.SearchResult
import io.shenread.core.model.source.TocChapter
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import javax.inject.Inject

/** 检查只读取网络内容，不加入书架、不写目录缓存。 */
class SourceDiagnosticsRepository @Inject constructor(
    private val sources: BookSourceRepository,
    private val host: HostServices,
    private val sessions: SourceSessionRepository?,
    private val limiter: SourceRateLimiter,
    @IoDispatcher private val dispatcher: CoroutineDispatcher,
    private val sourceDns: SourceDnsRepository? = null,
) {
    suspend fun check(url: String, options: SourceCheckOptions, onProgress: (String) -> Unit): SourceCheckResult =
        checkDefinition(sources.getSource(url) ?: error("书源已不存在"), options, onProgress)

    suspend fun checkDefinition(
        source: BookSource,
        options: SourceCheckOptions,
        onProgress: (String) -> Unit = {},
    ): SourceCheckResult = withContext(dispatcher) {
        require(options.timeoutSeconds in 1..MAX_TIMEOUT) { "超时应为 1–120 秒" }
        require(options.stages.isNotEmpty() && SourceStage.RULE !in options.stages) { "请选择有效的检查阶段" }
        val trace = DiagnosticHost(host, options.timeoutSeconds, sourceDns)
        val parser = parser(trace)
        val context = CheckContext(options.bookUrl)
        val stages = if (options.cleanup) sourceCleanupStages else options.stages
        val results = stages.sortedBy { it.ordinal }.map { stage ->
            onProgress("${source.name} · ${stage.label}")
            trace.beginStage()
            val result = stageResult(stage, options.timeoutSeconds, if (sourceDns != null) 12L else 0L) {
                inspectStage(parser, source, options, stage, context)
            }
            trace.finishStage(result.status == "通过", source.name, stage.label)
            result.copy(
                detail = (listOf(result.detail) + trace.stageEvidence).joinToString("\n"),
                failureKind = if (result.status == "通过") null else trace.failureKind ?: result.failureKind,
            )
        }
        SourceCheckResult(
            source.url,
            source.name,
            results,
            dnsCandidates = trace.verified.values.toList(),
            sourceFingerprint = sourceCheckFingerprint(source),
            verdict = if (options.cleanup) cleanupVerdict(results) else null,
            sourceRevision = source.localRevision,
        )
    }

    private class CheckContext(var bookUrl: String) {
        var info: SearchResult? = null
        var book: Book? = null
        var chapter: BookChapter? = null
        var interactionRequired = false

        fun accept(result: SearchResult) {
            if (bookUrl.isBlank()) bookUrl = result.bookUrl
            if (bookUrl == result.bookUrl) info = result
        }

        fun makeBook(source: BookSource): Book = Book(
            id = BookId(bookUrl), name = info?.name.orEmpty(), author = info?.author.orEmpty(),
            origin = source.url, coverUrl = info?.coverUrl, intro = info?.intro,
            groupId = 0, totalChapterCount = 0, lastReadChapterTitle = null, lastReadAt = null,
            updatedAt = 0, type = BookType.fromSource(source.type),
        )
    }

    private suspend fun inspectStage(
        parser: RuleSourceParser,
        source: BookSource,
        options: SourceCheckOptions,
        stage: SourceStage,
        context: CheckContext,
    ): String = when (stage) {
        SourceStage.SEARCH -> checkSearch(parser, source, options, context)

        SourceStage.EXPLORE -> checkExplore(parser, source, context, options.cleanup)

        SourceStage.INFO -> {
            requireBookUrl(context)
            val info = parser.bookInfo(source, context.bookUrl) ?: error("详情规则未提取到书名")
            context.info = info
            info.name
        }

        SourceStage.TOC -> checkToc(parser, source, context)

        SourceStage.CONTENT -> {
            if (context.chapter == null && context.interactionRequired) throw CheckNeedsInteraction("发现尚待交互，未取得章节地址")
            val chapter = context.chapter ?: throw CheckFailure("DEPENDENCY_MISSING", "缺少章节地址：请先勾选目录检查")
            val book = requireNotNull(context.book)
            val parsed = parser.contentWithContext(source, chapter.url.orEmpty(), book, chapter).body
            if (options.cleanup) {
                contentEvidence(parsed, book.type)
            } else {
                val body = parsed?.rawValue()
                check(!body.isNullOrBlank()) { "正文规则无输出" }
                val scope = if (source.type == 0) "正文文本" else "资源地址规则输出（未验证资源下载或播放）"
                "$scope：${body.length} 字符；${body.take(OUTPUT_SAMPLE)}"
            }
        }

        SourceStage.RULE -> error("自定义规则请进入调试")
    }

    private suspend fun checkSearch(
        parser: RuleSourceParser,
        source: BookSource,
        options: SourceCheckOptions,
        context: CheckContext,
    ): String {
        if (source.searchUrl.isNullOrBlank()) throw CheckFailure("NOT_CONFIGURED", "未配置搜索地址")
        val fallback = if (options.cleanup && options.keyword == SourceCheckOptions().keyword) {
            when (BookType.fromSource(source.type)) {
                BookType.IMAGE, BookType.VIDEO -> "海贼王"
                BookType.AUDIO -> "三体"
                else -> "剑来"
            }
        } else {
            options.keyword
        }
        val keywords = listOf(sourceCheckKeyword(source, options), fallback.trim()).filter(String::isNotBlank)
        require(keywords.isNotEmpty()) { "搜索关键词不能为空" }
        for (keyword in if (options.cleanup) keywords.distinct() else keywords.take(1)) {
            val found = parser.search(source, keyword).filter { it.name.isNotBlank() && it.bookUrl.isNotBlank() }
            if (found.isEmpty()) continue
            context.accept(found.first())
            return "关键词：$keyword；${found.size} 条；首条：${found.first().name}"
        }
        throw CheckFailure("NO_RESULTS", "搜索无结果，请更换关键词或检查规则")
    }

    private suspend fun checkExplore(
        parser: RuleSourceParser,
        source: BookSource,
        context: CheckContext,
        cleanup: Boolean,
    ): String {
        val definition = parser.exploreKinds(source)
        val groups = definition.items.filter { it.isLink }
        if (groups.isEmpty()) {
            val dynamic = source.exploreUrl?.trim()?.let(ExploreRuleCodec::script) != null
            missingExploreLinks(context, dynamic || definition.items.any { it.type != "url" })
        }
        val samples = groups.distinctBy { it.url }.take(if (cleanup) EXPLORE_SAMPLES else 1)
        var lastFailure: Throwable = CheckFailure("NO_RESULTS", "发现分类返回空列表")
        for (group in samples) {
            val outcome = runCatching { parser.explore(source, group.url.orEmpty()) }
            val error = outcome.exceptionOrNull()
            if (error is CancellationException) throw error
            val found = outcome.getOrNull().orEmpty().filter { it.name.isNotBlank() && it.bookUrl.isNotBlank() }
            if (found.isNotEmpty()) {
                context.accept(found.first())
                return "${found.size} 条；分组：${group.displayTitle}"
            }
            lastFailure = error ?: CheckFailure("NO_RESULTS", "发现分类返回空列表")
        }
        throw lastFailure
    }

    private fun missingExploreLinks(context: CheckContext, interactive: Boolean): Nothing {
        if (interactive) {
            context.interactionRequired = true
            throw CheckNeedsInteraction("发现页暂未提供可检查的分类，请先在发现页选择条件后重试")
        }
        throw CheckFailure("NOT_CONFIGURED", "未配置可打开的发现分类")
    }

    private fun requireBookUrl(context: CheckContext) {
        if (context.bookUrl.isNotBlank()) return
        if (context.interactionRequired) throw CheckNeedsInteraction("发现尚待交互，未取得书籍地址")
        throw CheckFailure("DEPENDENCY_MISSING", "缺少书籍地址：请提供地址或先检查搜索")
    }

    private fun contentEvidence(body: ChapterBody?, type: BookType): String {
        val detail = when (body) {
            is ChapterBody.Text -> body.text.takeIf(String::isNotBlank)?.let { "正文 ${it.length} 字符" }

            is ChapterBody.Images -> body.urls.count { isWebResource(it) || it.startsWith("data:image/") }
                .takeIf { it > 0 }?.let { "提取到 $it 个漫画图片地址" }

            is ChapterBody.Media -> body.url.takeIf(::isWebResource)?.let {
                if (body.video) "提取到视频地址（未试播）" else "提取到音频地址（未试播）"
            }

            is ChapterBody.File -> body.url.takeIf(::isWebResource)?.let { "提取到文件下载地址" }

            else -> null
        }
        return detail ?: throw CheckFailure("INVALID_CONTENT", "${type.label}规则未提取到可用内容")
    }

    private fun isWebResource(url: String): Boolean = runCatching {
        val uri = java.net.URI(url)
        (uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) && !uri.host.isNullOrBlank()
    }.getOrDefault(false)

    private suspend fun checkToc(parser: RuleSourceParser, source: BookSource, context: CheckContext): String {
        requireBookUrl(context)
        val tocUrl = parser.tocPageUrl(source, context.bookUrl) ?: context.bookUrl
        val book = context.makeBook(source)
        val chapters = parser.toc(source, tocUrl, book).ifEmpty {
            if (book.type == BookType.FILE) listOf(TocChapter(book.name, tocUrl)) else emptyList()
        }
        check(chapters.isNotEmpty()) { "目录为空" }
        val readable = chapters.filterNot { it.isVolume }
        val sample = readable.firstOrNull { !it.isVip || it.isPay } ?: readable.firstOrNull()
            ?: throw CheckFailure("NO_READABLE_CHAPTER", "目录仅包含卷标题，没有可读取的章节")
        context.book = book.copy(totalChapterCount = chapters.size)
        context.chapter = BookChapter(
            book.id,
            chapters.indexOf(sample),
            sample.title,
            url = sample.url,
            isVip = sample.isVip,
            isPay = sample.isPay,
            updateTime = sample.updateTime,
        )
        return "${chapters.size} 个目录条目；检查章节：${sample.title}"
    }

    suspend fun debug(
        url: String,
        stage: SourceStage,
        input: String,
        rule: String,
        payload: String,
        timeout: Long,
    ): SourceDebugResult = withContext(dispatcher) {
        val source = sources.getSource(url) ?: error("书源已不存在")
        debugSource(source, stage, input, rule, payload, timeout)
    }

    /** Parse the unsaved definition in memory; use the same runtime as saved sources. */
    suspend fun debugDraft(
        json: String,
        stage: SourceStage,
        input: String,
        rule: String,
        payload: String,
        timeout: Long,
    ): SourceDebugResult = withContext(dispatcher) {
        debugSource(RoomBookSourceRepository.parseSourceDefinition(json), stage, input, rule, payload, timeout)
    }

    private suspend fun debugSource(
        source: BookSource,
        stage: SourceStage,
        input: String,
        rule: String,
        payload: String,
        timeout: Long,
    ): SourceDebugResult {
        require(timeout in 1..MAX_TIMEOUT) { "超时应为 1–120 秒" }
        val trace = DiagnosticHost(host, timeout)
        val parser = parser(trace)
        val outcome = runCatching {
            withTimeout(timeout * MILLIS) { debugOutput(parser, source, stage, input, rule, payload) }
        }
        val failure = outcome.exceptionOrNull()
        if (failure is CancellationException && failure !is TimeoutCancellationException) throw failure
        return SourceDebugResult(
            outcome.getOrElse { "失败：${it.message ?: it.javaClass.simpleName}" }.take(MAX_OUTPUT),
            trace.lines.toList(),
            trace.response,
        )
    }

    private suspend fun debugOutput(
        parser: RuleSourceParser,
        source: BookSource,
        stage: SourceStage,
        input: String,
        rule: String,
        payload: String,
    ): String = when (stage) {
        SourceStage.SEARCH -> parser.search(source, input).joinToString("\n") { "${it.name} | ${it.bookUrl}" }
        SourceStage.EXPLORE -> parser.explore(source, input).joinToString("\n") { "${it.name} | ${it.bookUrl}" }
        SourceStage.INFO -> parser.bookInfo(source, input)?.toString().orEmpty()
        SourceStage.TOC -> parser.toc(source, input).joinToString("\n") { "${it.title} | ${it.url}" }
        SourceStage.CONTENT -> parser.content(source, input).orEmpty()
        SourceStage.RULE -> parser.debugRule(source, input.ifBlank { source.url }, rule, payload).joinToString("\n")
    }.ifBlank { "无输出：请检查输入、响应和规则" }

    private fun parser(trace: DiagnosticHost): RuleSourceParser =
        RuleSourceParser(trace, limiter, dispatcher, sessions = sessions).apply {
            strictJs =
                true
        }

    private suspend fun stageResult(
        stage: SourceStage,
        seconds: Long,
        extraSeconds: Long = 0,
        action: suspend () -> String,
    ): SourceStageResult {
        val start = System.nanoTime()
        val outcome = runCatching { withTimeout((seconds + extraSeconds) * MILLIS) { action() } }
        val failure = outcome.exceptionOrNull()
        if (failure is CancellationException && failure !is TimeoutCancellationException) throw failure
        return SourceStageResult(
            stage,
            if (outcome.isSuccess) {
                "通过"
            } else if (failure is CheckNeedsInteraction) {
                "待交互"
            } else {
                "失败"
            },
            outcome.getOrElse {
                when (it) {
                    is TimeoutCancellationException -> "检查超时，请重试或切换网络"
                    is javax.net.ssl.SSLException -> "证书校验失败，请检查设备时间或站点证书"
                    else -> it.message ?: it.javaClass.simpleName
                }
            },
            (System.nanoTime() - start) / NANOS_PER_MS,
            when (failure) {
                null -> null
                is CheckNeedsInteraction -> "INTERACTION_REQUIRED"
                is CheckFailure -> failure.kind
                is TimeoutCancellationException, is java.net.SocketTimeoutException -> "TIMEOUT"
                is javax.net.ssl.SSLException -> "TLS_ERROR"
                is java.io.IOException -> "NETWORK_ERROR"
                is com.script.ScriptException -> "RULE_ERROR"
                else -> "CHECK_FAILED"
            },
        )
    }

    private class CheckFailure(val kind: String, message: String) : IllegalStateException(message)
    private class CheckNeedsInteraction(message: String) : IllegalStateException(message)

    private companion object {
        const val MILLIS = 1000L
        const val NANOS_PER_MS = 1_000_000L
        const val MAX_TIMEOUT = 120L
        const val OUTPUT_SAMPLE = 160
        const val MAX_OUTPUT = 32000
        const val EXPLORE_SAMPLES = 3
    }
}

/** Legacy check keywords may also contain debugging commands; only plain book titles are used here. */
internal fun sourceCheckKeyword(source: BookSource, options: SourceCheckOptions): String {
    val keyword = source.ruleSearch?.checkKeyWord?.trim().orEmpty()
    return if (options.useSourceKeyword && keyword.isNotBlank() &&
        !keyword.contains("http", ignoreCase = true) &&
        listOf("::", "++", "--").none { keyword.contains(it) }
    ) {
        keyword
    } else {
        options.keyword.trim()
    }
}

/** 每次调试独占日志，避免其他书源的请求混入；不记录请求头和 Cookie。 */
internal class DiagnosticHost(
    private val delegate: HostServices,
    private val timeout: Long,
    private val sourceDns: SourceDnsRepository? = null,
) : HostServices by delegate {
    val lines = mutableListOf<String>()
    val stageEvidence = mutableListOf<String>()
    val verified = linkedMapOf<String, SourceDnsCandidate>()
    private val overrides = linkedMapOf<String, List<String>>()
    private val pending = linkedMapOf<String, io.shenread.core.data.source.SourceDnsAnswer>()
    private val attempted = mutableSetOf<String>()
    private val used = mutableSetOf<String>()
    var response = ""
    var failureKind: String? = null

    fun beginStage() {
        stageEvidence.clear()
        used.clear()
        failureKind = null
    }
    fun finishStage(success: Boolean, sourceName: String, stage: String) {
        if (success) {
            used.forEach { domain ->
                pending[domain]?.let {
                    verified[domain] = SourceDnsCandidate(it, sourceName, stage)
                    stageEvidence += "备用解析已验证：$domain · ${it.provider} · $stage"
                }
            }
        } else if (used.isNotEmpty()) {
            stageEvidence += "备用请求未通过本阶段检查，不据此推荐加入清单"
        }
    }

    override suspend fun fetch(spec: RequestSpec): HttpResult {
        log("${spec.method} ${spec.url.substringBefore('?')}")
        val limited = spec.copy(
            timeoutMs = minOf(spec.timeoutMs ?: Long.MAX_VALUE, timeout * MILLIS_PER_SECOND),
            dnsOverrides = spec.dnsOverrides + overrides,
        )
        // Existing temporary overrides can also be used by redirects in the same request.
        val result = alternateIfNeeded(spec, limited, delegate.fetch(limited))
        used +=
            overrides.keys.filter { domain ->
                domain == java.net.URI(spec.url).host ||
                    domain == java.net.URI(result.finalUrl).host
            }
        log("HTTP ${result.statusCode} · ${result.body?.length ?: 0} 字符 · ${result.error.orEmpty()}")
        response = result.body.orEmpty().take(RESPONSE_LIMIT)
        failureKind = responseFailure(result)
        return result
    }

    override suspend fun fetchWebContent(spec: RequestSpec, script: String?, sourceRegex: String?): HttpResult {
        if (script.isNullOrBlank() && sourceRegex.isNullOrBlank()) return fetch(spec)
        log("WebView ${spec.method} ${spec.url.substringBefore('?')}")
        val limited = spec.copy(timeoutMs = minOf(spec.timeoutMs ?: Long.MAX_VALUE, timeout * MILLIS_PER_SECOND))
        val result = delegate.fetchWebContent(limited, script, sourceRegex)
        log("WebView ${result.statusCode} · ${result.body?.length ?: 0} 字符 · ${result.error.orEmpty()}")
        response = result.body.orEmpty().take(RESPONSE_LIMIT)
        failureKind = responseFailure(result)
        return result
    }

    private fun canTryAlternate(spec: RequestSpec, result: HttpResult, domain: String): Boolean {
        val resolver = sourceDns ?: return false
        if (result.statusCode != 0 || result.failureKind !in NETWORK_FAILURES) return false
        if (!spec.dnsIp.isNullOrBlank() || spec.method !in RETRYABLE_METHODS) return false
        return !resolver.contains(domain) && attempted.add(domain)
    }

    private suspend fun alternateIfNeeded(spec: RequestSpec, limited: RequestSpec, initial: HttpResult): HttpResult {
        val domain = initial.failedHost ?: return initial
        if (!canTryAlternate(spec, initial, domain)) return initial
        stageEvidence += "系统请求失败：$domain · ${initial.error.orEmpty()}"
        var result = initial
        val attempt = runCatching {
            withTimeout(ALTERNATE_DIAGNOSIS_TIMEOUT_MS) {
                result = fetchAlternate(spec, limited, domain)
                result = validateAlternate(domain, result)
            }
        }
        val error = attempt.exceptionOrNull() ?: return result
        if (error is TimeoutCancellationException) {
            stageEvidence += "备用诊断超时，请切换网络或稍后重试；本次不推荐加入清单"
            pending.remove(domain)
            return result.copy(error = "${result.error.orEmpty()}；备用诊断超时")
        }
        if (error is CancellationException) throw error
        val message = if (error is javax.net.ssl.SSLException) {
            "备用请求证书校验失败，请检查设备时间或站点证书"
        } else {
            error.message ?: "备用解析/连接失败，请切换网络或稍后重试"
        }
        stageEvidence += message
        return result.copy(error = "${result.error.orEmpty()}；$message")
    }

    private suspend fun fetchAlternate(spec: RequestSpec, limited: RequestSpec, domain: String): HttpResult {
        val resolver = requireNotNull(sourceDns)
        val answer = kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO) { resolver.resolve(domain) }
        overrides[domain] = answer.addresses
        pending[domain] = answer
        used += domain
        stageEvidence += "临时备用解析：$domain → ${answer.addresses.joinToString()} · ${answer.provider}"
        return delegate.fetch(
            limited.copy(
                timeoutMs = minOf(limited.timeoutMs ?: ALTERNATE_REQUEST_TIMEOUT_MS, ALTERNATE_REQUEST_TIMEOUT_MS),
                dnsOverrides = spec.dnsOverrides + overrides,
            ),
        )
    }

    private fun validateAlternate(domain: String, result: HttpResult): HttpResult {
        stageEvidence += "备用请求：HTTP ${result.statusCode} · ${result.error.orEmpty()}"
        when (result.statusCode) {
            0 -> stageEvidence += "备用解析后仍无法连接，请切换网络、稍后重试或更换书源"
            HTTP_NOT_FOUND -> stageEvidence += "站点地址不存在，请更新书源链接"
            HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> stageEvidence += "站点要求登录或限制访问，请正常登录或维护书源"
        }
        val title = PAGE_TITLE.find(result.body.orEmpty().take(TITLE_SCAN_LIMIT))?.groupValues?.get(1).orEmpty()
        if (!ACCESS_PAGE.containsMatchIn(title)) return result
        pending.remove(domain)
        return result.copy(error = "备用请求返回登录、验证或拦截页，请正常验证或更新书源")
    }

    private fun responseFailure(result: HttpResult): String? = when (result.statusCode) {
        HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> "AUTH_OR_ACCESS_REQUIRED"
        HTTP_NOT_FOUND, HTTP_GONE -> "ENDPOINT_UNAVAILABLE"
        HTTP_RATE_LIMITED -> "RATE_LIMITED"
        in HTTP_SERVER_ERROR..HTTP_SERVER_ERROR_MAX -> "SERVER_ERROR"
        0 -> if (result.failureKind == "TIMEOUT") "TIMEOUT" else "NETWORK_ERROR"
        else -> failureKind
    }
    override fun log(message: String) {
        if (lines.size < LOG_LIMIT) lines += message.take(LINE_LIMIT)
    }
    private companion object {
        const val LOG_LIMIT = 100
        const val LINE_LIMIT = 2000
        const val RESPONSE_LIMIT = 32000
        const val MILLIS_PER_SECOND = 1000L
        const val ALTERNATE_DIAGNOSIS_TIMEOUT_MS = 11_000L
        const val ALTERNATE_REQUEST_TIMEOUT_MS = 5000L
        const val TITLE_SCAN_LIMIT = 16000
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_NOT_FOUND = 404
        const val HTTP_GONE = 410
        const val HTTP_RATE_LIMITED = 429
        const val HTTP_SERVER_ERROR = 500
        const val HTTP_SERVER_ERROR_MAX = 599
        val NETWORK_FAILURES = setOf("DNS", "CONNECTION", "TIMEOUT")
        val RETRYABLE_METHODS = setOf(io.shenread.engine.url.HttpMethod.GET, io.shenread.engine.url.HttpMethod.HEAD)
        val PAGE_TITLE = Regex("""<title[^>]*>([\s\S]*?)</title>""", RegexOption.IGNORE_CASE)
        val ACCESS_PAGE = Regex("验证码|安全验证|访问受限|登录|captcha|access denied", RegexOption.IGNORE_CASE)
    }
}

