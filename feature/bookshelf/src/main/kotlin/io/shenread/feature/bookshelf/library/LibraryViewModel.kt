// Display individual source, account and storage errors; propagate cancellation.
@file:Suppress("TooGenericExceptionCaught")

package io.shenread.feature.bookshelf.library

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.data.repository.RemoteLibraryRepository
import io.shenread.core.model.book.BookUrlMode
import io.shenread.core.model.book.LibraryEntry
import io.shenread.core.model.book.LibraryServer
import io.shenread.core.model.book.LibraryTaskState
import io.shenread.core.model.book.LocalPublicationPreview
import io.shenread.sync.work.LibraryWorkQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

internal data class LibraryBrowseState(
    val serverId: String? = null,
    val path: String = "",
    val entries: List<LibraryEntry> = emptyList(),
    val busy: Boolean = false,
    val error: String? = null,
    val query: String = "",
    val sort: Int = 0,
    val ascending: Boolean = true,
    val selection: Set<String> = emptySet(),
)

@HiltViewModel
internal class LibraryViewModel @Inject constructor(
    private val library: RemoteLibraryRepository,
    private val queue: LibraryWorkQueue,
    private val saved: SavedStateHandle,
    private val intake: io.shenread.core.domain.usecase.BookIntakeCoordinator,
) : ViewModel() {
    val servers = library.accounts.servers
    val tasks = library.tasks.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val links = library.links.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val input = saved.getStateFlow("library-url-input", "")
    val urlMode = saved.getStateFlow("library-url-mode", BookUrlMode.AUTO)
    private val mutable = MutableStateFlow(
        LibraryBrowseState(
            serverId = saved["library-server"],
            path = saved["library-path"] ?: "",
        ),
    )
    val browse = mutable.asStateFlow()
    private val messages = MutableStateFlow<String?>(null)
    val message = messages.asStateFlow()
    private val previewState = MutableStateFlow<LocalPublicationPreview.Text?>(null)
    val preview = previewState.asStateFlow()
    private val previewBusy = MutableStateFlow(false)
    val encodingBusy = previewBusy.asStateFlow()
    private var previewTask: String? = null
    private var previewEncoding: String? = null
    private val archiveState = MutableStateFlow<Pair<String, List<String>>?>(null)
    val archive = archiveState.asStateFlow()
    private var browseJob: Job? = null

    init {
        if (mutable.value.serverId != null) refresh()
    }

    fun input(value: String) {
        saved["library-url-input"] = value
    }
    fun mode(value: BookUrlMode) {
        saved["library-url-mode"] = value
    }
    fun clearMessage() {
        messages.value = null
    }
    fun query(value: String) {
        mutable.value = mutable.value.copy(query = value)
    }
    fun sort() {
        mutable.value = mutable.value.copy(sort = (mutable.value.sort + 1) % 3)
    }
    fun direction() {
        mutable.value = mutable.value.copy(ascending = !mutable.value.ascending)
    }

    fun select(server: String) {
        saved["library-server"] = server
        saved["library-path"] = ""
        mutable.value = LibraryBrowseState(serverId = server)
        refresh()
    }

    fun enter(path: String) {
        saved["library-path"] = path
        mutable.value = mutable.value.copy(path = path, entries = emptyList(), query = "", selection = emptySet())
        refresh()
    }
    fun up() {
        enter(mutable.value.path.trimEnd('/').substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" })
    }

    fun refresh() {
        val server = mutable.value.serverId ?: return
        val path = mutable.value.path
        browseJob?.cancel()
        mutable.value = mutable.value.copy(busy = true, error = null, selection = emptySet())
        browseJob = viewModelScope.launch {
            try {
                val entries = library.browse(server, path)
                mutable.value = mutable.value.copy(entries = entries, busy = false)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutable.value =
                    mutable.value.copy(busy = false, entries = emptyList(), error = error.message ?: "书库连接失败")
            }
        }
    }

    fun toggle(path: String) {
        val old = mutable.value.selection
        mutable.value = mutable.value.copy(selection = if (path in old) old - path else old + path)
    }
    fun selectAll(paths: Set<String>) {
        mutable.value =
            mutable.value.copy(selection = if (mutable.value.selection.containsAll(paths)) emptySet() else paths)
    }

    fun addUrls() = action {
        val ids = library.enqueueUrls(input.value, urlMode.value)
        queue.schedule(ids)
        messages.value = "已提交 ${ids.size} 个网址，可在下方或下载管理查看结果"
    }

    fun download(entries: List<LibraryEntry>, update: Boolean = false) = action {
        val server = requireNotNull(mutable.value.serverId)
        val ids = library.enqueue(server, entries, update)
        queue.schedule(ids)
        mutable.value = mutable.value.copy(selection = emptySet())
        messages.value = "已提交 ${ids.size} 个任务，离开页面后继续处理"
    }

    fun retry(id: String) = action {
        val task = tasks.value.firstOrNull { it.id == id }
        if (task?.workConflict == true && task.state == LibraryTaskState.WAITING_INPUT) {
            library.resolveConflict(id, intake::choose)
        } else {
            queue.retry(id)
        }
    }
    fun cancel(id: String) = action { queue.cancel(id) }
    fun pause(id: String) = action { queue.pause(id) }
    fun retryFailures() = action {
        tasks.value.filter { it.state == LibraryTaskState.FAILED }.forEach { queue.retry(it.id) }
    }

    fun saveServer(server: LibraryServer, password: String?, done: () -> Unit) = action {
        withContext(Dispatchers.IO) { library.accounts.save(server, password) }
        done()
        select(server.id)
    }
    fun deleteServer(id: String) = action {
        withContext(Dispatchers.IO) { library.accounts.delete(id) }
        if (mutable.value.serverId == id) {
            browseJob?.cancel()
            saved["library-server"] = null
            mutable.value = LibraryBrowseState()
        }
    }

    suspend fun uploadChoices() = library.uploadChoices()
    suspend fun originalName(id: String) = library.originalName(id)
    fun upload(book: String, name: String, overwrite: Boolean, done: () -> Unit) = action {
        val state = mutable.value
        val id = library.enqueueUpload(requireNotNull(state.serverId), state.path, book, name, overwrite)
        queue.schedule(listOf(id))
        done()
        messages.value = "已加入上传任务"
    }

    fun showEncoding(id: String, encoding: String? = null) = action {
        if (previewBusy.value) return@action
        previewBusy.value = true
        try {
            previewState.value = library.encodingPreview(id, encoding)
            previewTask = id
            previewEncoding = encoding
        } finally {
            previewBusy.value = false
        }
    }
    fun encoding(value: String?) {
        previewTask?.let { showEncoding(it, value) }
    }
    fun confirmEncoding() = action {
        val id = previewTask ?: return@action
        val charset = previewEncoding ?: previewState.value?.value?.charset ?: return@action
        queue.retry(id, charset)
        dismissEncoding()
    }
    fun dismissEncoding() {
        previewTask = null
        previewState.value = null
        previewEncoding = null
    }

    fun showArchive(id: String) = action { archiveState.value = id to library.archiveChoices(id) }
    fun dismissArchive() {
        archiveState.value = null
    }
    fun selectArchive(names: Set<String>) = action {
        val id = archiveState.value?.first ?: return@action
        queue.schedule(library.selectArchive(id, names))
        dismissArchive()
    }

    private fun action(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                messages.value = error.message ?: "操作失败，请重试"
            }
        }
    }
}
