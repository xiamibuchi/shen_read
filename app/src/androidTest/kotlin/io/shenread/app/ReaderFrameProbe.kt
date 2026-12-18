package io.shenread.app

import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import androidx.test.core.app.ActivityScenario
import org.json.JSONObject
import java.util.Collections
import kotlin.math.ceil

/** Opt-in device measurement. Reports Android frame durations, not an invented average FPS. */
internal class ReaderFrameProbe(private val activity: ActivityScenario<MainActivity>) {
    private val worker = HandlerThread("reader-frame-probe").apply { start() }
    private val frames = Collections.synchronizedList(mutableListOf<ProbeFrame>())
    private var droppedCallbacks = 0
    private val baselinePss = Debug.getPss()
    private var peakPss = baselinePss
    private var closed = false
    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
        frames += ProbeFrame(
            metrics.getMetric(FrameMetrics.TOTAL_DURATION),
            metrics.getMetric(FrameMetrics.DEADLINE),
            metrics.getMetric(FrameMetrics.DRAW_DURATION),
            metrics.getMetric(FrameMetrics.GPU_DURATION),
        )
        droppedCallbacks += dropped
    }
    init {
        onReaderMain { it.window.addOnFrameMetricsAvailableListener(listener, Handler(worker.looper)) }
    }

    fun sampleMemory() {
        peakPss = maxOf(peakPss, Debug.getPss())
    }

    fun finish(format: String, mode: String): JSONObject {
        sampleMemory()
        close()
        val sample = synchronized(frames) { frames.toList() }
        val times = sample.map { it.total / 1_000_000.0 }.sorted()
        fun percentile(values: List<Double>, fraction: Double) = values.getOrElse(
            (
                ceil(values.size * fraction).toInt() -
                    1
                ).coerceAtLeast(0),
        ) { 0.0 }
        return JSONObject().apply {
            put("format", format)
            put("mode", mode)
            put("frames", times.size)
            put("frameP50Ms", percentile(times, .5))
            put("frameP95Ms", percentile(times, .95))
            put("windowDrawP95Ms", percentile(sample.map { it.draw / 1_000_000.0 }.sorted(), .95))
            put("gpuP95Ms", percentile(sample.filter { it.gpu >= 0 }.map { it.gpu / 1_000_000.0 }.sorted(), .95))
            put("frameMaxMs", times.lastOrNull() ?: 0.0)
            put(
                "overBudgetFrames",
                sample.count {
                    it.total >
                        (it.deadline.takeIf { deadline -> deadline > 0 } ?: 16_666_667)
                },
            )
            put("droppedMetricCallbacks", droppedCallbacks)
            put("appPssBeforeMiB", baselinePss / 1024.0)
            put("appPssPeakMiB", peakPss / 1024.0)
            put("appPssAfterMiB", Debug.getPss() / 1024.0)
        }
    }

    fun close() {
        if (closed) return
        closed = true
        onReaderMain { it.window.removeOnFrameMetricsAvailableListener(listener) }
        worker.quitSafely()
        worker.join()
    }
}

private data class ProbeFrame(val total: Long, val deadline: Long, val draw: Long, val gpu: Long)
