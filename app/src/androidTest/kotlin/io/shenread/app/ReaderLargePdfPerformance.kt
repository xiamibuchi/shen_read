@file:Suppress("MagicNumber")

package io.shenread.app

import android.os.Debug
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import java.io.File

/** Complements the engine probe with real UI raster ownership, cancellation, lifecycle and GC. */
internal fun ContinuousReadingWorkflowTest.profileLargePdfUi() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    assumeTrue(InstrumentationRegistry.getArguments().getString("readerStress") == "true")
    val source = File(instrumentation.targetContext.getExternalFilesDir(null), "reader-large-source.pdf")
    require(source.isFile) { "请先放入 1200 页 PDF 压测文件" }
    withReaderSystemAnimations {
        workflow("pdf", createFixture = { file, _ -> source.copyTo(file) }) { deps, id, settings, activity ->
            fun ready() = compose.waitUntil(30_000) {
                compose.onAllNodesWithTag("fixed-continuous-ready").fetchSemanticsNodes().isNotEmpty()
            }
            ready()
            val samples = JSONArray()
            val jumps = JSONArray()
            repeat(36) { turn ->
                val index = (turn * 997) % 1200
                val start = SystemClock.elapsedRealtime()
                compose.onNodeWithTag("fixed-continuous-ready").performScrollToIndex(index)
                compose.waitUntil(30_000) { runBlocking { deps.positions().position(id)?.chapterIndex == index } }
                jumps.put(SystemClock.elapsedRealtime() - start)
                samples.put(
                    JSONObject().put("turn", turn).put("appPssMiB", Debug.getPss() / 1024.0)
                        .put("nativeHeapMiB", Debug.getNativeHeapAllocatedSize() / 1048576.0),
                )
            }
            onReaderMain { host ->
                host.application.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            }
            activity.recreate()
            ready()
            val saved = requireNotNull(deps.positions().position(id)).chapterIndex
            settings.updateBook(id, ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.COVER))
            compose.waitUntil(30_000) {
                compose.onAllNodesWithTag("fixed-continuous-ready").fetchSemanticsNodes().isEmpty()
            }
            repeat(8) {
                compose.onNodeWithText("下一页").performClick()
                compose.waitUntil(30_000) { runBlocking { deps.positions().position(id)?.chapterIndex == saved + 1 } }
                compose.onNodeWithText("上一页").performClick()
                compose.waitUntil(30_000) { runBlocking { deps.positions().position(id)?.chapterIndex == saved } }
                samples.put(JSONObject().put("animatedRoundTrip", it).put("appPssMiB", Debug.getPss() / 1024.0))
            }
            assertEquals(saved, deps.positions().position(id)?.chapterIndex)
            val result = JSONObject().put("fileBytes", source.length()).put("pages", 1200)
                .put("jumpAndDisplayedMs", jumps).put("memorySamples", samples)
            File(instrumentation.targetContext.cacheDir, "reader-large-pdf-ui.json").writeText(result.toString(2))
        }
    }
}
