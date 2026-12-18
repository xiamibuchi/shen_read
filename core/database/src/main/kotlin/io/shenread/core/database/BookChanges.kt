package io.shenread.core.database

import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class BookChangeTopic { BOOK, CHAPTERS, BOOKMARKS, HIGHLIGHTS }

/** Database-owned dispatcher. Unrelated changes never wake a book's query collector. */
class BookChanges internal constructor(private val database: ShenReadDatabase) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val installLock = Mutex()
    private var installed = false
    private val lock = Any()
    private val listeners = mutableMapOf<Pair<String, BookChangeTopic>, MutableSet<SendChannel<Unit>>>()
    private var pump: Job? = null

    fun observe(bookUrl: String, topic: BookChangeTopic): Flow<Unit> = flow {
        installLock.withLock {
            if (!installed) {
                database.withTransaction {
                    val db = database.openHelper.writableDatabase
                    BookChangeTriggers.install(db)
                    // No listeners exist yet; old deletion tombstones are no longer needed.
                    db.execSQL("DELETE FROM book_changes WHERE bookUrl NOT IN (SELECT book_url FROM books)")
                }
                installed = true
            }
        }
        emitAll(
            callbackFlow {
                val key = bookUrl to topic
                synchronized(lock) {
                    listeners.getOrPut(key) { mutableSetOf() }.add(channel)
                    // Register before the initial read so a concurrent commit cannot be missed.
                    channel.trySend(Unit)
                    if (pump == null) pump = scope.launch { dispatch() }
                }
                awaitClose {
                    synchronized(lock) {
                        listeners[key]?.let { if (it.remove(channel) && it.isEmpty()) listeners.remove(key) }
                        if (listeners.isEmpty()) {
                            pump?.cancel()
                            pump = null
                        }
                    }
                }
            }.conflate(),
        )
    }.flowOn(Dispatchers.IO)

    // Forward dispatcher failures to every waiting collector instead of leaving them suspended.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun dispatch() {
        var after = 0L
        try {
            database.invalidationTracker.createFlow("book_changes").collect {
                val changes = database.bookChangeDao().after(after)
                if (changes.isNotEmpty()) {
                    after = changes.last().sequence
                    synchronized(lock) {
                        changes.forEach { change ->
                            listeners[change.bookUrl to BookChangeTopic.valueOf(change.topic)]
                                ?.forEach { it.trySend(Unit) }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            synchronized(lock) { listeners.values.flatten().forEach { it.close(e) } }
        }
    }

    internal fun close() {
        synchronized(lock) { listeners.values.flatten().forEach { it.close() } }
        scope.cancel()
    }
}
