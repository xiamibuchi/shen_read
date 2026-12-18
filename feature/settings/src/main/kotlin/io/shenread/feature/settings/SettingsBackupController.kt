package io.shenread.feature.settings

import io.shenread.core.contracts.repository.BookExportRepository
import io.shenread.core.model.book.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

/** One restore owns one checked archive until confirmation, cancellation or screen cleanup. */
internal class SettingsBackupController(
    private val scope: CoroutineScope,
    private val exports: BookExportRepository,
    private val message: suspend (String) -> Unit,
) {
    val busy = MutableStateFlow(false)
    val refreshing = MutableStateFlow(false)
    val preview = MutableStateFlow<ReadingBackupPreview?>(null)
    val history = MutableStateFlow<List<BookBackupHistory>>(emptyList())
    private var job: Job? = null
    private val cleanupJob = SupervisorJob()
    private val cleanupScope = CoroutineScope(cleanupJob + Dispatchers.IO)

    fun refresh() {
        if (busy.value) return
        refreshing.value = true
        work {
            try {
                history.value = exports.backupHistory()
            } finally {
                refreshing.value = false
            }
        }
    }
    fun prepare(uri: String) = work {
        discard()
        preview.value = exports.prepareReadingBackup(uri)
    }
    fun prepareHistory(id: String) = work {
        discard()
        preview.value = exports.prepareBackupHistory(id)
    }
    fun exportHistory(id: String, uri: String) = work {
        exports.exportBackupHistory(id, uri)
        message("安全副本已导出")
    }
    fun restore(
        appearance: Boolean = false,
        mode: BookBackupRestoreMode? = null,
        target: BookId? = null,
        options: BookReadingRestoreOptions? = null,
    ) = work {
        val selected = requireNotNull(preview.value) { "请重新选择备份文件" }
        preview.value = null
        try {
            if (options != null) {
                exports.restoreReadingDataSelected(selected.token, target, options)
            } else if (target != null && mode != null) {
                exports.restoreReadingDataTo(selected.token, target, mode)
            } else if (mode == null) {
                exports.restoreReadingBackup(selected.token, appearance)
            } else {
                exports.restoreReadingData(selected.token, mode)
            }
            history.value = exports.backupHistory()
            message(if (mode == null) "图书备份已恢复" else "阅读数据已恢复，原记录已保存为安全副本")
        } finally {
            withContext(NonCancellable) { exports.discardReadingBackup(selected.token) }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun work(action: suspend () -> Unit) {
        if (busy.value) return
        busy.value = true
        job = scope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                message("备份操作失败：" + (error.message ?: "请重试"))
            } finally {
                busy.value = false
            }
        }
    }

    fun cancel() {
        job?.cancel()
        val selected = preview.value
        preview.value = null
        if (selected != null) cleanupScope.launch { exports.discardReadingBackup(selected.token) }
    }
    fun close() {
        cancel()
        cleanupJob.complete()
    }
    private suspend fun discard() {
        val selected = preview.value
        preview.value = null
        if (selected != null) exports.discardReadingBackup(selected.token)
    }
}
