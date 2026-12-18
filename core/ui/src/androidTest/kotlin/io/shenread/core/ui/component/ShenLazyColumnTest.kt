package io.shenread.core.ui.component

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ShenLazyColumnTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun reachingEndLoadsOnceAndFailureStopsAutomaticRetries() {
        val requests = AtomicInteger()
        val loading = mutableStateOf(false)
        val error = mutableStateOf(false)
        val hasMore = mutableStateOf(true)
        val count = mutableIntStateOf(30)
        compose.setContent {
            ShenLazyColumn(
                modifier = Modifier.height(120.dp).testTag("list"),
                nextPage = NextPageLoad(
                    hasItems = count.intValue > 0,
                    hasMore = hasMore.value,
                    isLoading = loading.value,
                    hasError = error.value,
                    onLoadNext = {
                        requests.incrementAndGet()
                        loading.value = true
                    },
                ),
            ) {
                items((0 until count.intValue).toList(), key = { it }) { Text("Item $it") }
            }
        }
        compose.onNodeWithTag("list").performScrollToIndex(29)
        compose.waitUntil(timeoutMillis = 5_000) { requests.get() == 1 }
        compose.runOnIdle {
            error.value = true
            loading.value = false
        }
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertEquals(1, requests.get())
        compose.runOnIdle {
            error.value = false
            hasMore.value = false
        }
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertEquals(1, requests.get())
        compose.runOnIdle { hasMore.value = true }
        compose.waitUntil(timeoutMillis = 5_000) { requests.get() == 2 }
    }
}
