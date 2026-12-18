package io.shenread.core.data.source

import com.google.gson.JsonParser
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.model.source.BookSource
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * 真实站点可用率探针。
 *
 * 用途：给定一份书源集合，测「搜索 → 目录 → 正文」全链路成功率。
 * 换语料时用它做新旧对比，而不是靠感觉判断「新数据更好」。
 *
 * 手动运行（需外网）：
 * ```
 * ./gradlew :core:data:testDebugUnitTest --tests '*LiveSourceProbeTest*' -i \
 * ```
 * SHENREAD_CORPUS=../../.corpus/merged_yckceo.json SHENREAD_SAMPLE=80  *   ./gradlew :core:data:testDebugUnitTest --tests '*LiveSourceProbeTest*' -i
 * ```
 * - `SHENREAD_CORPUS`：相对 `core/data` 的语料路径，默认 `merged_clean.json`
 * - `SHENREAD_SAMPLE`：抽样条数，默认 30
 */
class LiveSourceProbeTest {

    // Gradle 测试任务不会把 -D 透传给测试 JVM，用环境变量最省事
    private val corpusName: String
        get() = System.getenv("SHENREAD_CORPUS") ?: "../../.corpus/merged_clean.json"
    private val sampleSize: Int
        get() = System.getenv("SHENREAD_SAMPLE")?.toIntOrNull() ?: 30

    private fun gobj(o: com.google.gson.JsonObject, k: String): com.google.gson.JsonObject? {
        val v = o.get(k) ?: return null
        if (v.isJsonObject) return v.asJsonObject
        if (v.isJsonPrimitive) {
            return runCatching { JsonParser.parseString(v.asString).asJsonObject }.getOrNull()
        }
        return null
    }

    private fun gstr(o: com.google.gson.JsonObject?, k: String): String? = o?.get(k)?.takeIf {
        it.isJsonPrimitive
    }?.asString?.takeIf { it.isNotBlank() }

    private fun toModel(o: com.google.gson.JsonObject): BookSource? {
        val url = gstr(o, "bookSourceUrl") ?: return null
        val name = gstr(o, "bookSourceName") ?: return null
        return BookSource(
            url = url,
            name = name,
            searchUrl = gstr(o, "searchUrl"),
            ruleSearch = gobj(o, "ruleSearch")?.let {
                BookSource.SearchRule(
                    bookList = gstr(it, "bookList"),
                    name = gstr(it, "name"),
                    author = gstr(it, "author"),
                    bookUrl = gstr(it, "bookUrl"),
                )
            },
            ruleBookInfo = gobj(o, "ruleBookInfo")?.let { BookSource.BookInfoRule(tocUrl = gstr(it, "tocUrl")) },
            ruleToc = gobj(o, "ruleToc")?.let {
                BookSource.TocRule(
                    chapterList = gstr(it, "chapterList"),
                    chapterName = gstr(it, "chapterName"),
                    chapterUrl = gstr(it, "chapterUrl"),
                )
            },
            ruleContent = gobj(o, "ruleContent")?.let { BookSource.ContentRule(content = gstr(it, "content")) },
        )
    }

    @Test
    fun probe() = runBlocking {
        val file = java.io.File(java.io.File(System.getProperty("user.dir")), corpusName)
        if (!file.exists()) {
            println("PROBE 语料不存在: ${file.absolutePath}")
            return@runBlocking
        }
        val all = JsonParser.parseString(file.readText()).asJsonArray.map { it.asJsonObject }
        // 固定种子抽样：新旧语料用同一策略，结果才可比
        val candidates = all.mapNotNull { toModel(it) }
            .filter(::isProbeable)
            .shuffled(kotlin.random.Random(42))
            .take(sampleSize)
        println("PROBE 语料=${file.name} 总 ${all.size} 条，候选 ${candidates.size} 条参与")

        val parser = RuleSourceParser(OkHttpHostServices(8, null), SourceRateLimiter())
        val started = System.currentTimeMillis()
        val outcomes = candidates.chunked(12).flatMap { chunk ->
            chunk.map { src -> async { probeOne(parser, src) } }.awaitAll()
        }

        val n = candidates.size.coerceAtLeast(1)
        println("PROBE ===== ${file.name} 结果 =====")
        println("PROBE 样本 ${candidates.size} 条，耗时 ${(System.currentTimeMillis() - started) / 1000}s")
        println("PROBE 搜索成功 ${outcomes.count { it.search }} (${outcomes.count { it.search } * 100 / n}%)")
        println("PROBE 目录成功 ${outcomes.count { it.toc }} (${outcomes.count { it.toc } * 100 / n}%)")
        println("PROBE 正文成功 ${outcomes.count { it.content }} (${outcomes.count { it.content } * 100 / n}%)")
    }

    private data class Outcome(val search: Boolean, val toc: Boolean, val content: Boolean)

    /** 只保留能跑完整链路的源：搜索/目录/正文规则齐全且搜索 URL 带关键词占位。 */
    private fun isProbeable(s: BookSource): Boolean {
        val su = s.searchUrl.orEmpty()
        return s.ruleSearch?.bookList != null && s.ruleSearch?.name != null &&
            s.ruleSearch?.bookUrl != null && s.ruleToc?.chapterList != null &&
            s.ruleContent?.content != null &&
            su.startsWith("http") && su.contains("{{key")
    }

    /** 单源：搜索 → 目录 → 正文，逐级上报。 */
    private suspend fun probeOne(parser: RuleSourceParser, src: BookSource): Outcome {
        val t0 = System.currentTimeMillis()
        val hits = runCatching { parser.search(src, KEYWORD) }.getOrNull().orEmpty()
        if (hits.isEmpty()) {
            println("PROBE ✗ ${src.name.take(14)} | 0 条 | ${System.currentTimeMillis() - t0}ms")
            return Outcome(false, false, false)
        }

        val first = hits.first()
        // 目录页可能独立于详情页
        val tocPage = runCatching { parser.tocPageUrl(src, first.bookUrl) }.getOrNull() ?: first.bookUrl
        val chapters = runCatching { parser.toc(src, tocPage) }.getOrNull().orEmpty()
        if (chapters.isEmpty()) {
            println("PROBE △ ${src.name.take(14)} | 搜索 ${hits.size} 条但目录 0 章")
            return Outcome(true, false, false)
        }

        val text = runCatching { parser.content(src, chapters.first().url) }.getOrNull()
        val hasText = !text.isNullOrBlank()
        println(
            "PROBE ${if (hasText) "✓" else "△"} ${src.name.take(14)} | 搜索 ${hits.size} 条 | " +
                "目录 ${chapters.size} 章 | 正文 ${text?.length ?: 0} 字",
        )
        return Outcome(true, true, hasText)
    }

    private companion object {
        const val KEYWORD = "剑来"
    }
}
