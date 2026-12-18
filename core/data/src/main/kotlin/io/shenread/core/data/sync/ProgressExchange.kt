package io.shenread.core.data.sync

import androidx.room.withTransaction
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ProgressClocks
import io.shenread.core.model.book.ProgressEvent
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Provider-neutral read/merge/publish/ack path. Relaying never changes the original actor or event identity. */
internal class ProgressExchange(
    private val database: ShenReadDatabase,
    private val journal: ProgressSyncJournal,
    private val read: suspend (WebDavAccount, String) -> List<RemoteProgressHead>,
    private val write: suspend (WebDavAccount, ProgressEvent, RemoteProgressHead?) -> Unit,
) {
    suspend fun synchronize(account: WebDavAccount, id: BookId) {
        val key = journal.bookKey(id)
        val incoming = read(account, key)
        val outgoing = database.withTransaction {
            require(journal.bookKey(id) == key) { "图书原件已变化，请重新同步" }
            val value = journal.merge(id, incoming.map { it.event })
            val row = journal.cloudRow(account, id, key)
            val confirmed = ProgressWire.decodeClock(row.baseClock).toMutableMap()
            incoming.forEach { remote ->
                val event = remote.event
                confirmed[event.deviceId] = maxOf(confirmed[event.deviceId] ?: 0L, event.clock.getValue(event.deviceId))
            }
            database.progressSyncDao().put(
                row.copy(
                    baseClock = ProgressWire.clock(confirmed),
                    remoteEvents = ProgressWire.events(journal.latest(incoming.map { it.event })),
                ),
            )
            journal.enqueue(account, id, value)
            journal.latest(value.events + value.history).filter {
                it.clock.getValue(it.deviceId) > (confirmed[it.deviceId] ?: 0L)
            }
        }
        for (event in outgoing) {
            currentCoroutineContext().ensureActive()
            val previous = incoming.find { it.event.deviceId == event.deviceId }
            if (previous != null && previous.event != event) {
                require(ProgressClocks.dominates(event.clock, previous.event.clock)) { "远端设备版本发生回退" }
            }
            write(account, event, previous)
            database.withTransaction {
                require(journal.bookKey(id) == key) { "图书原件已变化，旧同步回执未应用于新图书" }
                val row = journal.cloudRow(account, id, key)
                val published = ProgressWire.decodeClock(row.baseClock).toMutableMap()
                published[event.deviceId] = maxOf(published[event.deviceId] ?: 0L, event.clock.getValue(event.deviceId))
                database.progressSyncDao().put(row.copy(baseClock = ProgressWire.clock(published)))
                val fresh = requireNotNull(journal.state(id))
                journal.enqueue(account, id, fresh)
            }
        }
    }
}
