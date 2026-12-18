package io.shenread.core.data.download

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Test

class DownloadExecutionLimiterTest {
    @Test fun mixedRunnersShareTwoSlotsAndCancellationReleasesAdmission(): Unit = runBlocking {
        val limiter = DownloadExecutionLimiter()
        val entered = Channel<String>(Channel.UNLIMITED)
        val release = CompletableDeferred<Unit>()
        val jobs = listOf("chapter", "media", "library").map { kind ->
            launch {
                limiter.execute {
                    entered.send(kind)
                    release.await()
                }
            }
        }
        withTimeout(1000) { repeat(2) { entered.receive() } }
        assertThat(entered.tryReceive().isFailure).isTrue()
        jobs.first().cancelAndJoin()
        assertThat(withTimeout(1000) { entered.receive() }).isEqualTo("library")
        release.complete(Unit)
        jobs.joinAll()
    }
}
