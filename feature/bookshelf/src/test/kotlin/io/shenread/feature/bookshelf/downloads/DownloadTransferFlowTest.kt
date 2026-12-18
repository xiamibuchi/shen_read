package io.shenread.feature.bookshelf.downloads

import com.google.common.truth.Truth.assertThat
import io.shenread.core.data.repository.AssetDownloadTask
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadTransferFlowTest {
    @Test fun `timer updates speed through a stall with no new upstream emissions`() = runTest {
        val asset = AssetDownloadTask(1, "文件", AssetDownloadTask.RUNNING, 0, 10_000)
        val source = MutableStateFlow(DownloadsUiState(loading = false, assets = listOf(asset)))
        var result = DownloadsUiState()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            source.withTransferMetrics { testScheduler.currentTime }.collect { result = it }
        }
        runCurrent()
        source.value = source.value.copy(assets = listOf(asset.copy(downloaded = 1000)))
        runCurrent()
        advanceTimeBy(1000)
        runCurrent()
        assertThat(result.transfers.getValue("asset:1").bytesPerSecond).isEqualTo(1000.0)
        advanceTimeBy(10_000)
        runCurrent()
        assertThat(result.transfers.getValue("asset:1").bytesPerSecond).isEqualTo(0.0)
        assertThat(result.transfers.getValue("asset:1").remainingSeconds).isNull()
        source.value = source.value.copy(assets = listOf(asset.copy(status = AssetDownloadTask.PAUSED)))
        runCurrent()
        assertThat(result.transfers).isEmpty()
    }
}
