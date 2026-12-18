package io.shenread.core.lan

import io.shenread.core.contracts.repository.LanProgressLink
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal data class LanProgressTarget(val peerId: String, val bookId: String)

internal suspend fun watchLanProgress(
    links: Flow<List<LanProgressLink>>,
    onlinePeers: Flow<Set<String>>,
    revisions: (String) -> Flow<Unit>,
    exchange: suspend (LanProgressTarget) -> Boolean,
) = coroutineScope {
    val jobs = mutableMapOf<LanProgressTarget, Job>()
    val capacity = Semaphore(MAX_CONCURRENT_EXCHANGES)
    links.combine(onlinePeers) { linked, online ->
        linked.filter { it.enabled && it.deviceId in online }
            .map { LanProgressTarget(it.deviceId, it.localBookId) }.toSet()
    }.distinctUntilChanged().collect { targets ->
        for (removed in jobs.keys.toSet() - targets) jobs.remove(removed)?.cancel()
        for (target in targets - jobs.keys) {
            jobs[target] = launch { exchangeOnChange(revisions(target.bookId), capacity) { exchange(target) } }
        }
    }
}

private suspend fun exchangeOnChange(revisions: Flow<Unit>, capacity: Semaphore, exchange: suspend () -> Boolean) =
    coroutineScope {
        val changes = Channel<Unit>(Channel.CONFLATED)
        launch {
            try {
                revisions.collect { changes.send(Unit) }
            } finally {
                changes.close()
            }
        }
        while (changes.receiveCatching().isSuccess) {
            delay(COALESCE_MS)
            var backoff = FIRST_RETRY_MS
            while (true) {
                val synced = capacity.withPermit {
                    changes.tryReceive()
                    exchange()
                }
                if (synced) break
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(MAX_RETRY_MS)
            }
        }
    }

private const val MAX_CONCURRENT_EXCHANGES = 4
private const val COALESCE_MS = 650L
private const val FIRST_RETRY_MS = 2_000L
private const val MAX_RETRY_MS = 30_000L
