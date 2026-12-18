package io.shenread.sync.work

import com.google.common.truth.Truth.assertThat
import io.shenread.core.contracts.source.TransientNetworkException
import org.junit.Test

class DownloadWorkerRetryTest {
    @Test fun `persisted WorkManager attempt counter caps the task retry budget`() {
        val error = TransientNetworkException("offline")
        assertThat(
            (0..4).map {
                shouldRetryBookDownload(it, error)
            },
        ).containsExactly(true, true, true, false, false).inOrder()
    }

    @Test fun `local IO and long server cooldown do not reschedule the whole book`() {
        assertThat(shouldRetryBookDownload(0, java.io.IOException("disk"))).isFalse()
        assertThat(shouldRetryBookDownload(0, TransientNetworkException("limited", 60_000))).isFalse()
    }
}
