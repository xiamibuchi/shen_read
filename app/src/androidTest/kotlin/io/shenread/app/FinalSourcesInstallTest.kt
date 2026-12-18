package io.shenread.app

import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.SourceBackupRepository
import io.shenread.core.contracts.source.SourceParser
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * 把桌面端校验通过的书源导入真实 App，并按需在设备上复验、生成独立书源备份。
 *
 * 运行（测试 APK 已安装）：
 * ```
 * adb push final-sources.json /data/local/tmp/
 * adb shell run-as io.shenread.app.debug cp /data/local/tmp/final-sources.json cache/
 * adb shell am instrument -w \
 *   -e class io.shenread.app.FinalSourcesInstallTest \
 *   -e finalSources install -e finalSourcesVerify true \
 *   io.shenread.app.debug.test/io.shenread.app.HiltTestRunner
 * ```
 *
 * 输出（应用 cacheDir）：
 * - `final-sources.lgsb`：App 生成的独立书源备份
 * - `final-sources-export.json`：导入后的书源导出
 * - `final-sources-report.json`：导入/复验明细
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface FinalSourcesDependencies {
    fun sources(): BookSourceRepository
    fun parser(): SourceParser
    fun sourceBackups(): SourceBackupRepository
}

@HiltAndroidTest
@SpecialDeviceTest
class FinalSourcesInstallTest {
    @get:Rule
    val hilt = HiltAndroidRule(this)

    @Test
    fun installAndBackup() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("finalSources") == "install")
        hilt.inject()
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val deps = EntryPointAccessors.fromApplication(context, FinalSourcesDependencies::class.java)
        val input = File(context.cacheDir, "final-sources.json")
        check(input.exists()) { "缺少 ${input.absolutePath}" }
        val nodes = JSONArray(input.readText())
        val verify = args.getString("finalSourcesVerify") == "true"
        val required = File(context.cacheDir, "verify-required.json")
            .takeIf(File::exists)
            ?.let {
                JSONArray(it.readText()).let { array ->
                    (0 until array.length()).map { index -> array.getString(index) }.toSet()
                }
            }
            .orEmpty()
        val limit = args.getString("finalSourcesVerifyLimit")?.toIntOrNull() ?: 0
        val reportFile = File(context.cacheDir, "final-sources-report.json")
        val previous = reportFile.takeIf(File::exists)?.let {
            runCatching { JSONObject(it.readText()) }.getOrNull()
        }
        val previousRows = previous?.optJSONArray("verified")?.let { array ->
            (0 until array.length()).map { array.getJSONObject(it) }
        }.orEmpty()
        val removedUrls = previousRows.filter { it.optBoolean("removed") }.map { it.getString("url") }.toSet()
        val verifiedUrls = previousRows.map { it.getString("url") }.toSet()
        val report = previous ?: JSONObject()
        val failures = JSONArray()
        val verified = JSONArray().apply { previousRows.forEach(::put) }

        // 旧的真机试用书源不属于本轮校验结果。
        listOf(
            "https://ubook.reader.qq.com/?g_f=4000001",
            "https://www.xxsy.net",
            "https://m.biqukun.com",
        ).forEach { deps.sources().delete(it) }

        for (index in 0 until nodes.length()) {
            val node = nodes.getJSONObject(index)
            if (node.getString("bookSourceUrl") in removedUrls) continue
            runCatching { deps.sources().import(node.toString()) }
                .onFailure {
                    failures.put(
                        JSONObject().put("name", node.optString("bookSourceName"))
                            .put("url", node.optString("bookSourceUrl"))
                            .put("error", it.message ?: it.javaClass.simpleName),
                    )
                }
        }
        if (args.getString("finalSourcesPrune") == "true") {
            val keep = (0 until nodes.length()).map { nodes.getJSONObject(it).getString("bookSourceUrl") }.toSet()
            val existing = JSONArray(deps.sources().exportAll())
            for (index in 0 until existing.length()) {
                val url = existing.getJSONObject(index).optString("bookSourceUrl")
                if (url.isNotBlank() && url !in keep) deps.sources().delete(url)
            }
        }
        report.put("requested", nodes.length())
        report.put("imported", deps.sources().count())
        report.put("failures", failures)

        if (verify) {
            val targets = (0 until nodes.length()).map { nodes.getJSONObject(it) }
                .let { if (limit > 0) it.take(limit) else it }
            val verifyAgain = args.getString("finalSourcesVerifyAgain") == "true"
            val verifyOnly = args.getString("finalSourcesVerifyOnly")
                ?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)?.toSet().orEmpty()
            var unchecked = 0
            for ((index, node) in targets.withIndex()) {
                val url = node.getString("bookSourceUrl")
                if (url in removedUrls) continue
                if (!verifyAgain && url in verifiedUrls) {
                    val existingRow = previousRows.first { it.getString("url") == url }
                    val existingIndex = (0 until verified.length()).firstOrNull {
                        verified.getJSONObject(it).getString("url") == url
                    }
                    if (existingIndex != null) verified.remove(existingIndex)
                    verified.put(existingRow)
                    continue
                }
                if (limit > 0 && unchecked >= limit) break
                unchecked++
                val name = node.optString("bookSourceName")
                val row = JSONObject().put("name", name).put("url", url)
                val source = deps.sources().getSource(url)
                if (source == null) {
                    verified.put(row.put("ok", false).put("error", "导入后不存在"))
                    continue
                }
                var checked = runCatching { verifySource(deps, source, node, row) }
                if (checked.isFailure) {
                    delay(1_000)
                    checked = runCatching { verifySource(deps, source, node, row) }
                }
                row.put("ok", checked.isSuccess)
                row.put("required", url in required)
                checked.exceptionOrNull()?.let {
                    row.put("error", it.message ?: it.javaClass.simpleName)
                }
                // 仅淘汰桌面端无法判断（需要 WebView）的候选；桌面端已通过的保留。
                if (!checked.isSuccess && url in required) {
                    deps.sources().delete(url)
                    row.put("removed", true)
                }
                verified.put(row)
                if ((index + 1) % 10 == 0) {
                    android.util.Log.i("FinalSources", "${index + 1}/${targets.size} ${row.optString("name")}")
                    reportFile.writeText(report.put("verified", verified).toString(2))
                }
            }
            report.put("verified", verified)
        }

        val backup = deps.sourceBackups().create()
        val backupFile = File(context.noBackupFilesDir, "source-backups/${backup.id}.lgsb")
        check(backupFile.exists()) { "备份文件不存在：${backupFile.absolutePath}" }
        backupFile.copyTo(File(context.cacheDir, "final-sources.lgsb"), overwrite = true)
        File(context.cacheDir, "final-sources-export.json").writeText(deps.sources().exportAll())
        report.put("finalCount", deps.sources().count())
        report.put("backupId", backup.id)
        report.put("backupCount", backup.count)
        reportFile.writeText(report.toString(2))
        android.util.Log.i("FinalSources", report.toString())
        check(failures.length() == 0) { "有条目导入失败，详见 final-sources-report.json" }
    }

    private suspend fun verifySource(
        deps: FinalSourcesDependencies,
        source: io.shenread.core.model.source.BookSource,
        node: JSONObject,
        row: JSONObject,
    ) = withTimeout(SOURCE_TIMEOUT_MS) {
        val name = node.optString("bookSourceName")
        val attempts = buildList {
            node.optJSONObject("ruleSearch")?.optString("checkKeyWord")
                ?.takeIf(String::isNotBlank)?.let(::add)
            addAll(categoryKeywords(name))
            DEFAULT_KEYWORDS.forEach { if (it !in this) add(it) }
        }
        var found = emptyList<io.shenread.core.model.source.SearchResult>()
        var lastError: String? = null
        for (keyword in attempts) {
            val result = runCatching { deps.parser().search(source, keyword) }
            if (result.isFailure) {
                lastError = result.exceptionOrNull()?.message
                continue
            }
            if (result.getOrNull().orEmpty().isNotEmpty()) {
                found = result.getOrNull().orEmpty()
                break
            }
            lastError = "关键词 $keyword 无结果"
        }
        check(found.isNotEmpty()) { lastError ?: "搜索无结果" }
        val book = found.first()
        row.put("book", book.name)
        val chapters = deps.parser().toc(
            source,
            deps.parser().tocPageUrl(source, book.bookUrl) ?: book.bookUrl,
        )
        check(chapters.isNotEmpty()) { "目录为空" }
        val chapter = chapters.first { !it.isVolume && !it.url.isNullOrBlank() }
        val body = deps.parser().content(source, chapter.url.orEmpty()).orEmpty()
        val minLength = if (source.type == 0) MIN_BODY_LENGTH else MIN_MEDIA_LENGTH
        check(body.length >= minLength) { "正文过短：${body.length}" }
        check(!PLACEHOLDER.containsMatchIn(body.take(400))) { "正文是占位提示：${body.take(60)}" }
        row.put("chapters", chapters.size).put("characters", body.length)
    }

    private companion object {
        const val SOURCE_TIMEOUT_MS = 35_000L
        const val MIN_BODY_LENGTH = 200
        const val MIN_MEDIA_LENGTH = 8
        val PLACEHOLDER = Regex("正在转码|请稍后|第\\d+页|登录后|注册帐号|不再提供在线阅读|访问的页面不存在|章节订购|VIP章节", RegexOption.IGNORE_CASE)
        val DEFAULT_KEYWORDS = listOf("斗破苍穹", "剑来", "诡秘之主")

        /** 与桌面端校验保持同一套关键词，避免分类站点被误判。 */
        fun categoryKeywords(name: String): List<String> {
            val text = name.lowercase()
            return when {
                listOf("女频", "言情", "耽美", "豪门", "甜宠", "穿越").any(text::contains) ->
                    listOf("何以笙箫默", "总裁")

                listOf("听书", "有声", "音频", "评书", "广播剧").any(text::contains) -> listOf("三体", "盗墓笔记")

                listOf("漫画", "动漫", "韩漫").any(text::contains) -> listOf("斗破苍穹")

                else -> emptyList()
            }
        }
    }
}
