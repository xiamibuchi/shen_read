package io.shenread.core.lan

import io.shenread.core.contracts.repository.LanProgressBook
import io.shenread.core.contracts.repository.LanProgressLink
import io.shenread.core.contracts.repository.LanReadingProgressRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import javax.inject.Inject
import javax.inject.Singleton

/** The Host supplies its selected-LAN HTTP client and current authenticated remote grant. */
@Singleton
class LanReadingProgressCoordinator @Inject constructor(private val repository: LanReadingProgressRepository) {
    suspend fun links(deviceId: String? = null) = repository.links(deviceId)
    suspend fun localBooks() = repository.books()
    fun remoteBooks(peer: LanRemotePeer, client: LanDeviceClient): List<LanProgressBook> = client.progressBooks(peer)
    suspend fun associate(deviceId: String, localBookId: String, remote: LanProgressBook): LanProgressLink =
        repository.associate(deviceId, localBookId, remote)

    /**
     * Links the same original that was just transferred between paired devices and turns exchange on.
     * The transferred book keeps its original identity, so no title-based guessing is involved.
     */
    suspend fun autoLink(deviceId: String, localBookId: String): LanProgressLink? {
        if (!LanPairing.validDeviceId(deviceId)) return null
        val local = repository.books().find { it.id == localBookId } ?: return null
        if (repository.links(deviceId).any { it.localBookId == localBookId }) return null
        repository.associate(deviceId, localBookId, local)
        return repository.enable(deviceId, localBookId, true)
    }
    suspend fun enable(deviceId: String, localBookId: String, enabled: Boolean) =
        repository.enable(deviceId, localBookId, enabled)
    suspend fun candidates(deviceId: String, localBookId: String) = repository.snapshot(deviceId, localBookId)
    suspend fun choose(
        deviceId: String,
        localBookId: String,
        eventId: String,
        heads: Set<String>,
        current: io.shenread.core.model.book.ReadingLocator?,
    ) = repository.choose(deviceId, localBookId, eventId, heads, current)

    @Suppress("TooGenericExceptionCaught") // Per-book failures keep the explicit link and all local positions.
    suspend fun sync(peer: LanRemotePeer, client: LanDeviceClient, bookId: String? = null): Int {
        var completed = 0
        for (link in repository.links(peer.id).filter { it.enabled && (bookId == null || it.localBookId == bookId) }) {
            currentCoroutineContext().ensureActive()
            try {
                val local = repository.snapshot(peer.id, link.localBookId)
                val incoming = client.exchangeProgress(peer, link.remote.id, local)
                currentCoroutineContext().ensureActive()
                repository.receive(peer.id, link.localBookId, incoming)
                completed++
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                repository.report(
                    peer.id,
                    link.localBookId,
                    error.message ?: "阅读位置同步失败，原有位置与关联已保留，可稍后重试",
                )
            }
        }
        return completed
    }
}
