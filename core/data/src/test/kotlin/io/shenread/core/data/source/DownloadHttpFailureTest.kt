package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import io.shenread.core.contracts.source.SourceHttpException
import io.shenread.core.contracts.source.TransientNetworkException
import org.junit.Assert.assertThrows
import org.junit.Test

class DownloadHttpFailureTest {
    @Test fun `transient HTTP codes and transport failures preserve retry hints`() {
        for (code in listOf(0, 408, 429, 500, 502, 503, 504)) {
            val error = assertThrows(TransientNetworkException::class.java) {
                checkDownloadResponse(code, mapOf("retry-after" to listOf("10")))
            }
            assertThat(error.retryAfterMillis).isEqualTo(10_000)
        }
    }

    @Test fun `permanent HTTP failures and successful responses never trigger retries`() {
        for (code in listOf(400, 401, 403, 404, 410, 501)) {
            val error = assertThrows(SourceHttpException::class.java) { checkDownloadResponse(code, emptyMap()) }
            assertThat(error.statusCode).isEqualTo(code)
        }
        checkDownloadResponse(200, emptyMap())
    }

    @Test fun `retry after accepts seconds and dates but cannot overflow`() {
        assertThat(parseDownloadRetryAfter("2")).isEqualTo(2000)
        assertThat(parseDownloadRetryAfter("Thu, 01 Jan 1970 00:00:10 GMT", nowMillis = 1000)).isEqualTo(9000)
        assertThat(parseDownloadRetryAfter("invalid")).isNull()
        assertThat(parseDownloadRetryAfter(Long.MAX_VALUE.toString())).isAtMost(Long.MAX_VALUE)
    }
}
