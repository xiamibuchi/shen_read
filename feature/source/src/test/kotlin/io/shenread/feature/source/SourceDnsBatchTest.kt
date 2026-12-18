package io.shenread.feature.source

import com.google.common.truth.Truth.assertThat
import io.mockk.*
import io.shenread.core.data.repository.*
import io.shenread.core.data.source.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SourceDnsBatchTest {
    private val dispatcher = StandardTestDispatcher()
    private val diagnostics = mockk<SourceDiagnosticsRepository>()
    private val sessions = mockk<SourceSessionRepository>(relaxed = true)
    private val dns = mockk<SourceDnsRepository>(relaxed = true) {
        every { policies } returns MutableStateFlow(emptyList())
    }

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
    }

    @After fun cleanup() {
        Dispatchers.resetMain()
    }
    private fun candidate(name: String) =
        SourceDnsCandidate(SourceDnsAnswer("books.example", "doh.pub", listOf("8.8.8.8"), 60), name, "搜索")
    private fun result(url: String) = SourceCheckResult(
        url,
        url,
        listOf(SourceStageResult(SourceStage.SEARCH, "通过", "有效书单", 10)),
        dnsCandidates = listOf(candidate(url)),
    )

    @Test fun `batch collects deduplicated domains and never approves before explicit selection`() = runTest(
        dispatcher,
    ) {
        coEvery { diagnostics.check(any(), any(), any()) } coAnswers {
            delay(100)
            result(firstArg())
        }
        val vm = SourceToolsViewModel(diagnostics, sessions, dispatcher, dns)
        vm.open(SourceTool.CHECK, linkedSetOf("source-a", "source-b"))
        advanceUntilIdle()
        vm.check(SourceCheckOptions())
        runCurrent()
        assertThat(vm.running.value).isTrue()
        advanceTimeBy(101)
        runCurrent()
        assertThat(vm.running.value).isTrue() // The UI does not prompt while the second source is running.
        assertThat(vm.dnsCandidates.value).hasSize(1)
        advanceUntilIdle()
        assertThat(vm.running.value).isFalse()
        assertThat(vm.checks.value).hasSize(2)
        assertThat(vm.dnsCandidates.value.single().sourceName).contains("source-a")
        assertThat(vm.dnsCandidates.value.single().sourceName).contains("source-b")
        verify(exactly = 0) { dns.approve(any()) }
        vm.approveDns(setOf("books.example"))
        advanceUntilIdle()
        verify(exactly = 1) { dns.approve(match { it.size == 1 && it.single().answer.domain == "books.example" }) }
        assertThat(vm.dnsCandidates.value).isEmpty()
        vm.close()
    }

    @Test fun `stopping a batch retains finished candidates without persisting them`() = runTest(dispatcher) {
        coEvery { diagnostics.check("source-a", any(), any()) } returns result("source-a")
        coEvery { diagnostics.check("source-b", any(), any()) } coAnswers {
            delay(10000)
            result("source-b")
        }
        val vm = SourceToolsViewModel(diagnostics, sessions, dispatcher, dns)
        vm.open(SourceTool.CHECK, linkedSetOf("source-a", "source-b"))
        advanceUntilIdle()
        vm.check(SourceCheckOptions())
        runCurrent()
        assertThat(vm.checks.value).hasSize(1)
        vm.stop()
        runCurrent()
        assertThat(vm.running.value).isFalse()
        assertThat(vm.dnsCandidates.value.single().sourceName).isEqualTo("source-a")
        verify(exactly = 0) { dns.approve(any()) }
        vm.close()
    }
}
