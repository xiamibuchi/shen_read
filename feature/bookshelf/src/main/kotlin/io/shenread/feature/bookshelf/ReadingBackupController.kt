package io.shenread.feature.bookshelf

import io.shenread.core.contracts.repository.BookExportRepository
import io.shenread.core.model.book.BookBackupRestoreMode
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ReadingBackupPreview
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

/** Preparation owns a temporary token until confirmation, dismissal or ViewModel cleanup. */
internal class ReadingBackupController(
    private val scope: CoroutineScope,
    private val exports: BookExportRepository?,
    private val success: suspend () -> Unit,
    private val message: (String) -> Unit,
) {
    val busy = MutableStateFlow(false)
    val preview = MutableStateFlow<ReadingBackupPreview?>(null)
    private var job: Job? = null
    private val cleanupJob = SupervisorJob()
    private val cleanupScope = CoroutineScope(cleanupJob + Dispatchers.IO)

    fun prepare(uri: String) = work {
        discard()
        preview.value = requireNotNull(exports).prepareReadingBackup(uri)
    }

    fun restore(appearance: Boolean) = work {
        val selected = requireNotNull(preview.value) { "请重新选择备份文件" }
        preview.value = null
        try {
            requireNotNull(exports).restoreReadingBackup(selected.token, appearance)
            success()
            message("阅读备份已恢复，可从书架继续阅读")
        } finally {
            withContext(NonCancellable) { exports?.discardReadingBackup(selected.token) }
        }
    }

    fun restoreExisting(mode: BookBackupRestoreMode) = work {
        val selected = requireNotNull(preview.value) { "请重新选择备份文件" }
        preview.value = null
        try {
            requireNotNull(exports).restoreReadingData(selected.token, mode)
            success()
            message("阅读数据已恢复，原记录已保存到设置中的安全副本")
        } finally {
            withContext(NonCancellable) { exports?.discardReadingBackup(selected.token) }
        }
    }

    fun restoreTarget(target: BookId, mode: BookBackupRestoreMode) = work {
        val selected = requireNotNull(preview.value) { "请重新选择备份文件" }
        preview.value = null
        try {
            requireNotNull(exports).restoreReadingDataTo(selected.token, target, mode)
            success()
            message("已恢复到所选图书；原阅读数据已保存为安全副本")
        } finally {
            withContext(NonCancellable) { exports?.discardReadingBackup(selected.token) }
        }
    }

    fun restoreSelected(target: BookId?, options: io.shenread.core.model.book.BookReadingRestoreOptions) = work {
        val selected = requireNotNull(preview.value) { "请重新选择备份文件" }
        preview.value = null
        try {
            requireNotNull(exports).restoreReadingDataSelected(selected.token, target, options)
            success()
            message("所选阅读数据已恢复；未勾选项目已保留，原记录已保存为安全副本")
        } finally {
            withContext(NonCancellable) { exports?.discardReadingBackup(selected.token) }
        }
    }

    @Suppress("TooGenericExceptionCaught") // Display provider errors; keep cancellation observable.
    private fun work(action: suspend () -> Unit) {
        if (busy.value) return
        busy.value = true
        job = scope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                message("恢复已取消")
                throw error
            } catch (error: Exception) {
                message("读取或恢复备份失败：" + (error.message ?: "请重新选择文件后重试"))
            } finally {
                busy.value = false
            }
        }
    }

    fun cancel() {
        job?.cancel()
        val selected = preview.value
        preview.value = null
        selected?.let { cleanupScope.launch { exports?.discardReadingBackup(it.token) } }
    }

    fun close() {
        cancel()
        cleanupJob.complete()
    }

    private suspend fun discard() {
        val selected = preview.value
        preview.value = null
        selected?.let { exports?.discardReadingBackup(it.token) }
    }
}
