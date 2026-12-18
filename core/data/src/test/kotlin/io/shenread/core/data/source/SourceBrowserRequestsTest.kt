package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Test

class SourceBrowserRequestsTest {
    @Test
    fun completedPageRetainsItsResultUntilTheRuleAwaitsIt() = runTest {
        val requests = SourceBrowserRequests().apply { setForeground(true) }
        val page = requests.open("https://example.org/login", "验证", cookieTag = "source-a")
        requests.finish(page.id, SourceBrowserResult("https://example.org/book", "verified"))
        assertThat(requests.await(page)?.body).isEqualTo("verified")
        assertThat(requests.page.value).isNull()
    }

    @Test
    fun cancellingTheRuleDismissesOnlyItsOwnPage() = runTest {
        val requests = SourceBrowserRequests().apply { setForeground(true) }
        val page = requests.open("https://example.org/login", "验证")
        val task = async { requests.await(page) }
        testScheduler.runCurrent()
        task.cancel()
        task.join()
        assertThat(requests.page.value).isNull()
        assertThat(page.isActive).isFalse()
        val next = requests.open("https://other.example/login", "其他验证")
        requests.finish(page.id, SourceBrowserResult(page.url, "late"))
        assertThat(requests.page.value?.id).isEqualTo(next.id)
        requests.finish(next.id, null)
    }

    @Test
    fun concurrentPagesAndBackgroundRequestsAreRejected() {
        val requests = SourceBrowserRequests()
        assertThrows(IllegalStateException::class.java) { requests.open("https://example.org", "验证") }
        requests.setForeground(true)
        assertThrows(IllegalArgumentException::class.java) { requests.open("file:///secret", "验证") }
        val first = requests.open("https://example.org", "验证")
        assertThrows(IllegalStateException::class.java) { requests.open("https://other.example", "验证") }
        assertThat(requests.page.value?.id).isEqualTo(first.id)
    }
}
