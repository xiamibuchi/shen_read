package io.shenread.core.data.repository

import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.source.RemoteSourceFetcher
import io.shenread.core.datastore.SourceSubscriptionStore
import io.shenread.core.model.source.SourceSubscriptionAutoSettings
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertThrows
import org.junit.Test

class SourceSubscriptionCandidateTest {
    private val store = mockk<SourceSubscriptionStore> {
        every { json } returns flowOf("[]")
        every { autoSettings } returns flowOf(SourceSubscriptionAutoSettings())
    }
    private val repository =
        SourceSubscriptionRepository(store, mockk<BookSourceRepository>(), mockk<RemoteSourceFetcher>())

    @Test fun deepJsonAndInvalidRuleObjectsFailBeforeAnyCandidateIsWritten() {
        val deep = "[".repeat(10000) + "0" + "]".repeat(10000)
        val failure = assertThrows(IllegalArgumentException::class.java) { repository.candidate(deep) }
        assertThat(failure.message).contains("64")
        assertThrows(IllegalArgumentException::class.java) {
            repository.candidate("""{"bookSourceUrl":"s","bookSourceName":"源","ruleContent":[]}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            repository.candidate("""{"bookSourceUrl":"s","bookSourceName":"源","ruleContent":"[]"}""")
        }
    }

    @Test fun keyOrderingAndLegacyRuleStringsHaveTheSameCanonicalRevision() {
        val old = repository.candidate(
            """{
            "bookSourceName":"源","bookSourceUrl":"s","ruleContent":"{\"content\":\"text\"}"
        }""",
        )
        val current = repository.candidate(
            """{
            "ruleContent":{"content":"text"},"bookSourceUrl":"s","bookSourceName":"源"
        }""",
        )
        assertThat(old.digest).isEqualTo(current.digest)
        assertThat(sourceNodes(current.json).getValue("s")["enabled"].asBoolean).isTrue()
    }
}
