package io.shenread.core.ui.component

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicLoadQueueTest {
    @Test fun aVisiblePageCanStartWhilePrefetchIsBusy() = runBlocking {
        withTimeout(5_000) {
            val queue = ComicLoadQueue(2, 0)
            queue.update(ComicLoadWindow(0..0, 0..3))
            val release = CompletableDeferred<Unit>()
            val first = async(start = CoroutineStart.UNDISPATCHED) { queue.load(1) { release.await() } }
            val secondPrefetch = async(start = CoroutineStart.UNDISPATCHED) { queue.load(2) {} }
            val visible = async(start = CoroutineStart.UNDISPATCHED) { queue.load(0) {} }
            visible.await()
            assertFalse(secondPrefetch.isCompleted)
            release.complete(Unit)
            first.await()
            secondPrefetch.await()
        }
    }

    @Test fun aJumpCancelsTheOldReadAndItCanRestartWhenVisibleAgain() = runBlocking {
        withTimeout(5_000) {
            val queue = ComicLoadQueue(2, 0)
            val started = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            var starts = 0
            val old = async(start = CoroutineStart.UNDISPATCHED) {
                queue.load(0) {
                    starts++
                    if (starts == 1) {
                        started.complete(Unit)
                        try {
                            awaitCancellation()
                        } finally {
                            cancelled.complete(Unit)
                        }
                    }
                }
            }
            started.await()
            queue.update(ComicLoadWindow(8..8, 7..9))
            cancelled.await()
            assertFalse(old.isCompleted)
            queue.load(8) {}
            queue.update(ComicLoadWindow(0..0, 0..1, backward = true))
            old.await()
            assertTrue(starts == 2)
        }
    }
}
