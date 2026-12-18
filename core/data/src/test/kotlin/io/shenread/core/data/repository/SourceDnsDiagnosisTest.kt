package io.shenread.core.data.repository

import com.google.common.truth.Truth.assertThat
import io.mockk.*
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.data.source.*
import io.shenread.core.model.source.BookSource
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Test

class SourceDnsDiagnosisTest {
    private val domain = "books.example"
    private val source = BookSource(
        "https://$domain",
        "诊断源",
        searchUrl = "/search",
        ruleSearch = BookSource.SearchRule(bookList = ".book", name = "a@text", bookUrl = "a@href"),
    )
    private val dns = mockk<SourceDnsRepository> {
        every { contains(any()) } returns false
        every { resolve(domain, any(), any()) } returns SourceDnsAnswer(domain, "doh.pub", listOf("8.8.8.8"), 60)
    }
    private val sources = mockk<BookSourceRepository> { coEvery { getSource(source.url) } returns source }
    private val sessions = mockk<SourceSessionRepository> {
        every { variables(any()) } returns emptyMap()
        every { bookVariables(any()) } returns emptyMap()
        justRun { saveBookVariables(any(), any()) }
    }

    private suspend fun check(body: String, initialStatus: Int = 0): Pair<SourceCheckResult, List<RequestSpec>> {
        val requests = mutableListOf<RequestSpec>()
        val host = object : HostServices by mockk<HostServices>(relaxed = true) {
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                requests += spec
                return if (spec.dnsOverrides.isEmpty()) {
                    HttpResult(
                        spec.url,
                        spec.url,
                        null,
                        initialStatus,
                        error = "域名解析失败",
                        failureKind = "DNS",
                        failedHost = domain,
                    )
                } else {
                    HttpResult(spec.url, spec.url, body, 200)
                }
            }
        }
        val repository = SourceDiagnosticsRepository(sources, host, sessions, SourceRateLimiter(), Dispatchers.IO, dns)
        return repository.check(source.url, SourceCheckOptions(stages = setOf(SourceStage.SEARCH))) {} to requests
    }

    @Test fun `successful parsed stage produces a candidate without persisting policy`() = runBlocking {
        val (result, requests) = check("<div class=book><a href='/book/1'>试读书</a></div>")
        assertThat(result.results.single().status).isEqualTo("通过")
        assertThat(result.dnsCandidates.single().answer.domain).isEqualTo(domain)
        assertThat(requests).hasSize(2)
        assertThat(requests[0].timeoutMs).isEqualTo(20_000)
        assertThat(requests[1].timeoutMs).isAtMost(5_000)
        assertThat(requests[1].url).isEqualTo(requests[0].url)
        assertThat(requests[1].headers).isEqualTo(requests[0].headers)
        assertThat(requests[1].dnsOverrides.keys).containsExactly(domain)
        verify(exactly = 0) { dns.approve(any()) }
    }

    @Test fun `HTTP 200 without books never qualifies as recovery`() = runBlocking {
        val (result, requests) = check("<html><title>分类</title><p>暂无记录</p></html>")
        assertThat(requests).hasSize(2)
        assertThat(result.results.single().status).isEqualTo("失败")
        assertThat(result.dnsCandidates).isEmpty()
    }

    @Test fun `captcha with parseable decoy book cannot qualify`() = runBlocking {
        val (result, requests) = check("<title>安全验证</title><div class=book><a href='/login'>验证</a></div>")
        assertThat(requests).hasSize(2)
        assertThat(result.results.single().status).isEqualTo("失败")
        assertThat(result.dnsCandidates).isEmpty()
    }

    @Test fun `HTTP 404 does not trigger alternate DNS`() = runBlocking {
        val (result, requests) = check("", 404)
        assertThat(result.results.single().status).isEqualTo("失败")
        assertThat(requests).hasSize(1)
        verify(exactly = 0) { dns.resolve(any(), any(), any()) }
    }

    @Test fun `resolver failure preserves evidence and no candidate`() = runBlocking {
        every { dns.resolve(any(), any(), any()) } throws java.net.UnknownHostException("备用解析服务连接失败")
        val (result, requests) = check("")
        assertThat(result.dnsCandidates).isEmpty()
        assertThat(requests).hasSize(1)
        assertThat(result.results.single().detail).contains("备用解析服务连接失败")
    }
}
