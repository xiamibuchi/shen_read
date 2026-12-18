@file:Suppress("MagicNumber")

package io.shenread.core.data.repository

import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.shenread.core.contracts.repository.LanSourceCheck
import io.shenread.core.data.source.SourceCheckResult
import io.shenread.core.data.source.SourceStage
import io.shenread.core.data.source.SourceStageResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class LanSourceTasksTest {
    private val diagnostics = mockk<SourceDiagnosticsRepository>()
    private val sessions = mockk<SourceSessionRepository>(relaxed = true)
    private val request = LanSourceCheck(
        linkedSetOf("https://missing.invalid", "https://working.invalid"),
        stages = setOf("SEARCH"),
    )

    @Test fun oneMissingSourceAndFailedHistoryDoNotDiscardResultsOrStopTheBatch() = runTest {
        coEvery { diagnostics.check("https://missing.invalid", any(), any()) } throws
            IllegalStateException("书源已不存在")
        coEvery { diagnostics.check("https://working.invalid", any(), any()) } returns
            SourceCheckResult(
                "https://working.invalid",
                "有效源",
                listOf(SourceStageResult(SourceStage.SEARCH, "通过", "找到图书", 1)),
            )
        every { sessions.saveCheck("https://working.invalid", any()) } throws IOException("storage full")
        val tasks = LanSourceTasks(diagnostics, sessions, StandardTestDispatcher(testScheduler))
        try {
            val initial = tasks.check("alice", request)
            runCurrent()
            val completed = tasks.get("alice", initial.id)
            assertThat(completed.state).isEqualTo("completed")
            assertThat(completed.error).contains("历史保存失败")
            val rows = completed.result?.get("checks") as List<*>
            assertThat(rows).hasSize(2)
            val missing = rows[0] as Map<*, *>
            val stages = missing["results"] as List<*>
            assertThat((stages.single() as Map<*, *>)["detail"].toString()).contains("书源已不存在")
            assertThat((rows[1] as Map<*, *>)["historyError"].toString()).contains("storage full")
            coVerify(exactly = 1) { diagnostics.check("https://working.invalid", any(), any()) }
            rejected { tasks.get("bob", initial.id) }
            rejected { tasks.cancel("bob", initial.id) }
        } finally {
            tasks.cancelAll(null)
        }
    }

    @Test fun stoppingDuringInitialDispatchCannotMissTheRegisteredLazyJob() = runTest {
        val delegate = StandardTestDispatcher(testScheduler)
        lateinit var tasks: LanSourceTasks
        var intercept = true
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (intercept) {
                    intercept = false
                    tasks.cancelAll(null)
                }
                delegate.dispatch(context, block)
            }
        }
        tasks = LanSourceTasks(diagnostics, sessions, dispatcher)
        val initial = tasks.check("alice", request)
        runCurrent()
        assertThat(tasks.get("alice", initial.id).state).isEqualTo("cancelled")
        coVerify(exactly = 0) { diagnostics.check(any(), any(), any()) }
        rejected { tasks.check("alice", request) }
        tasks.activate(null)
        tasks.cancelAll("alice")
        rejected { tasks.check("alice", request) }
        tasks.activate("alice")
        val resumed = tasks.check("alice", request)
        assertThat(resumed.state).isEqualTo("running")
        tasks.cancelAll(null)
        runCurrent()
    }

    @Test fun cancelledJobsStillReserveCapacityUntilActualProviderCleanupFinishes() = runTest {
        val release = CompletableDeferred<Unit>()
        coEvery { diagnostics.check(any(), any(), any()) } coAnswers {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { release.await() }
            }
        }
        val tasks = LanSourceTasks(diagnostics, sessions, StandardTestDispatcher(testScheduler))
        try {
            val first = tasks.check("alice", request)
            val second = tasks.check("alice", request)
            runCurrent()
            tasks.cancel("alice", first.id)
            tasks.cancel("alice", second.id)
            runCurrent()
            rejected { tasks.check("alice", request) }
            rejected { tasks.check("bob", request) }
            release.complete(Unit)
            runCurrent()
            assertThat(tasks.check("bob", request).state).isEqualTo("running")
        } finally {
            release.complete(Unit)
            tasks.cancelAll(null)
            runCurrent()
        }
    }

    @Test fun concurrentRequestsAtomicallyEnforceTwoGlobalAndTwoPerPeerReservations() = runTest {
        val entered = AtomicInteger()
        coEvery { diagnostics.check(any(), any(), any()) } coAnswers {
            entered.incrementAndGet()
            awaitCancellation()
        }
        val tasks = LanSourceTasks(diagnostics, sessions, Dispatchers.Default)
        val workers = Executors.newFixedThreadPool(12)
        val ready = CountDownLatch(12)
        val start = CountDownLatch(1)
        try {
            val calls = (0 until 12).map { index ->
                workers.submit<Boolean> {
                    ready.countDown()
                    check(start.await(5, TimeUnit.SECONDS))
                    runCatching { tasks.check("peer-${index % 2}", request) }.isSuccess
                }
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue()
            start.countDown()
            assertThat(calls.count { it.get(5, TimeUnit.SECONDS) }).isEqualTo(2)
            withContext(Dispatchers.Default) { withTimeout(5000) { while (entered.get() < 2) delay(10) } }
            assertThat(entered.get()).isEqualTo(2)
        } finally {
            start.countDown()
            tasks.cancelAll(null)
            workers.shutdownNow()
        }
    }

    private fun rejected(block: () -> Unit) {
        val error = runCatching(block).exceptionOrNull()
        assertThat(error is IllegalArgumentException || error is IllegalStateException).isTrue()
    }
}
