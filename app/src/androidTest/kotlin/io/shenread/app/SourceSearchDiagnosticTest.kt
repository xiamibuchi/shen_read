@file:Suppress("MagicNumber")

package io.shenread.app

import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.model.source.BookSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Explicit, read-only live-network probe. Records failures without importing, deleting or changing source settings. */
@HiltAndroidTest
@SpecialDeviceTest
class SourceSearchDiagnosticTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @Test fun compareRequestedTitleWithKnownSourceKeywords() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("sourceSearchDiagnostic") == "true")
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deps = EntryPointAccessors.fromApplication(context, FinalSourcesDependencies::class.java)
        val sources = deps.sources().observeAll().first().filter { it.type == 0 && !it.searchUrl.isNullOrBlank() }
        check(sources.isNotEmpty()) { "没有启用的文本搜索书源" }
        val keyword = args.getString("sourceSearchKeyword") ?: "绍宋"
        val limit = (args.getString("sourceSearchLimit")?.toIntOrNull() ?: 12).coerceIn(1, sources.size)
        val selected = (0 until limit).map { sources[it * sources.size / limit] }
        val rows = JSONArray()
        val report = JSONObject().put("keyword", keyword).put("enabledSearchSources", sources.size).put("rows", rows)
        val output = File(context.cacheDir, "source-search-diagnostic.json")
        for (batch in selected.chunked(4)) {
            val results = coroutineScope {
                batch.map { source ->
                    async {
                        val control = source.ruleSearch?.checkKeyWord?.takeIf { it.isNotBlank() } ?: "斗破苍穹"
                        JSONObject().put("name", source.name).put("url", source.url)
                            .put("requested", probe(deps.parser(), source, keyword))
                            .put("control", probe(deps.parser(), source, control))
                    }
                }.awaitAll()
            }
            results.forEach {
                rows.put(it)
                android.util.Log.i("SourceSearchDiagnostic", it.toString())
            }
            output.writeText(report.toString(2))
        }
    }

    @Suppress("TooGenericExceptionCaught") // Diagnostics retain provider failures as report entries.
    private suspend fun probe(parser: SourceParser, source: BookSource, keyword: String): JSONObject {
        val started = System.currentTimeMillis()
        val result = JSONObject().put("keyword", keyword)
        try {
            val hits = withTimeout(12_000) { parser.search(source, keyword) }
            result.put("status", if (hits.isEmpty()) "EMPTY" else "OK").put("count", hits.size)
                .put("titles", JSONArray(hits.take(3).map { it.name }))
        } catch (_: TimeoutCancellationException) {
            result.put("status", "TIMEOUT")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            result.put("status", "ERROR").put("errorType", error.javaClass.simpleName)
                .put("error", error.message.orEmpty().replace(Regex("https?://\\S+"), "[URL]").take(200))
        }
        return result.put("elapsedMs", System.currentTimeMillis() - started)
    }
}
