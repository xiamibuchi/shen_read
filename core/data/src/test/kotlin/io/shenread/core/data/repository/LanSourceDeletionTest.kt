@file:Suppress("MagicNumber")

package io.shenread.core.data.repository

import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.SourceBackupRepository
import io.shenread.core.model.source.SourceBackupFile
import kotlinx.coroutines.test.runTest
import org.junit.Test

class LanSourceDeletionTest {
    private val sources = mockk<BookSourceRepository>()
    private val backups = mockk<SourceBackupRepository>()
    private val selected = setOf("https://source.invalid")
    private val original = """[{"bookSourceUrl":"https://source.invalid","bookSourceName":"原规则","enabled":true}]"""
    private val deletion = LanSourceDeletion(sources, backups)

    @Test fun phoneEditsAfterSnapshotOrBackupRejectDeletionWithoutLosingTheNewRules() = runTest {
        var current = original
        var transaction = false
        coEvery { sources.exportSelected(selected) } coAnswers { current }
        coEvery { backups.create() } coAnswers {
            check(!transaction)
            current = original.replace("原规则", "手机新规则")
            SourceBackupFile("backup", 1, 1)
        }
        val error = runCatching {
            deletion.delete(selected) { action ->
                transaction = true
                try {
                    action()
                } finally {
                    transaction = false
                }
            }
        }.exceptionOrNull()
        assertThat(error).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(error?.message).contains("已变化")
        assertThat(current).contains("手机新规则")
        coVerify(exactly = 0) { sources.delete(any<Set<String>>()) }
        coVerify(exactly = 1) { backups.create() }
    }

    @Test fun unchangedSelectedRulesAreDeletedOnlyInsideTransactionAfterTheSafetyBackup() = runTest {
        var transaction = false
        var backedUp = false
        coEvery { sources.exportSelected(selected) } returns original
        coEvery { backups.create() } coAnswers {
            check(!transaction)
            backedUp = true
            SourceBackupFile("backup", 1, 1)
        }
        coEvery { sources.delete(selected) } coAnswers { check(transaction && backedUp) }
        deletion.delete(selected) { action ->
            transaction = true
            try {
                action()
            } finally {
                transaction = false
            }
        }
        coVerify(exactly = 1) { sources.delete(selected) }
    }

    @Test fun missingSelectionsFailBeforeCreatingTheSafetyBackup() = runTest {
        coEvery { sources.exportSelected(selected) } returns "[]"
        val error = runCatching { deletion.delete(selected) { it() } }.exceptionOrNull()
        assertThat(error).isInstanceOf(IllegalArgumentException::class.java)
        coVerify(exactly = 0) { backups.create() }
        coVerify(exactly = 0) { sources.delete(any<Set<String>>()) }
    }
}
