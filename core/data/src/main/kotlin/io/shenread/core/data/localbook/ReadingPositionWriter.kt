package io.shenread.core.data.localbook

import io.shenread.core.contracts.repository.ReadingPositionSession
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ReadingLocator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Admission is synchronous; disk writes are serialized and never remove an uncommitted update. */
internal class ReadingPositionWriter(
    scope: CoroutineScope,
    private val persist: suspend (BookId, ReadingLocator) -> Unit,
    private val onFailure: (Exception) -> Unit,
    private val persistWithOrigin: (suspend (BookId, ReadingLocator, Boolean) -> Unit)? = null,
) {
    private data class Update(val version: Long, val locator: ReadingLocator, val publish: Boolean)
    private class State {
        var generation = 0L
        var version = 0L
        var latest: Update? = null
        var pending: Update? = null
        var replacing = false
    }
    private val lock = Any()
    private val states = mutableMapOf<BookId, State>()
    private val writes = Mutex()
    private val queue = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            for (signal in queue) {
                delay(DEBOUNCE_MS)
                val books = synchronized(lock) { states.filterValues { it.pending != null }.keys.toList() }
                for (book in books) flushInBackground(book)
            }
        }
    }

    fun open(book: BookId): ReadingPositionSession {
        val generation = synchronized(lock) { ++states.getOrPut(book, ::State).generation }
        return object : ReadingPositionSession {
            override fun record(locator: ReadingLocator) {
                submit(book, locator, generation)
            }
            override fun recordLocal(locator: ReadingLocator) {
                submit(book, locator, generation, publish = false)
            }
            override suspend fun flush() = this@ReadingPositionWriter.flush(book, generation)
        }
    }

    fun recordLegacy(book: BookId, locator: ReadingLocator) {
        submit(book, locator, LEGACY_GENERATION)
    }

    suspend fun saveLegacy(book: BookId, locator: ReadingLocator) {
        if (submit(book, locator, LEGACY_GENERATION)) flush(book, LEGACY_GENERATION)
    }

    suspend fun read(book: BookId, load: suspend () -> ReadingLocator?): ReadingLocator? {
        val version = synchronized(lock) {
            states[book]?.pending?.let { return it.locator }
            states[book]?.version ?: 0L
        }
        val stored = load()
        return synchronized(lock) {
            val state = states[book]
            state?.pending?.locator ?: if (state != null && state.version != version) state.latest?.locator else stored
        }
    }

    suspend fun flushAccepted(book: BookId) = flush(book)

    /** Drain accepted writes, then fence old readers while an explicit restore commits. */
    @Suppress("TooGenericExceptionCaught") // Restore ownership after any failure, including cancellation, then rethrow.
    suspend fun <T> replace(book: BookId, action: suspend () -> T): T = writes.withLock {
        val (previous, replacement) = synchronized(lock) {
            val old = states.getOrPut(book, ::State)
            val fresh = State().apply {
                generation = old.generation + 1
                version = old.version + 1
                replacing = true
            }
            states[book] = fresh
            old to fresh
        }
        try {
            previous.pending?.let { persistUpdate(book, it) }
            val result = action()
            synchronized(lock) {
                replacement.generation++
                replacement.replacing = false
            }
            result
        } catch (error: Exception) {
            synchronized(lock) {
                if (states[book] === replacement) states[book] = previous
            }
            queue.trySend(Unit)
            throw error
        }
    }

    private fun submit(book: BookId, locator: ReadingLocator, generation: Long, publish: Boolean = true): Boolean {
        synchronized(lock) {
            val state = states.getOrPut(book, ::State)
            if (state.replacing || state.generation != generation) return false
            val update = Update(++state.version, locator, publish || state.pending?.publish == true)
            state.latest = update
            state.pending = update
        }
        queue.trySend(Unit)
        return true
    }

    private suspend fun flush(book: BookId, generation: Long? = null) {
        writes.withLock {
            val update = synchronized(lock) {
                val state = states[book]
                if (generation != null && state?.generation != generation) return
                state?.pending
            } ?: return
            persistUpdate(book, update)
            synchronized(lock) {
                val state = states[book]
                if (state?.pending?.version == update.version) state.pending = null
            }
        }
    }

    private suspend fun persistUpdate(book: BookId, update: Update) {
        val tagged = persistWithOrigin
        if (tagged == null) persist(book, update.locator) else tagged(book, update.locator, update.publish)
    }

    @Suppress("TooGenericExceptionCaught") // A failed provider/database write remains pending for explicit retry.
    private suspend fun flushInBackground(book: BookId) {
        try {
            flush(book)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            onFailure(error)
        }
    }

    private companion object {
        const val DEBOUNCE_MS = 150L
        const val LEGACY_GENERATION = 0L
    }
}
