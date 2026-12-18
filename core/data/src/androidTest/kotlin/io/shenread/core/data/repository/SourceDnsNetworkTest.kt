package io.shenread.core.data.repository

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.data.source.OkHttpHostServices
import io.shenread.core.data.source.RuleSourceParser
import io.shenread.core.data.source.SourceDnsAnswer
import io.shenread.core.model.source.BookSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SourceDnsNetworkTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun policyPersistsConsentNotAddressesAndCanBeDisabledAndRemoved() {
        val domain = "policy-regression.example"
        val repository = SourceDnsRepository(context)
        try {
            repository.approve(
                listOf(SourceDnsCandidate(SourceDnsAnswer(domain, "doh.pub", listOf("8.8.8.8"), 1), "测试源", "发现")),
            )
            val reopened = SourceDnsRepository(context)
            assertTrue(reopened.contains(domain))
            assertFalse(
                context.getSharedPreferences("source-dns-policies", 0).getString("policies", "")!!.contains("8.8.8.8"),
            )
            reopened.setEnabled(domain, false)
            assertFalse(reopened.contains(domain))
            assertFalse(SourceDnsRepository(context).contains(domain))
            reopened.remove(domain)
            assertTrue(SourceDnsRepository(context).policies.value.none { it.domain == domain })
        } finally {
            SourceDnsRepository(context).remove(domain)
        }
    }

    /** Opt-in live diagnosis: does not install policies or alter the user's source table. */
    @Test fun liveBiqugeConnectionFailureCanBeRecoveredAndParsedWithoutConsentSideEffects() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveSourceDns") == "true")
        assertEquals("io.shenread.core.data.test", context.packageName)
        val repository = SourceDnsRepository(context)
        repository.remove("m.biqukun.com") // Clean only this opt-in test's own previous fixture policy.
        val host = OkHttpHostServices(8, null, repository)
        val trace = DiagnosticHost(host, 25, repository)
        val parser = RuleSourceParser(trace)
        val source = BookSource(
            "https://m.biqukun.com",
            "笔趣阁网络诊断",
            ruleExplore = BookSource.ExploreRule(bookList = ".xbk li", name = ".xsm@text", bookUrl = "a@href"),
        )
        trace.beginStage()
        val found = parser.explore(source, "https://m.biqukun.com/sort/1_1/")
        assertTrue("备用解析后未取得有效书单：${trace.stageEvidence}", found.size >= 20)
        trace.finishStage(true, source.name, "发现")
        assertFalse(repository.contains("m.biqukun.com"))
        android.util.Log.i(
            "SourceDnsNetwork",
            "books=${found.size}; evidence=${trace.stageEvidence}; candidates=${trace.verified.keys}",
        )
        if (trace.verified.isNotEmpty()) {
            try {
                // Explicit approval in this isolated library test, never in the user's app storage.
                repository.approve(trace.verified.values.toList())
                val reopened = SourceDnsRepository(context)
                val normalParser = RuleSourceParser(OkHttpHostServices(8, null, reopened))
                val normal = normalParser.explore(source, "https://m.biqukun.com/sort/1_1/")
                assertTrue(normal.size >= 20)
                android.util.Log.i("SourceDnsNetwork", "approved-policy normal request books=${normal.size}")
            } finally {
                repository.remove("m.biqukun.com")
            }
        }
        Unit
    }
}
