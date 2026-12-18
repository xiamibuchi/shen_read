@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.Rect
import android.net.Uri
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.webkit.WebView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.model.book.*
import io.shenread.core.model.settings.ReaderPageTurnEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import io.shenread.core.common.performance.ReaderPerformanceTrace as Perf

/** Opt-in measurements only. Uses independent copies and never navigates a user's original book. */
@HiltAndroidTest
@SpecialDeviceTest
class ReaderReopeningDiagnosticsTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun measureFirstAndRepeatedEpubOpening() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("diagnoseReopening") == "true")
        wakeReaderTestDevice()
        hilt.inject()
        val context = instrumentation.targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java)
        val settings = EntryPointAccessors.fromApplication(
            context,
            ReaderAppearanceWorkflowDependencies::class.java,
        ).settings()
        val originalSettings = settings.settings.first()
        val originalGroup = deps.groups().selectedGroup.first()
        val originals = deps.books().observeBookshelf().first().mapNotNull { book ->
            deps.publications().epub(book.id)?.takeIf { it.format == "epub" }?.let { book.id to it }
        }
        val originalPositions = originals.associate { (id, _) -> id to deps.positions().position(id) }
        val events = Collections.synchronizedList(mutableListOf<Perf.Event>())
        val frames = Collections.synchronizedList(mutableListOf<JSONObject>())
        val rounds = JSONArray()
        val report = JSONObject()
        val imported = mutableListOf<BookId>()
        val sources = mutableListOf<File>()
        val metricsThread = HandlerThread("opening-frame-metrics").apply { start() }
        val listener = Window.OnFrameMetricsAvailableListener { _, frame, dropped ->
            frames += JSONObject().put(
                "startNanos",
                frame.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP) +
                    SystemClock.elapsedRealtimeNanos() - System.nanoTime(),
            )
                .put("totalMs", frame.getMetric(FrameMetrics.TOTAL_DURATION) / 1e6)
                .put("layoutMs", frame.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) / 1e6)
                .put("drawMs", frame.getMetric(FrameMetrics.DRAW_DURATION) / 1e6)
                .put("syncMs", frame.getMetric(FrameMetrics.SYNC_DURATION) / 1e6)
                .put("gpuMs", frame.getMetric(FrameMetrics.GPU_DURATION) / 1e6)
                .put("inputMs", frame.getMetric(FrameMetrics.INPUT_HANDLING_DURATION) / 1e6)
                .put("animationMs", frame.getMetric(FrameMetrics.ANIMATION_DURATION) / 1e6)
                .put("droppedReports", dropped)
        }
        var tracing = false
        try {
            settings.update(originalSettings.copy(pageTurnEffect = ReaderPageTurnEffect.COVER))
            deps.groups().selectGroup(0)
            val cases = mutableListOf<Pair<String, BookId>>()
            val referenceIndex = InstrumentationRegistry.getArguments().getString("referenceIndex")?.toIntOrNull() ?: 0
            originals.getOrNull(referenceIndex)?.let { (sourceId, original) ->
                val copy = File(context.cacheDir, "reopening-reference-${UUID.randomUUID()}.epub").also(sources::add)
                // A unique ZIP comment prevents import hash deduplication; all original entries are unchanged.
                withContext(Dispatchers.IO) { copyWithUniqueComment(File(original.path), copy) }
                val preview = deps.publications().prepare(Uri.fromFile(copy).toString())
                report.put("referenceChapters", (preview as LocalPublicationPreview.Epub).resourceCount)
                val id = deps.publications().commit(preview, null).bookId
                check(id !in originalPositions) { "诊断副本不得复用原书 ID" }
                imported += id
                originalPositions[sourceId]?.let { saved ->
                    val local = requireNotNull(deps.publications().epub(id))
                    deps.positions().openPositionSession(id).also {
                        it.record(saved.copy(revision = local.revision))
                        it.flush()
                    }
                }
                cases += "reference" to id
                report.put("referenceBytes", copy.length())
            }
            val fixture = File(context.cacheDir, "reopening-small-${UUID.randomUUID()}.epub").also(sources::add)
            epubFixture(fixture, "打开耗时诊断-${UUID.randomUUID()}")
            val small = deps.publications().commit(
                deps.publications().prepare(Uri.fromFile(fixture).toString()),
                null,
            ).bookId
            imported += small
            cases += "small" to small
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity {
                    it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    it.window.addOnFrameMetricsAvailableListener(listener, Handler(metricsThread.looper))
                }
                Perf.sink = events::add
                try {
                    for ((label, id) in cases) {
                        val local = requireNotNull(deps.publications().epub(id))
                        val before = cacheSummary(File(local.path))
                        repeat(if (label == "reference") 5 else 3) { at ->
                            val tag = "shelf-book:" + id.value
                            compose.waitUntil(25_000) {
                                runCatching {
                                    compose.onNodeWithTag("shelf-books").performScrollToNode(hasTestTag(tag))
                                }.isSuccess
                            }
                            SystemClock.sleep(500)
                            if (label == "reference" && at == 1 &&
                                InstrumentationRegistry.getArguments().getString("profileReopening") == "true"
                            ) {
                                Debug.startMethodTracingSampling(
                                    File(context.cacheDir, "reader-reopening.trace").path,
                                    32 * 1024 * 1024,
                                    1000,
                                )
                                tracing = true
                            }
                            val start = SystemClock.elapsedRealtimeNanos()
                            Perf.mark("probe.$label.$at.start")
                            compose.onNodeWithTag(tag).performTouchInput {
                                Perf.mark("reader.shelf.click")
                                click(center)
                            }
                            compose.waitUntil(30_000) {
                                synchronized(events) {
                                    events.any {
                                        it.name == "epub.first-frame.commit" &&
                                            it.startNanos >= start
                                    }
                                }
                            }
                            // Include post-first-frame neighbor preparation; do not classify it as opening latency.
                            SystemClock.sleep(1800)
                            if (tracing) {
                                Debug.stopMethodTracing()
                                tracing = false
                            }
                            val round = JSONObject().put("case", label).put("iteration", at).put("startNanos", start)
                                .put("endNanos", SystemClock.elapsedRealtimeNanos()).put("cacheBeforeCase", before)
                                .put("cacheAfterOpen", cacheSummary(File(local.path)))
                            activity.onActivity { host ->
                                val web = descendants(host.window.decorView).filterIsInstance<WebView>()
                                    .firstOrNull { it.isShown && it.getGlobalVisibleRect(Rect()) }
                                round.put("webViewIdentity", web?.let(System::identityHashCode))
                                round.put(
                                    "webViewCount",
                                    descendants(host.window.decorView).filterIsInstance<WebView>().count(),
                                )
                                round.put("appPssKiB", Debug.getPss())
                            }
                            rounds.put(round)
                            Perf.mark("probe.$label.$at.back")
                            activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                            compose.waitUntil(15_000) {
                                compose.onAllNodesWithTag(
                                    tag,
                                ).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
                            }
                            SystemClock.sleep(800)
                            activity.onActivity { host ->
                                round.put(
                                    "webViewsAfterBack",
                                    descendants(host.window.decorView).filterIsInstance<WebView>().count(),
                                )
                            }
                        }
                    }
                } finally {
                    if (tracing) {
                        Debug.stopMethodTracing()
                        tracing = false
                    }
                    activity.onActivity { it.window.removeOnFrameMetricsAvailableListener(listener) }
                }
            }
        } finally {
            if (tracing) Debug.stopMethodTracing()
            Perf.sink = null
            metricsThread.quitSafely()
            report.put("rounds", rounds).put(
                "events",
                JSONArray(
                    synchronized(events) {
                        events.map {
                            JSONObject().put("name", it.name).put("startNanos", it.startNanos)
                                .put("durationMs", it.durationNanos / 1e6).put("thread", it.thread)
                        }
                    },
                ),
            ).put("frames", JSONArray(synchronized(frames) { frames.toList() }))
            report.put(
                "settings",
                JSONObject().put("textSizeSp", originalSettings.textSizeSp)
                    .put("effect", "COVER"),
            )
            File(context.cacheDir, "reader-reopening-diagnostic.json").writeText(report.toString(2))
            imported.forEach { deps.books().remove(it) }
            settings.update(originalSettings)
            deps.groups().selectGroup(originalGroup)
            sources.forEach(File::delete)
            originalPositions.forEach { (id, saved) -> check(deps.positions().position(id) == saved) { "原书进度发生变化" } }
        }
    }

    private fun cacheSummary(source: File): JSONObject {
        val key = MessageDigest.getInstance("SHA-256").digest(
            (source.absolutePath + ":" + source.length() + ":" + source.lastModified()).toByteArray(),
        ).joinToString("") { "%02x".format(it) }
        val directory = File(instrumentation.targetContext.cacheDir, "epub-chunks-v2/$key")
        val files = directory.walkTopDown().filter(File::isFile).toList()
        return JSONObject().put("files", files.size).put("bytes", files.sumOf(File::length))
            .put("wholeMarkers", files.count { it.name == "whole" }).put(
                "chunkIndices",
                files.count {
                    it.name ==
                        "index.bin"
                },
            )
    }

    private fun copyWithUniqueComment(source: File, target: File) {
        ZipFile(source).use { input ->
            ZipOutputStream(target.outputStream()).use { output ->
                output.setComment("temporary-reader-diagnostic-" + UUID.randomUUID())
                input.entries().asSequence().forEach { entry ->
                    output.putNextEntry(
                        ZipEntry(entry.name).apply {
                            method = entry.method
                            size = entry.size
                            crc =
                                entry.crc
                        },
                    )
                    input.getInputStream(entry).use { it.copyTo(output) }
                    output.closeEntry()
                }
            }
        }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (at in 0 until view.childCount) yieldAll(descendants(view.getChildAt(at)))
    }
}
