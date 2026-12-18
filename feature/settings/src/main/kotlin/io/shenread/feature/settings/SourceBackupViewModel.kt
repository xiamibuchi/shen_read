package io.shenread.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.contracts.repository.ProgressSyncRepository
import io.shenread.core.contracts.repository.SourceBackupRepository
import io.shenread.core.model.source.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SourceBackupUiState(
    val busy: Boolean = false,
    val message: String = "",
    val history: List<SourceBackupFile> = emptyList(),
    val destination: SourceBackupDestination? = null,
    val remote: List<RemoteSourceBackup> = emptyList(),
    val preview: SourceBackupPreview? = null,
)

@HiltViewModel
class SourceBackupViewModel @Inject constructor(
    private val repository: SourceBackupRepository,
    progress: ProgressSyncRepository,
) : ViewModel() {
    private val mutable = MutableStateFlow(SourceBackupUiState())
    val state = mutable.asStateFlow()
    private val exports = MutableSharedFlow<String>()
    val exportRequests = exports.asSharedFlow()
    init {
        refresh()
        viewModelScope.launch { progress.settings.collectLatest { refreshConnection() } }
    }
    fun refresh() = work { reload() }
    fun createLocal() = work {
        val file = repository.create()
        reload()
        exports.emit(file.id)
        message("书源本机副本已保存，可继续另存到文件")
    }
    fun requestExport(id: String) = work { exports.emit(id) }
    fun export(id: String, uri: String) = work {
        repository.export(id, uri)
        message("书源备份已导出")
    }
    fun prepare(uri: String) = work { preview(repository.prepare(uri)) }
    fun prepareLocal(id: String) = work { preview(repository.prepareLocal(id)) }
    fun prepareRemote(file: RemoteSourceBackup) = work { preview(repository.prepareRemote(file)) }
    fun dismiss() = work {
        mutable.value.preview?.let { repository.discard(it.id) }
        mutable.update { it.copy(preview = null, message = "") }
    }
    fun restore(mode: SourceBackupRestoreMode) = work {
        val selected = requireNotNull(mutable.value.preview)
        val result = try {
            repository.restore(selected.id, mode)
        } finally {
            reload()
        }
        mutable.update { it.copy(preview = null) }
        message("书源恢复完成：新增 ${result.added}，更新 ${result.updated}；本机其他书源已保留")
    }
    fun refreshRemote(space: String) = work {
        val files = repository.listRemote(space)
        mutable.update { if (it.destination?.space == space) it.copy(remote = files) else it }
        message("云端共有 ${files.size} 份书源备份")
    }
    fun createRemote(space: String) = work {
        val file = repository.create()
        reload()
        upload(file.id, space)
    }
    fun uploadExisting(id: String, space: String) = work { upload(id, space) }
    private suspend fun upload(id: String, space: String) {
        message("正在上传书源备份；本机副本已保留")
        repository.upload(id, space)
        val files = repository.listRemote(space)
        mutable.update { if (it.destination?.space == space) it.copy(remote = files) else it }
        message("书源备份已上传并校验")
    }
    private suspend fun preview(value: SourceBackupPreview) {
        mutable.value.preview?.let { repository.discard(it.id) }
        mutable.update { it.copy(preview = value) }
    }
    private suspend fun reload() {
        val destination = repository.destination()
        val history = repository.history()
        mutable.update {
            it.copy(
                history = history,
                destination = destination,
                remote = if (it.destination?.space == destination.space) it.remote else emptyList(),
            )
        }
    }
    private fun message(text: String) {
        mutable.update { it.copy(message = text) }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun refreshConnection() {
        try {
            reload()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            message("无法读取书源备份状态，请重新进入设置重试")
        }
    }

    @Suppress("TooGenericExceptionCaught") // Never show raw HTTP bodies, paths or cloud credentials.
    private fun work(action: suspend () -> Unit) {
        if (mutable.value.busy) return
        mutable.update { it.copy(busy = true, message = "") }
        viewModelScope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                message(
                    if (error is IllegalArgumentException) {
                        error.message ?: "书源备份校验失败，请重新选择"
                    } else {
                        "书源备份操作失败，请检查文件或云盘连接后重试；已保存的本机副本仍可使用"
                    },
                )
            } finally {
                mutable.update { it.copy(busy = false) }
            }
        }
    }
}
