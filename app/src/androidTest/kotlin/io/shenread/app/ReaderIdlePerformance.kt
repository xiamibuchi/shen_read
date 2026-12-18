@file:Suppress("MagicNumber")

package io.shenread.app

import android.os.Process
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings
import org.json.JSONArray
import org.junit.Assume.assumeTrue
import java.io.File
import java.io.FileInputStream

/** No input, screenshots, UI polling or memory dumps inside the measured idle interval. */
internal fun ContinuousReadingWorkflowTest.profileIdleResources() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    assumeTrue(InstrumentationRegistry.getArguments().getString("readerPerformance") == "true")
    val results = JSONArray()
    val originalScale = android.provider.Settings.Global.getString(
        instrumentation.targetContext.contentResolver,
        "animator_duration_scale",
    )
    fun shell(command: String) {
        instrumentation.uiAutomation.executeShellCommand(command).use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { it.readBytes() }
        }
    }
    shell("settings put global animator_duration_scale 1")
    try {
        for (format in listOf("txt", "epub", "fixed", "pdf", "cbz")) {
            workflow(format, long = true) { _, id, settings, activity ->
                for (mode in listOf(ReaderPageTurnEffect.SCROLL, ReaderPageTurnEffect.NONE)) {
                    settings.updateBook(id, ReaderSettings(pageTurnEffect = mode))
                    compose.waitUntil(30_000) {
                        val tag = when (format) {
                            "txt" -> "text-continuous-ready"
                            "epub", "fixed" -> "epub-continuous-ready"
                            else -> "fixed-continuous-ready"
                        }
                        val scrolling = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
                        if (mode == ReaderPageTurnEffect.SCROLL) scrolling else !scrolling
                    }
                    SystemClock.sleep(2500)
                    val probe = ReaderFrameProbe(activity)
                    val cpu = Process.getElapsedCpuTime()
                    val start = SystemClock.elapsedRealtime()
                    SystemClock.sleep(5000)
                    val elapsed = SystemClock.elapsedRealtime() - start
                    val cpuMs = Process.getElapsedCpuTime() - cpu
                    val row = probe.finish(format, mode.name).apply {
                        put("idleElapsedMs", elapsed)
                        put("appCpuMs", cpuMs)
                        put("oneCoreCpuPercent", cpuMs * 100.0 / elapsed)
                    }
                    val name = "reader-idle-" + format + "-" + mode.name
                    instrumentation.uiAutomation.executeShellCommand("dumpsys meminfo").use { descriptor ->
                        FileInputStream(descriptor.fileDescriptor).use { source ->
                            File(instrumentation.targetContext.cacheDir, name + "-processes.txt")
                                .outputStream().use { source.copyTo(it) }
                        }
                    }
                    results.put(row)
                    File(
                        instrumentation.targetContext.cacheDir,
                        "reader-idle-performance.json",
                    ).writeText(results.toString(2))
                }
            }
        }
    } finally {
        shell("settings put global animator_duration_scale " + originalScale)
    }
}
