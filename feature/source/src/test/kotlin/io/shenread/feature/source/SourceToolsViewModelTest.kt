package io.shenread.feature.source

import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.shenread.core.data.repository.SourceDiagnosticsRepository
import io.shenread.core.data.repository.SourceDnsRepository
import io.shenread.core.data.repository.SourceSessionRepository
import io.shenread.core.data.source.SourceCheckOptions
import io.shenread.core.data.source.SourceCheckResult
import io.shenread.core.data.source.SourceStage
import io.shenread.core.data.source.SourceStageResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SourceToolsViewModelTest {
    private val diagnostics = mockk<SourceDiagnosticsRepository>()
    private val sessions = mockk<SourceSessionRepository>(relaxed = true) {
        every { checkStates } returns MutableStateFlow(emptyMap())
        every { checkHistory(any()) } returns ""
    }
    private val dns = mockk<SourceDnsRepository> {
        every { policies } returns MutableStateFlow(emptyList())
    }

    private fun result(url: String, status: String) = SourceCheckResult(
        url,
        url,
        listOf(SourceStageResult(SourceStage.SEARCH, status, "检查结果", 1)),
    )

    @Test fun cancellingABatchAndCancellingARetryPreservePreviouslyCompletedResults() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val vm = SourceToolsViewModel(diagnostics, sessions, dispatcher, dns)
        try {
            coEvery { diagnostics.check("good", any(), any()) } returns result("good", "通过")
            coEvery { diagnostics.check("bad", any(), any()) } returns result("bad", "失败")
            coEvery { diagnostics.check("pending", any(), any()) } coAnswers { awaitCancellation() }
            vm.open(SourceTool.CHECK, linkedSetOf("good", "bad", "pending"))
            runCurrent()
            val options = SourceCheckOptions(stages = setOf(SourceStage.SEARCH))
            vm.check(options)
            runCurrent()
            vm.stop()
            runCurrent()
            assertThat(vm.checks.value.map { it.url }).containsExactly("good", "bad")
            assertThat(vm.running.value).isFalse()

            coEvery { diagnostics.check("bad", any(), any()) } coAnswers { awaitCancellation() }
            vm.check(options, onlyFailed = true)
            runCurrent()
            vm.stop()
            runCurrent()
            assertThat(vm.checks.value.map { it.url }).containsExactly("good", "bad")

            coEvery { diagnostics.check("bad", any(), any()) } returns result("bad", "通过")
            vm.check(options, onlyFailed = true)
            runCurrent()
            assertThat(vm.checks.value.map { it.results.single().status }).containsExactly("通过", "通过")
            coVerify(exactly = 1) { diagnostics.check("good", any(), any()) }
            coVerify(exactly = 1) { diagnostics.check("pending", any(), any()) }
        } finally {
            vm.close()
            runCurrent()
            Dispatchers.resetMain()
        }
    }

    @Test fun selectingFailuresDoesNotIncludeSourcesAwaitingInteractiveDiscovery() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val vm = SourceToolsViewModel(diagnostics, sessions, dispatcher, dns)
        try {
            coEvery { diagnostics.check("interactive", any(), any()) } returns result("interactive", "待交互")
            coEvery { diagnostics.check("bad", any(), any()) } returns result("bad", "失败")
            vm.open(SourceTool.CHECK, linkedSetOf("interactive", "bad"))
            runCurrent()
            vm.check(SourceCheckOptions(stages = setOf(SourceStage.EXPLORE)))
            runCurrent()
            vm.selectFailed()
            runCurrent()
            assertThat(vm.failedSelection.first()).containsExactly("bad")
            assertThat(vm.target.value).isNull()
        } finally {
            vm.close()
            runCurrent()
            Dispatchers.resetMain()
        }
    }
}
