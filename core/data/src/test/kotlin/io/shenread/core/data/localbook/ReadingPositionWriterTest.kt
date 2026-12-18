package io.shenread.core.data.localbook

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ReadingLocator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class ReadingPositionWriterTest {
    private val book = BookId("book")
    private fun at(offset: Long) = ReadingLocator("revision", offset, 0)

    @Test
    fun layoutOnlyWritesDoNotPublishButCannotErasePendingReadingActions() = runTest {
        val published = mutableListOf<Boolean>()
        val writer = ReadingPositionWriter(backgroundScope, { _, _ -> }, {}, { _, _, publish -> published += publish })
        val reader = writer.open(book)
        reader.recordLocal(at(0))
        reader.flush()
        reader.record(at(100))
        reader.recordLocal(at(100))
        reader.flush()
        assertThat(published).containsExactly(false, true).inOrder()
    }

    @Test
    fun explicitRestoreDrainsPendingAndRejectsWritesFromOldReaders() = runTest {
        var stored: ReadingLocator? = null
        val writer = ReadingPositionWriter(backgroundScope, { _, position -> stored = position }, {})
        val old = writer.open(book)
        old.record(at(100))
        writer.replace(book) {
            assertThat(stored).isEqualTo(at(100))
            old.record(at(200))
            writer.open(book).record(at(300))
            stored = at(10)
        }
        old.record(at(900))
        old.flush()
        writer.flushAccepted(book)
        assertThat(writer.read(book) { stored }).isEqualTo(at(10))
        val reopened = writer.open(book)
        reopened.record(at(20))
        reopened.flush()
        assertThat(stored).isEqualTo(at(20))
    }

    @Test
    fun failedRestoreKeepsPendingAndRestoresPreviousReaderOwnership() = runTest {
        var stored: ReadingLocator? = null
        val writer = ReadingPositionWriter(backgroundScope, { _, position -> stored = position }, {})
        val reader = writer.open(book)
        reader.record(at(100))
        try {
            writer.replace(book) { throw IOException("Safety archive failed") }
        } catch (_: IOException) { }
        assertThat(writer.read(book) { stored }).isEqualTo(at(100))
        reader.record(at(200))
        reader.flush()
        assertThat(stored).isEqualTo(at(200))
    }

    @Test
    fun newestSessionRejectsOldFlushAndLegacyWritesButAllowsReadingBackwards() = runTest {
        val saved = mutableListOf<ReadingLocator>()
        val writer = ReadingPositionWriter(backgroundScope, { _, position -> saved += position }, {})
        val old = writer.open(book)
        old.record(at(100))
        val current = writer.open(book)
        current.record(at(20))
        old.record(at(900))
        writer.recordLegacy(book, at(800))
        writer.saveLegacy(book, at(700))
        old.flush()
        assertThat(saved).isEmpty()
        current.flush()
        assertThat(saved).containsExactly(at(20))
    }

    @Test
    fun reopenKeepsPendingPositionBeforeAnyNewPageIsReported() = runTest {
        val saved = mutableListOf<ReadingLocator>()
        val writer = ReadingPositionWriter(backgroundScope, { _, position -> saved += position }, {})
        writer.open(book).record(at(100))
        val reopened = writer.open(book)
        assertThat(writer.read(book) { error("Pending position must avoid disk read") }).isEqualTo(at(100))
        reopened.flush()
        assertThat(saved).containsExactly(at(100))
    }

    @Test
    fun databaseReadCannotReturnOldPositionAfterConcurrentUpdateWasAlreadyFlushed() = runTest {
        val writer = ReadingPositionWriter(backgroundScope, { _, _ -> }, {})
        val session = writer.open(book)
        val returned = writer.read(book) {
            session.record(at(100))
            session.flush()
            at(10) // Simulates the database snapshot obtained before the concurrent flush.
        }
        assertThat(returned).isEqualTo(at(100))
    }

    @Test
    fun databaseReadCannotHideAConcurrentPendingUpdate() = runTest {
        val writer = ReadingPositionWriter(backgroundScope, { _, _ -> }, {})
        val session = writer.open(book)
        val returned = writer.read(book) {
            session.record(at(100))
            at(10)
        }
        assertThat(returned).isEqualTo(at(100))
    }

    @Test
    fun failedFlushRetainsPositionForReadAndRetry() = runTest {
        var fail = true
        val saved = mutableListOf<ReadingLocator>()
        val writer = ReadingPositionWriter(backgroundScope, { _, position ->
            if (fail) throw IOException("disk full")
            saved += position
        }, {})
        val session = writer.open(book)
        session.record(at(100))
        val failure = try {
            session.flush()
            null
        } catch (error: IOException) {
            error
        }
        assertThat(failure).isNotNull()
        assertThat(writer.read(book) { null }).isEqualTo(at(100))
        fail = false
        session.flush()
        assertThat(saved).containsExactly(at(100))
    }

    @Test
    fun inFlightDiskWriteDoesNotRemoveANewerPendingPosition() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val saved = mutableListOf<ReadingLocator>()
        val writer = ReadingPositionWriter(backgroundScope, { _, position ->
            if (position.offset == 10L) {
                entered.complete(Unit)
                release.await()
            }
            saved += position
        }, {})
        val old = writer.open(book)
        old.record(at(10))
        val writing = launch { old.flush() }
        entered.await()
        val current = writer.open(book)
        current.record(at(100))
        release.complete(Unit)
        writing.join()
        assertThat(writer.read(book) { null }).isEqualTo(at(100))
        current.flush()
        assertThat(saved).containsExactly(at(10), at(100)).inOrder()
    }

    @Test
    fun backgroundFailureKeepsPendingAndDoesNotBlockOtherBooks() = runTest {
        val other = BookId("other")
        val failures = mutableListOf<Exception>()
        val saved = mutableListOf<BookId>()
        val writer = ReadingPositionWriter(backgroundScope, { id, _ ->
            if (id == book) throw IOException("disk failure")
            saved += id
        }, { failures += it })
        writer.open(book).record(at(100))
        writer.open(other).record(at(200))
        runCurrent()
        advanceTimeBy(151)
        runCurrent()
        assertThat(failures).hasSize(1)
        assertThat(saved).containsExactly(other)
        assertThat(writer.read(book) { null }).isEqualTo(at(100))
    }

    @Test
    fun legacyCallsRemainSupportedUntilSessionClaimAndWritesAreCoalescedPerBook() = runTest {
        val saved = mutableListOf<Pair<BookId, ReadingLocator>>()
        val writer = ReadingPositionWriter(backgroundScope, { id, position -> saved += id to position }, {})
        val other = BookId("other")
        repeat(100) { writer.recordLegacy(book, at(it.toLong())) }
        writer.saveLegacy(book, at(200))
        writer.saveLegacy(other, at(300))
        assertThat(saved).containsExactly(book to at(200), other to at(300)).inOrder()
        assertThat(writer.read(book) { at(400) }).isEqualTo(at(400)) // No permanent stale memory cache.
    }
}
