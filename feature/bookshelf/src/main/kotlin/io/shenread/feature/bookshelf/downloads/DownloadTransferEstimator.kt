package io.shenread.feature.bookshelf.downloads

import kotlin.math.ceil

data class DownloadTransferMetrics(
    val bytesPerSecond: Double? = null,
    val remainingSeconds: Long? = null,
    val totalKnown: Boolean = false,
)

internal data class DownloadTransferSample(
    val id: String,
    val running: Boolean,
    val bytes: Long,
    val processed: Long,
    val total: Long?,
)

/** A monotonic, recent-window measurement. Existing cache is a baseline, never incoming traffic. */
internal class DownloadTransferEstimator {
    private data class Point(val time: Long, val bytes: Long, val processed: Long)
    private class History(val total: Long?) {
        val points = ArrayDeque<Point>()
        var metrics = DownloadTransferMetrics(totalKnown = total != null)
    }
    private val histories = mutableMapOf<String, History>()

    fun update(samples: List<DownloadTransferSample>, nowMillis: Long): Map<String, DownloadTransferMetrics> {
        histories.keys.retainAll(samples.filter { it.running }.map { it.id }.toSet())
        return samples.filter { it.running }.associate { sample -> sample.id to measure(sample, nowMillis) }
    }

    private fun measure(sample: DownloadTransferSample, now: Long): DownloadTransferMetrics {
        val previous = histories[sample.id]
        val last = previous?.points?.lastOrNull()
        val reset = previous.needsReset(sample, now)
        val history = if (reset) History(sample.total).also { histories[sample.id] = it } else checkNotNull(previous)
        if (!reset && now - checkNotNull(last).time < MIN_SAMPLE_MILLIS) return history.metrics
        history.points.addLast(Point(now, sample.bytes, sample.processed))
        while (history.points.size > 1 &&
            history.points.first().time < now - WINDOW_MILLIS
        ) {
            history.points.removeFirst()
        }
        val first = history.points.first()
        val elapsedSeconds = (now - first.time) / MILLIS_PER_SECOND
        if (elapsedSeconds <= 0) return history.metrics
        val bytesPerSecond = if (sample.bytes >= 0 &&
            first.bytes >= 0
        ) {
            (sample.bytes - first.bytes) / elapsedSeconds
        } else {
            null
        }
        val processedPerSecond = (sample.processed - first.processed) / elapsedSeconds
        val remaining = sample.total?.takeIf { it > sample.processed && processedPerSecond > 0 }?.let {
            ceil((it - sample.processed) / processedPerSecond).toLong()
        }
        return DownloadTransferMetrics(bytesPerSecond, remaining, sample.total != null).also { history.metrics = it }
    }

    private fun History?.needsReset(sample: DownloadTransferSample, now: Long): Boolean {
        val last = this?.points?.lastOrNull() ?: return true
        if (total != sample.total || sample.processed < 0 || last.processed < 0) return true
        return now < last.time || now - last.time > MAX_SAMPLE_GAP_MILLIS ||
            sample.bytes < last.bytes || sample.processed < last.processed
    }
}

private const val WINDOW_MILLIS = 10_000L
private const val MAX_SAMPLE_GAP_MILLIS = 5_000L
private const val MIN_SAMPLE_MILLIS = 1000L
private const val MILLIS_PER_SECOND = 1000.0
