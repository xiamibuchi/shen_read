package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * 书源限速解析与生效。
 *
 * 不解析正确的后果：要么完全不限速（批量搜索被封 IP），
 * 要么解析失败把所有源卡死。
 */
class SourceRateLimiterTest {

    @Test
    fun `parses millisecond interval`() {
        assertThat(parseIntervalMillis("500ms")).isEqualTo(500)
    }

    @Test
    fun `parses second interval`() {
        assertThat(parseIntervalMillis("1s")).isEqualTo(1000)
    }

    @Test
    fun `parses minute interval`() {
        assertThat(parseIntervalMillis("2m")).isEqualTo(120_000)
    }

    @Test
    fun `parses ratio form as period divided by count`() {
        // 每 1000ms 最多 2 次 → 间隔 500ms
        assertThat(parseIntervalMillis("2/1000ms")).isEqualTo(500)
    }

    @Test
    fun `parses ratio form without unit as milliseconds`() {
        assertThat(parseIntervalMillis("5/2000")).isEqualTo(400)
    }

    @Test
    fun `overflowed ratio with zero count yields null`() {
        assertThat(parseIntervalMillis("0/1000ms")).isNull()
    }

    @Test
    fun `blank and garbage yield null`() {
        assertThat(parseIntervalMillis(null)).isNull()
        assertThat(parseIntervalMillis("")).isNull()
        assertThat(parseIntervalMillis("abc")).isNull()
        assertThat(parseIntervalMillis("100")).isNull()
    }

    @Test
    fun `first request does not wait`() = runTest {
        val limiter = SourceRateLimiter()
        assertThat(limiter.acquire("src", "500ms")).isEqualTo(0)
    }

    @Test
    fun `second request waits for remaining interval`() = runTest {
        val limiter = SourceRateLimiter()
        limiter.acquire("src", "1000ms")
        val wait = limiter.acquire("src", "1000ms")
        assertThat(wait).isGreaterThan(0L)
    }

    @Test
    fun `different sources are limited independently`() = runTest {
        val limiter = SourceRateLimiter()
        limiter.acquire("a", "1000ms")
        // 另一个源不应被 a 的限速影响
        assertThat(limiter.acquire("b", "1000ms")).isEqualTo(0)
    }

    @Test
    fun `no rate means no wait`() = runTest {
        val limiter = SourceRateLimiter()
        limiter.acquire("src", null)
        assertThat(limiter.acquire("src", null)).isEqualTo(0)
    }
}
