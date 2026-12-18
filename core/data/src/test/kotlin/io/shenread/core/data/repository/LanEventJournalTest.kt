package io.shenread.core.data.repository

import com.google.common.truth.Truth.assertThat
import io.shenread.core.contracts.repository.LanEventChange
import io.shenread.core.contracts.repository.LanEventTopics
import org.junit.Test

class LanEventJournalTest {
    private val all = LanEventTopics.ALL

    @Test fun firstConnectionAndNewHostEpochRequireFreshPageSnapshots() {
        val journal = LanEventJournal()
        assertThat(journal.snapshot(null, all, null).reset).isTrue()
        val old = journal.cursor()
        journal.reset()
        val result = journal.snapshot(old, setOf("books"), null)
        assertThat(result.reset).isTrue()
        assertThat(result.changes).containsExactly(LanEventChange("books"))
    }

    @Test fun scopedFlagsNeverWakeTheWrongBookOrLeakItsIdentifier() {
        val journal = LanEventJournal()
        val before = journal.cursor()
        journal.publish(listOf(LanEventChange("progress", setOf("other-book")), LanEventChange("sources")))
        val current = journal.snapshot(before, setOf("progress"), "current-book")
        assertThat(current.changes).isEmpty()
        assertThat(current.cursor).isEqualTo(journal.cursor())
        val other = journal.snapshot(before, setOf("progress"), "other-book")
        assertThat(other.changes).containsExactly(LanEventChange("progress", setOf("other-book")))
    }

    @Test fun aGlobalShelfSubscriptionReceivesDirectedBookChanges() {
        val journal = LanEventJournal()
        val before = journal.cursor()
        journal.publish(listOf(LanEventChange("books", setOf("updated-book"))))
        assertThat(journal.snapshot(before, setOf("books"), null).changes).containsExactly(LanEventChange("books"))
        assertThat(journal.snapshot(before, setOf("sources"), null).changes).isEmpty()
    }

    @Test fun cursorExpiryRequestsReloadInsteadOfPretendingNothingChanged() {
        val journal = LanEventJournal(capacity = 2)
        val before = journal.cursor()
        journal.publish(listOf(LanEventChange("books")))
        val stillRetained = journal.cursor()
        repeat(2) { journal.publish(listOf(LanEventChange("sources"))) }
        assertThat(journal.snapshot(before, all, null).reset).isTrue()
        assertThat(journal.snapshot(stillRetained, all, null).reset).isFalse()
        assertThat(journal.snapshot(stillRetained, all, null).changes).containsExactly(LanEventChange("sources"))
    }

    @Test fun coalescingRetainsEveryTopicAndCollapsesRepeatedFlags() {
        val journal = LanEventJournal()
        val before = journal.cursor()
        journal.publish(listOf(LanEventChange("books"), LanEventChange("notes", setOf("a"))))
        journal.publish(
            listOf(LanEventChange("sources"), LanEventChange("books"), LanEventChange("progress", setOf("a"))),
        )
        assertThat(journal.snapshot(before, all, "a").changes).containsExactly(
            LanEventChange("books"),
            LanEventChange("sources"),
            LanEventChange("notes", setOf("a")),
            LanEventChange("progress", setOf("a")),
        )
    }

    @Test fun largeImportsUseOneGlobalFlagInsteadOfUnboundedIdentifierLists() {
        val journal = LanEventJournal()
        val before = journal.cursor()
        journal.publish((0..1000).map { LanEventChange("notes", setOf("book-$it")) })
        assertThat(
            journal.snapshot(before, setOf("notes"), "any-book").changes,
        ).containsExactly(LanEventChange("notes"))
    }

    @Test fun invalidFutureCursorIsNotTrusted() {
        val journal = LanEventJournal()
        val future = journal.cursor().substringBeforeLast(':') + ":999"
        assertThat(journal.snapshot(future, setOf("books"), null).reset).isTrue()
    }
}
