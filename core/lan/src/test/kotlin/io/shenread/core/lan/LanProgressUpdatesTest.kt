package io.shenread.core.lan

import io.shenread.core.contracts.repository.LanProgressBook
import io.shenread.core.contracts.repository.LanProgressLink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LanProgressUpdatesTest {
    @Test fun commitsCoalesceByBookAndReconnectExchangesOnlyEnabledLinks() = runTest {
        val first = link("first")
        val other = link("other")
        val disabled = link("disabled").copy(enabled = false)
        val links = MutableStateFlow(listOf(first, other, disabled))
        val online = MutableStateFlow(setOf(first.deviceId))
        val revisions = links.value.associate { it.localBookId to MutableStateFlow(0) }
        val calls = mutableListOf<String>()
        backgroundScope.launch {
            watchLanProgress(links, online, { revisions.getValue(it).map { Unit } }) {
                calls += it.bookId
                true
            }
        }
        advanceTimeBy(1_000)
        assertEquals(setOf("first", "other"), calls.toSet())
        calls.clear()

        revisions.getValue("first").value++
        advanceTimeBy(300)
        revisions.getValue("first").value++
        revisions.getValue("disabled").value++
        advanceTimeBy(1_000)
        assertEquals(listOf("first"), calls)

        online.value = emptySet()
        runCurrent()
        revisions.getValue("first").value++
        links.value = listOf(first, other.copy(enabled = false), disabled)
        advanceTimeBy(2_000)
        assertEquals(listOf("first"), calls)
        online.value = setOf(first.deviceId)
        advanceTimeBy(1_000)
        assertEquals(listOf("first", "first"), calls)
    }

    @Test fun aCommitDuringExchangeIsNotLostAndFailuresAreRetried() = runTest {
        val link = link("book")
        val revisions = MutableStateFlow(0)
        val release = CompletableDeferred<Unit>()
        var calls = 0
        backgroundScope.launch {
            watchLanProgress(
                MutableStateFlow(listOf(link)),
                MutableStateFlow(setOf(link.deviceId)),
                { revisions.map { Unit } },
            ) {
                calls++
                if (calls == 1) release.await()
                calls != 2
            }
        }
        advanceTimeBy(1_000)
        assertEquals(1, calls)
        revisions.value++
        runCurrent()
        release.complete(Unit)
        advanceTimeBy(1_000)
        assertEquals(2, calls)
        advanceTimeBy(2_000)
        assertEquals(3, calls)
    }

    private fun link(book: String) =
        LanProgressLink("peer", book, book, LanProgressBook("remote-$book", book, "pdf", "hash", "rev"), enabled = true)
}
