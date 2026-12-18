package io.shenread.core.data.source

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.shenread.core.data.repository.RoomBookSourceRepository
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookType
import io.shenread.core.model.book.rawValue
import io.shenread.core.model.source.BookSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * 批量校验外部书源：逐条跑「搜索 → 详情 → 目录 → 正文」，结果写 JSONL + 汇总 JSON。
 *
 * 这是人工导入前的过滤工具，不是回归测试；默认语料不存在时直接跳过。
 * 通过环境变量传入参数（Gradle 测试任务不透传 -D）：
 *
 * ```
 * SOURCE_CHECK_INPUT=tmp/.../merged.json
 * SOURCE_CHECK_OUTPUT=tmp/.../validation
 * SOURCE_CHECK_STAGES=search|full
 * SOURCE_CHECK_WORKERS=24
 * SOURCE_CHECK_TIMEOUT=8
 * SOURCE_CHECK_KEYWORDS=斗破苍穹,剑来
 * SOURCE_CHECK_LIMIT=0
 * ```
 *
 * `search` 只跑搜索（或未配置搜索时的发现），用于快速筛掉死源；
 * `full` 在搜索结果上继续详情、目录、正文。
 */
class SourceImportValidationRunTest {
    private companion object {
        /** 同站连续请求之间的最小间隔，避免把站点打到限流后误判。 */
        const val PAUSE_MS = 300L

        /** 分批提交，避免一次创建几千个协程和解析结果把测试 JVM 堆撑爆。 */
        const val BATCH_SIZE = 200
    }

    private val input = env("SOURCE_CHECK_INPUT")
    private val outputDir = File(env("SOURCE_CHECK_OUTPUT") ?: "build/source-check")
    private val mode = env("SOURCE_CHECK_STAGES") ?: "full"
    private val workers = env("SOURCE_CHECK_WORKERS")?.toIntOrNull()?.coerceIn(1, 64) ?: 16
    private val timeoutSeconds = env("SOURCE_CHECK_TIMEOUT")?.toLongOrNull()?.coerceIn(3, 60) ?: 8L
    private val limit = env("SOURCE_CHECK_LIMIT")?.toIntOrNull()?.coerceAtLeast(0) ?: 0
    private val resume = env("SOURCE_CHECK_RESUME") == "true"
    private val keywords = env("SOURCE_CHECK_KEYWORDS")
        ?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)
        ?.takeIf(List<String>::isNotEmpty) ?: listOf("斗破苍穹", "剑来")

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    // The opt-in diagnostic manages one report and the workers producing it.
    @Suppress("CognitiveComplexMethod")
    fun run() = runBlocking {
        val inputFile = input?.let(::File) ?: File(System.getProperty("user.dir"), "../../.corpus/merged_clean.json")
        if (!inputFile.exists()) {
            println("CHECK 语料不存在: ${inputFile.absolutePath}")
            return@runBlocking
        }
        outputDir.mkdirs()
        val entries = load(inputFile)
        val jsonl = File(outputDir, "results-$mode.jsonl")
        val doneUrls = if (resume &&
            jsonl.exists()
        ) {
            readResults(jsonl).map { it.get("url").asString }.toSet()
        } else {
            emptySet()
        }
        if (!resume) jsonl.writeText("")
        val pending = entries.filter { it.get("bookSourceUrl").asString.trim() !in doneUrls }
        val targets = (if (limit > 0) pending.take(limit) else pending)
        println(
            "CHECK 输入 ${inputFile.absolutePath}：${entries.size} 条，已完成 ${entries.size - pending.size} 条，" +
                "本次 ${targets.size} 条，并发 $workers，超时 ${timeoutSeconds}s，阶段 $mode",
        )

        val network = OkHttpHostServices(timeoutSeconds, null)
        val limiter = SourceRateLimiter()
        val parser = RuleSourceParser(network, limiter).apply {
            strictJs = env("SOURCE_CHECK_STRICT_JS") == "true"
        }
        val done = AtomicInteger()
        val startedAt = System.currentTimeMillis()
        val results = Dispatchers.IO.limitedParallelism(workers).let { dispatcher ->
            targets.chunked(BATCH_SIZE).flatMap { chunk ->
                chunk.map { raw ->
                    async(dispatcher) {
                        val selected = if (env("SOURCE_CHECK_TRACE") == "true") {
                            RuleSourceParser(
                                SourceProbeTrace(
                                    network,
                                    raw.get("bookSourceUrl").asString,
                                    File(outputDir, "requests.jsonl"),
                                ),
                                limiter,
                            ).apply { strictJs = env("SOURCE_CHECK_STRICT_JS") == "true" }
                        } else {
                            parser
                        }
                        val result = inspect(selected, raw)
                        val n = done.incrementAndGet()
                        synchronized(jsonl) { jsonl.appendText(result.toString() + "\n") }
                        if (n % 25 == 0 || n == targets.size) {
                            val seconds = (System.currentTimeMillis() - startedAt) / 1000
                            println(
                                "CHECK $n/${targets.size} (${seconds}s) 最近：${result.get(
                                    "name",
                                ).asString} ${result.get("verdict").asString}",
                            )
                        }
                        result
                    }
                }.awaitAll()
            }
        }
        val elapsed = (System.currentTimeMillis() - startedAt) / 1000
        val allResults = readResults(jsonl)
        val summary = summarize(mode, allResults, elapsed)
        File(outputDir, "summary-$mode.json").writeText(summary.toString())
        println("CHECK 完成 $mode：${summary.get("usable").asInt}/${allResults.size} 可用，本批 ${results.size} 条，${elapsed}s")
        println("CHECK 结果：${jsonl.absolutePath}")
    }

    private fun readResults(file: File): List<JsonObject> = file.takeIf(File::exists)?.readLines().orEmpty()
        .mapNotNull { line ->
            line.takeIf(String::isNotBlank)?.let {
                runCatching { JsonParser.parseString(it).asJsonObject }.getOrNull()
            }
        }

    private fun load(file: File): List<JsonObject> {
        val root = JsonParser.parseString(file.readText())
        val array = when {
            root.isJsonArray -> root.asJsonArray

            root.isJsonObject && root.asJsonObject.get("bookSources")?.isJsonArray == true ->
                root.asJsonObject.getAsJsonArray("bookSources")

            else -> JsonArray()
        }
        val seen = HashSet<String>()
        return array.mapNotNull { it.takeIf { node -> node.isJsonObject }?.asJsonObject }.filter { node ->
            val url = node.get("bookSourceUrl")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
            url.isNotEmpty() && seen.add(url)
        }
    }

    /** 规则脚本可能死循环；每个阶段单独限时，避免一条源卡住整批。 */
    private suspend fun <T> bounded(block: suspend () -> T): Result<T> = runCatching {
        withTimeout(timeoutSeconds * 3_000) { block() }
    }

    // The diagnostic records each stage in execution order with the context it produced.
    @Suppress("CognitiveComplexMethod", "CyclomaticComplexMethod", "LongMethod")
    private suspend fun inspect(parser: RuleSourceParser, raw: JsonObject): JsonObject {
        val t0 = System.currentTimeMillis()
        val url = raw.get("bookSourceUrl").asString.trim()
        val out = JsonObject()
        out.addProperty("url", url)
        out.addProperty("name", raw.get("bookSourceName")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty())
        out.addProperty("type", raw.get("bookSourceType")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0)
        out.addProperty("keywords", keywords.joinToString(","))
        val source = runCatching { RoomBookSourceRepository.parseSourceDefinition(raw.toString()) }
            .getOrElse {
                out.addProperty("verdict", "INVALID")
                out.addProperty("verdictDetail", "解析失败：${it.message}")
                out.addProperty("elapsedMs", System.currentTimeMillis() - t0)
                return out
            }
        out.addProperty("searchUrl", source.searchUrl.orEmpty())
        out.addProperty("exploreUrl", source.exploreUrl.orEmpty())
        out.addProperty("features", featureFlags(source))
        val stageResults = JsonArray()
        out.add("stages", stageResults)
        var info: io.shenread.core.model.source.SearchResult? = null
        var book: Book? = null
        var keyword = source.ruleSearch?.checkKeyWord?.takeIf(String::isNotBlank)

        // 搜索（没有搜索地址时改用发现页第一个分类）
        var searchOk = false
        var searchDetail = ""
        if (source.searchUrl.isNullOrBlank()) {
            val explored = bounded { exploreFirst(parser, source) }
            searchOk = explored.getOrNull() != null
            info = explored.getOrNull()
            searchDetail = explored.fold(
                onSuccess = { if (it == null) "发现页没有可用的分类" else "发现页首条：${it.name}" },
                onFailure = { "发现失败：${it.message}" },
            )
            stageResults.add(stage("EXPLORE", searchOk, searchDetail, 0))
        } else {
            var lastError: String? = null
            val attempts = buildList {
                keyword?.let(::add)
                categoryKeywords(source).forEach { if (it !in this) add(it) }
                keywords.forEach { if (it !in this) add(it) }
            }
            for ((index, candidate) in attempts.withIndex()) {
                if (index > 0) delay(PAUSE_MS)
                val hit = bounded { parser.search(source, candidate) }
                if (hit.isFailure) {
                    lastError = "搜索异常：${hit.exceptionOrNull()?.message}"
                } else {
                    val list = hit.getOrNull().orEmpty()
                    if (list.isNotEmpty()) {
                        info = list.first()
                        keyword = candidate
                        searchOk = true
                        searchDetail = "关键词 $candidate，${list.size} 本，首条：${info.name}"
                        break
                    }
                    lastError = "关键词 $candidate 无结果"
                }
            }
            if (!searchOk) searchDetail = lastError ?: "搜索无结果"
            stageResults.add(stage("SEARCH", searchOk, searchDetail, 0))
        }
        out.addProperty("keyword", keyword.orEmpty())
        if (!searchOk || info == null) {
            out.addProperty("verdict", "UNUSABLE")
            out.addProperty("verdictDetail", searchDetail)
            out.addProperty("elapsedMs", System.currentTimeMillis() - t0)
            return out
        }
        if (mode == "search") {
            out.addProperty("verdict", "SEARCH_OK")
            out.addProperty("verdictDetail", searchDetail)
            out.addProperty("elapsedMs", System.currentTimeMillis() - t0)
            return out
        }

        book = Book(
            id = BookId(info.bookUrl),
            name = info.name,
            author = info.author,
            origin = source.url,
            coverUrl = info.coverUrl,
            intro = info.intro,
            groupId = 0,
            totalChapterCount = 0,
            lastReadChapterTitle = null,
            lastReadAt = null,
            updatedAt = 0,
            type = BookType.fromSource(source.type),
        )

        delay(PAUSE_MS)
        val detail = bounded { parser.bookInfo(source, info.bookUrl) }
        stageResults.add(
            stage(
                "INFO",
                detail.isSuccess,
                detail.fold({ "书名：${it?.name ?: "(未提取)"}" }, { "详情失败：${it.message}" }),
                0,
            ),
        )

        delay(PAUSE_MS)
        val tocUrl = bounded { parser.tocPageUrl(source, info.bookUrl) }.getOrNull() ?: info.bookUrl
        val chapters = bounded { parser.toc(source, tocUrl, book) }
        val chapterCount = chapters.getOrNull()?.size ?: 0
        val tocOk = chapterCount > 0
        stageResults.add(
            stage(
                "TOC",
                tocOk,
                chapters.fold({ "$chapterCount 章" }, { "目录失败：${it.message}" }),
                0,
            ),
        )
        if (tocOk) {
            val list = chapters.getOrNull()!!
            val first = list.firstOrNull { !it.isVolume && !it.url.isNullOrBlank() }
            if (first == null) {
                stageResults.add(stage("CONTENT", false, "目录没有可读章节地址", 0))
            } else {
                val checkId = BookChapter(
                    bookId = book.id,
                    index = list.indexOf(first),
                    title = first.title,
                    isVolume = first.isVolume,
                    url = first.url,
                    isVip = first.isVip,
                    isPay = first.isPay,
                    updateTime = first.updateTime,
                )
                delay(PAUSE_MS)
                val body = bounded {
                    parser.contentWithContext(source, first.url.orEmpty(), book, checkId)
                }
                val text = body.getOrNull()?.body?.rawValue()
                val contentOk = !text.isNullOrBlank()
                stageResults.add(
                    stage(
                        "CONTENT",
                        contentOk,
                        body.fold(
                            {
                                if (contentOk) {
                                    "输出 ${text!!.length} 字符：${text.take(60)}"
                                } else {
                                    "正文规则无输出"
                                }
                            },
                            { "正文失败：${it.message}" },
                        ),
                        0,
                    ),
                )
            }
        }
        val stageList = stageResults.map { it.asJsonObject }
        val contentStage = stageList.firstOrNull { it.get("stage").asString == "CONTENT" }
        val usable = searchOk && tocOk && contentStage?.get("ok")?.asBoolean == true
        out.addProperty("verdict", if (usable) "USABLE" else "UNUSABLE")
        out.addProperty(
            "verdictDetail",
            stageList.joinToString(" | ") {
                "${it.get(
                    "stage",
                ).asString}=${if (it.get("ok").asBoolean) "ok" else it.get("detail").asString.take(80)}"
            },
        )
        out.addProperty("elapsedMs", System.currentTimeMillis() - t0)
        return out
    }

    /** 女频／听书／漫画站用「斗破苍穹」这类男频关键词经常返回空，按分类补一个更可能命中的词。 */
    private fun categoryKeywords(source: BookSource): List<String> {
        val text = listOf(
            source.name,
            source.group.orEmpty(),
            source.rawJson.orEmpty().take(2000),
        ).joinToString(" ").lowercase()
        return when {
            listOf("女频", "言情", "耽美", "豪门", "甜宠", "穿越").any(text::contains) ->
                listOf("何以笙箫默", "总裁")

            listOf("听书", "有声", "音频", "评书", "广播剧").any(text::contains) -> listOf("三体", "盗墓笔记")

            listOf("漫画", "动漫", "韩漫").any(text::contains) -> listOf("斗破苍穹")

            else -> emptyList()
        }
    }

    private suspend fun exploreFirst(
        parser: RuleSourceParser,
        source: BookSource,
    ): io.shenread.core.model.source.SearchResult? {
        val kinds = parser.exploreKinds(source).items.filter { it.isLink }
        val first = kinds.firstOrNull() ?: return null
        return parser.explore(source, first.url.orEmpty()).firstOrNull()
    }

    private fun stage(name: String, ok: Boolean, detail: String, elapsed: Long): JsonObject = JsonObject().apply {
        addProperty("stage", name)
        addProperty("ok", ok)
        addProperty("detail", detail)
    }

    /** Cheap rule-level signals for the later adaptation review. */
    private fun featureFlags(source: BookSource): String {
        val raw = source.rawJson.orEmpty()
        val flags = mutableListOf<String>()
        if (source.loginUrl != null) flags += "login"
        if (source.loginCheckJs != null) flags += "loginCheckJs"
        if (raw.contains("@webjs", true)) flags += "webjs"
        if (raw.contains("webView", true)) flags += "webView"
        if (raw.contains("startBrowser", true)) flags += "browser"
        if (source.jsLib != null) flags += "jsLib"
        if (source.type != 0) flags += "type${source.type}"
        if (source.searchUrl.isNullOrBlank()) flags += "noSearch"
        if (source.exploreUrl.isNullOrBlank()) flags += "noExplore"
        return flags.joinToString(",")
    }

    private fun summarize(stages: String, results: List<JsonObject>, elapsed: Long): JsonObject = JsonObject().apply {
        addProperty("stage", stages)
        addProperty("total", results.size)
        addProperty("elapsedSeconds", elapsed)
        val verdicts = results.groupingBy { it.get("verdict").asString }.eachCount()
        JsonObject().apply { verdicts.forEach { (k, v) -> addProperty(k, v) } }.let { add("verdicts", it) }
        val failedStages = results.flatMap { result ->
            result.getAsJsonArray("stages")?.mapNotNull { item ->
                val obj = item.asJsonObject
                if (obj.get("ok").asBoolean) null else obj.get("stage").asString
            }.orEmpty()
        }.groupingBy { it }.eachCount()
        JsonObject().apply { failedStages.forEach { (k, v) -> addProperty(k, v) } }.let { add("failedStages", it) }
        addProperty("usable", verdicts["USABLE"] ?: verdicts["SEARCH_OK"] ?: 0)
        val usableJson = JsonArray()
        results.filter {
            val verdict = it.get("verdict").asString
            verdict == "USABLE" || verdict == "SEARCH_OK"
        }.forEach { usableJson.add(it) }
        add("usableSources", usableJson)
    }

    private fun env(key: String): String? = System.getenv(key)?.takeIf(String::isNotBlank)
}
