@file:Suppress("MagicNumber")

package io.shenread.core.data.repository

import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.shenread.core.contracts.repository.SourceBackupRepository
import io.shenread.core.model.source.SourceBackupEntry
import io.shenread.core.model.source.SourceBackupPreview
import io.shenread.core.model.source.SourceBackupRestoreResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class LanSourceImportsTest {
    @get:Rule val temporary = TemporaryFolder()
    private val backups = mockk<SourceBackupRepository>()
    private val json = """{"bookSourceUrl":"https://source.invalid","bookSourceName":"规则"}"""
    private fun prepared() = SourceBackupPreview(
        UUID.randomUUID().toString(),
        1,
        listOf(SourceBackupEntry("规则", "https://source.invalid", false, false)),
    )

    @Test fun concurrentPreviewsCannotPassTheQuotaWhileAnotherPreparationSuspends() = runTest {
        val gate = CompletableDeferred<Unit>()
        coEvery { backups.prepare(any()) } coAnswers {
            gate.await()
            prepared()
        }
        val imports = LanSourceImports(temporary.newFolder(), backups)
        val pending = (0..32).map { async { runCatching { imports.prepare("alice", json) } } }
        runCurrent()
        coVerify(exactly = 1) { backups.prepare(any()) }
        gate.complete(Unit)
        val results = pending.awaitAll()
        assertThat(results.count { it.isSuccess }).isEqualTo(32)
        assertThat(results.single { it.isFailure }.exceptionOrNull()?.message).contains("预览过多")
        coVerify(exactly = 32) { backups.prepare(any()) }
    }

    @Test fun simultaneousCommitConsumesOnePreviewExactlyOnceAndReportsTheSecondAsUsed() = runTest {
        coEvery { backups.prepare(any()) } coAnswers { prepared() }
        val gate = CompletableDeferred<Unit>()
        coEvery { backups.restore(any(), any()) } coAnswers {
            gate.await()
            SourceBackupRestoreResult(1, 0, "safe")
        }
        val imports = LanSourceImports(temporary.newFolder(), backups)
        val preview = imports.prepare("alice", json)
        val first = async { runCatching { imports.commit("alice", preview.id, false) } }
        val second = async { runCatching { imports.commit("alice", preview.id, true) } }
        runCurrent()
        coVerify(exactly = 1) { backups.restore(any(), any()) }
        gate.complete(Unit)
        val results = listOf(first.await(), second.await())
        assertThat(results.count { it.isSuccess }).isEqualTo(1)
        assertThat(results.single { it.isFailure }.exceptionOrNull()?.message).contains("已使用")
        coVerify(exactly = 1) { backups.restore(any(), any()) }
    }

    @Test fun anotherPeerCannotConsumeAPreviewAndExpiredPreviewsAreDiscardedWithoutRestore() = runTest {
        var now = 0L
        coEvery { backups.prepare(any()) } coAnswers { prepared() }
        coEvery { backups.discard(any()) } returns Unit
        val imports = LanSourceImports(temporary.newFolder(), backups) { now }
        val preview = imports.prepare("alice", json)
        val wrongOwner = runCatching { imports.commit("bob", preview.id, true) }.exceptionOrNull()
        assertThat(wrongOwner).isInstanceOf(IllegalStateException::class.java)
        coVerify(exactly = 0) { backups.discard(any()) }
        now = 30 * 60 * 1000L + 1
        val expired = runCatching { imports.commit("alice", preview.id, true) }.exceptionOrNull()
        assertThat(expired?.message).contains("已过期")
        coVerify(exactly = 1) { backups.discard(any()) }
        coVerify(exactly = 0) { backups.restore(any(), any()) }
    }
}
