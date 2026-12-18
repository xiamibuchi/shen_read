package io.shenread.feature.bookshelf.downloads

import com.google.common.truth.Truth.assertThat
import io.shenread.sync.work.DownloadState
import org.junit.Test

class DownloadTransferEstimatorTest {
    private val estimator = DownloadTransferEstimator()
    private fun sample(
        bytes: Long,
        processed: Long = bytes,
        total: Long? = 10_000,
        running: Boolean = true,
        id: String = "file",
    ) = DownloadTransferSample(id, running, bytes, processed, total)

    @Test fun `existing download is a baseline rather than a speed spike`() {
        assertThat(estimator.update(listOf(sample(5000)), 0).getValue("file").bytesPerSecond).isNull()
        val metric = estimator.update(listOf(sample(6000)), 1000).getValue("file")
        assertThat(metric.bytesPerSecond).isEqualTo(1000.0)
        assertThat(metric.remainingSeconds).isEqualTo(4)
    }

    @Test fun `chapter ETA uses processed chapters even when total bytes are unknown`() {
        estimator.update(listOf(sample(10_000, processed = 20, total = 100, id = "book")), 0)
        val metric = estimator.update(
            listOf(sample(12_000, processed = 22, total = 100, id = "book")),
            2000,
        ).getValue("book")
        assertThat(metric.bytesPerSecond).isEqualTo(1000.0)
        assertThat(metric.remainingSeconds).isEqualTo(78)
    }

    @Test fun `unknown file length still has speed but no ETA`() {
        estimator.update(listOf(sample(0, total = null)), 0)
        val metric = estimator.update(listOf(sample(1024, total = null)), 1000).getValue("file")
        assertThat(metric.bytesPerSecond).isEqualTo(1024.0)
        assertThat(metric.remainingSeconds).isNull()
        assertThat(metric.totalKnown).isFalse()
    }

    @Test fun `stalled progress ages to zero rather than retaining old speed and ETA`() {
        estimator.update(listOf(sample(0)), 0)
        estimator.update(listOf(sample(1000)), 1000)
        var metric = DownloadTransferMetrics()
        for (second in 2L..11L) metric = estimator.update(listOf(sample(1000)), second * 1000).getValue("file")
        assertThat(metric.bytesPerSecond).isEqualTo(0.0)
        assertThat(metric.remainingSeconds).isNull()
    }

    @Test fun `pause resume retry and disappearance discard old measurements`() {
        estimator.update(listOf(sample(0)), 0)
        estimator.update(listOf(sample(1000)), 1000)
        assertThat(estimator.update(listOf(sample(1000, running = false)), 2000)).isEmpty()
        assertThat(estimator.update(listOf(sample(1000)), 3000).getValue("file").bytesPerSecond).isNull()
        estimator.update(emptyList(), 4000)
        assertThat(estimator.update(listOf(sample(2000)), 5000).getValue("file").bytesPerSecond).isNull()
        assertThat(estimator.update(listOf(sample(0)), 6000).getValue("file").bytesPerSecond).isNull()
    }

    @Test fun `long observation gaps and counter rollbacks restart the baseline`() {
        estimator.update(listOf(sample(5000)), 0)
        assertThat(estimator.update(listOf(sample(6000)), 10_000).getValue("file").bytesPerSecond).isNull()
        assertThat(estimator.update(listOf(sample(1000)), 11_000).getValue("file").bytesPerSecond).isNull()
        assertThat(estimator.update(listOf(sample(2000)), 12_000).getValue("file").remainingSeconds).isEqualTo(8)
    }

    @Test fun `same-tick updates do not divide by zero or mix tasks`() {
        estimator.update(listOf(sample(0), sample(9000, id = "other")), 0)
        assertThat(estimator.update(listOf(sample(1000)), 0).getValue("file").bytesPerSecond).isNull()
        val metric = estimator.update(listOf(sample(1000)), 1000).getValue("file")
        assertThat(metric.bytesPerSecond).isEqualTo(1000.0)
    }

    @Test fun `unknown progress cannot become an artificial speed or ETA baseline`() {
        estimator.update(listOf(sample(-1)), 0)
        assertThat(estimator.update(listOf(sample(-1)), 1000).getValue("file").remainingSeconds).isNull()
        assertThat(estimator.update(listOf(sample(1000)), 2000).getValue("file").remainingSeconds).isNull()
        assertThat(estimator.update(listOf(sample(2000)), 3000).getValue("file").remainingSeconds).isEqualTo(8)
    }

    @Test fun `pending finished and unknown totals are described without stale estimates`() {
        val metric = DownloadTransferMetrics(1024.0, 61, totalKnown = true)
        assertThat(downloadTransferLabel(DownloadState.RUNNING, metric, false))
            .isEqualTo("下载速度：1.0 KB/s · 剩余：约 2 分钟")
        assertThat(
            downloadTransferLabel(
                DownloadState.RUNNING,
                metric.copy(remainingSeconds = null, totalKnown = false),
                false,
            ),
        )
            .endsWith("剩余：未知")
        assertThat(downloadTransferLabel(DownloadState.PAUSED, metric, true)).isEqualTo("速度：— · 剩余时间：已暂停")
        assertThat(downloadTransferLabel(DownloadState.COMPLETED, metric, false)).isNull()
        assertThat(formatDownloadRemaining(3600)).isEqualTo("约 1 小时")
    }
}
