package io.shenread.core.data.source

import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Test

class RemoteSourceFetcherCancellationTest {
    @Test
    fun cancellingSubscriptionDownloadDoesNotBecomeANetworkFailure() = runTest {
        val host = mockk<OkHttpHostServices>()
        coEvery { host.fetchBounded(any(), any()) } throws CancellationException("stopped")
        val fetcher = OkHttpRemoteSourceFetcher(host)
        assertThrows(CancellationException::class.java) {
            kotlinx.coroutines.runBlocking { fetcher.fetch("https://subscription.test/sources.json") }
        }
    }
}
