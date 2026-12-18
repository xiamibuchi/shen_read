package io.shenread.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.contracts.repository.LanProgressBook
import io.shenread.core.contracts.repository.LanProgressLink
import io.shenread.core.contracts.repository.LanProgressSnapshot
import io.shenread.core.contracts.repository.LanTransferDecision
import io.shenread.core.contracts.repository.WebBook
import io.shenread.core.lan.LanHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class LanProgressSettingsState(
    val links: List<LanProgressLink> = emptyList(),
    val deviceId: String? = null,
    val localBooks: List<LanProgressBook> = emptyList(),
    val remoteBooks: List<LanProgressBook> = emptyList(),
    val loading: Boolean = false,
    val candidateLink: LanProgressLink? = null,
    val snapshot: LanProgressSnapshot? = null,
    val error: String? = null,
)

data class LanPairTarget(val name: String, val endpoint: String, val requiresPassword: Boolean)

@HiltViewModel
@Suppress("TooManyFunctions") // One facade per settings page keeps dialog state next to its host actions.
class LanSettingsViewModel @Inject constructor(private val host: LanHost) : ViewModel() {
    val status = host.status
    private val bookState = MutableStateFlow<List<WebBook>>(emptyList())
    val books = bookState.asStateFlow()
    private val progressState = MutableStateFlow(LanProgressSettingsState())
    val readingProgress = progressState.asStateFlow()
    private val pairState = MutableStateFlow<LanPairTarget?>(null)
    val pairTarget = pairState.asStateFlow()
    fun refresh() = action {
        host.refresh()
        refreshProgress()
    }
    fun rename(name: String) = action { host.rename(name) }
    fun renamePeer(id: String, name: String) = action { host.renamePeer(id, name) }
    fun reorderPeers(ids: List<String>) = action { host.reorderPeers(ids) }
    fun revoke(id: String) = action { host.revoke(id) }
    fun deviceAction(operation: String, id: String? = null) = action { host.deviceAction(operation, id) }
    fun pair() = action { host.openPairing() }
    fun setPairingPassword(password: String?) = action { host.setPairingPassword(password) }

    /** Reads the other device so the pairing dialog knows whether it asks for a password. */
    @Suppress("TooGenericExceptionCaught") // UI boundary: surface the probe failure as a message.
    suspend fun inspect(endpoint: String): LanPairTarget? = try {
        val target = host.inspectRemote(endpoint)
        pairState.value = LanPairTarget(target.name, target.endpoint, target.requiresPassword)
        pairState.value
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        host.report(error.message ?: "无法读取对方设备，请检查地址")
        null
    }

    fun confirmPair(password: String = "") = action {
        val target = requireNotNull(pairState.value) { "请先读取对方设备" }
        pairState.value = null
        host.pairRemote(target.endpoint, password)
    }

    fun cancelPair() {
        pairState.value = null
    }
    fun decide(id: String, approve: Boolean) = action { host.decide(id, approve) }
    fun connect(endpoint: String, code: String) = action { host.pairRemote(endpoint, code) }
    fun forget(id: String) = action { host.forgetRemote(id) }
    fun renameRemote(id: String, name: String) = action { host.renameRemote(id, name) }
    fun loadBooks() = action { bookState.value = host.availableBooks() }
    fun sendBook(id: String, bookId: String) = action { host.sendBook(id, bookId) }
    fun sendSources(id: String) = action { host.sendSources(id) }
    fun retry(owner: String, task: String) = action { host.resumeTransfer(owner, task) }
    fun preview(owner: String, task: String) = action { host.previewTransfer(owner, task) }
    fun deleteTransfer(owner: String, task: String) = action { host.deleteTransfer(owner, task) }
    fun importBook(owner: String, task: String) = action { host.importNewBook(owner, task) }
    fun restore(owner: String, task: String, preview: String, decision: LanTransferDecision) = action {
        host.commitTransfer(owner, task, preview, decision)
    }
    fun cancel(owner: String, task: String) = action { host.cancelTransfer(owner, task) }

    // Dialog boundary preserves provider failures for an actionable retry message.
    @Suppress("TooGenericExceptionCaught")
    fun loadProgressBooks(id: String) = action {
        progressState.update {
            it.copy(deviceId = id, loading = true, localBooks = emptyList(), remoteBooks = emptyList(), error = null)
        }
        try {
            val (local, remote) = host.readingProgressBooks(id)
            progressState.update { it.copy(localBooks = local, remoteBooks = remote) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            progressState.update { it.copy(error = error.message ?: "读取图书失败，请关闭后重试") }
            throw error
        } finally {
            progressState.update { it.copy(loading = false) }
        }
    }
    fun associateProgress(id: String, local: LanProgressBook, remote: LanProgressBook) = action {
        host.associateReadingProgress(id, local.id, remote)
        refreshProgress()
    }
    fun enableProgress(link: LanProgressLink, value: Boolean) = action {
        host.enableReadingProgress(link.deviceId, link.localBookId, value)
        refreshProgress()
    }
    fun syncProgress(link: LanProgressLink) = action {
        host.syncReadingProgress(link.deviceId)
        refreshProgress()
    }
    fun progressCandidates(link: LanProgressLink) = action {
        val snapshot = host.readingProgressCandidates(link.deviceId, link.localBookId)
        progressState.update { it.copy(candidateLink = link, snapshot = snapshot) }
    }
    fun dismissProgressCandidates() {
        progressState.update { it.copy(candidateLink = null, snapshot = null) }
    }
    fun chooseProgress(eventId: String) = action {
        val panel = progressState.value
        val link = requireNotNull(panel.candidateLink)
        val snapshot = requireNotNull(panel.snapshot)
        host.chooseReadingProgress(
            link.deviceId,
            link.localBookId,
            eventId,
            snapshot.heads.map { it.id }.toSet(),
            snapshot.current,
        )
        dismissProgressCandidates()
        refreshProgress()
        host.report("阅读位置已采用，请重新打开图书接续")
    }
    private suspend fun refreshProgress() {
        val links = host.readingProgressLinks()
        progressState.update { it.copy(links = links) }
    }

    // UI boundary: retain operation errors while propagating cancellation.
    @Suppress("TooGenericExceptionCaught")
    private fun action(block: suspend () -> Unit) = viewModelScope.launch {
        try {
            block()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            host.report(error.message ?: "操作失败，请重试")
        }
    }
}
