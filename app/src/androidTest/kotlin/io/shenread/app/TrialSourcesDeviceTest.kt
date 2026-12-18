package io.shenread.app

import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.source.SourceParser
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import javax.inject.Inject

/** Explicit device-only diagnostic. Keeps only sources whose search, TOC and body all work. */
@HiltAndroidTest
@SpecialDeviceTest
class TrialSourcesDeviceTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @Inject lateinit var sources: BookSourceRepository

    @Inject lateinit var parser: SourceParser

    @Test fun installVerifiedSources() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("installTrialSources") == "true")
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val input = JSONArray(File(context.cacheDir, "trial-sources.json").readText())
        val report = JSONArray()
        for (index in 0 until input.length()) {
            val node = input.getJSONObject(index)
            val url = node.getString("bookSourceUrl")
            val existing = sources.getSource(url)
            val row = JSONObject().put("name", node.getString("bookSourceName")).put("url", url)
            try {
                if (existing == null) sources.import(node.toString())
                val source = existing ?: requireNotNull(sources.getSource(url))
                val keyword = node.optJSONObject("ruleSearch")?.optString("checkKeyWord")
                    ?.takeIf { it.isNotBlank() } ?: "三国"
                withTimeout(SOURCE_TIMEOUT_MS) {
                    val books = parser.search(source, keyword)
                    check(books.isNotEmpty()) { "搜索无结果" }
                    val book = books.first()
                    row.put("book", book.name).put("bookUrl", book.bookUrl)
                    val toc = parser.toc(source, parser.tocPageUrl(source, book.bookUrl) ?: book.bookUrl)
                    check(toc.isNotEmpty()) { "目录为空" }
                    val body = parser.content(source, toc.first().url).orEmpty()
                    check(body.length > MIN_BODY_LENGTH) { "正文过短：" + body.length }
                    row.put("verified", true).put("book", book.name).put("chapters", toc.size)
                        .put("characters", body.length)
                }
            } catch (error: Exception) {
                if (existing == null) sources.delete(setOf(url))
                row.put("verified", false).put("error", error.message ?: error.javaClass.simpleName)
            }
            report.put(row)
            File(context.cacheDir, "trial-sources-report.json").writeText(report.toString(2))
            android.util.Log.i("TrialSources", row.toString())
            if ((0 until report.length()).count { report.getJSONObject(it).optBoolean("verified") } >= 3) break
        }
        assertTrue(
            "没有验证通过的书源，请查看 trial-sources-report.json",
            (0 until report.length()).any { report.getJSONObject(it).optBoolean("verified") },
        )
    }
}

private const val SOURCE_TIMEOUT_MS = 25_000L
private const val MIN_BODY_LENGTH = 100
