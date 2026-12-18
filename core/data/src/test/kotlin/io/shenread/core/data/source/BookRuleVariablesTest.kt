package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.shenread.core.data.repository.SourceSessionRepository
import io.shenread.core.model.source.BookSource
import org.junit.Test

class BookRuleVariablesTest {
    @Test fun sourceReorderingDoesNotLoseBookVariablesButChangingRulesInvalidatesThem() {
        val values = BookRuleVariables(null)
        val source = BookSource("https://book-vars.test", "变量", searchUrl = "/search")
        values.save(source, "/book", mapOf("id" to "42"))
        assertThat(values.read(source.copy(customOrder = 9, weight = 2), "/book")).containsExactly("id", "42")
        assertThat(values.read(source.copy(searchUrl = "/new-search"), "/book")).isEmpty()
    }

    @Test fun persistedVariablesFromBeforeTheReviewModelAreMigratedToStableRuleKeys() {
        val source = BookSource("https://book-vars-upgrade.test", "升级", searchUrl = "/search")
        val legacyHash = (source.hashCode().toLong() * 3_186_588_639L).toInt()
        val legacyKey = "${source.url}\n$legacyHash\n/book"
        val store = mockk<SourceSessionRepository>()
        val target = slot<String>()
        every { store.bookVariables(any()) } answers {
            if (firstArg<String>() == legacyKey) mapOf("id" to "42") else emptyMap()
        }
        every { store.saveBookVariables(capture(target), any()) } just Runs
        assertThat(BookRuleVariables(store).read(source, "/book")).containsExactly("id", "42")
        assertThat(target.captured).isNotEqualTo(legacyKey)
        verify(exactly = 1) { store.saveBookVariables(any(), mapOf("id" to "42")) }
    }
}
