package io.shenread.core.lan

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.LanManagementRepository
import io.shenread.core.contracts.repository.LanProgressBook
import io.shenread.core.contracts.repository.LanProgressLink
import io.shenread.core.contracts.repository.LanReadingProgressRepository
import io.shenread.core.contracts.repository.LanTransferDecision
import io.shenread.core.contracts.repository.LanTransferExportRequest
import io.shenread.core.contracts.repository.LanTransferKind
import io.shenread.core.contracts.repository.WebBook
import io.shenread.core.contracts.repository.WebReadingRepository
import io.shenread.core.model.book.ReadingLocator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import javax.jmdns.JmDNS

data class LanLocalTransfer(val ownerId: String, val deviceName: String, val task: LanTransferTask)

data class LanRemoteTarget(val name: String, val requiresPassword: Boolean, val endpoint: String)

data class LanHostState(
    val running: Boolean = false,
    val enabled: Boolean = false,
    val name: String = "神羊阅读",
    val url: String = "",
    val directUrl: String = "",
    val pairingCode: String? = null,
    val pairingPasswordSet: Boolean = false,
    val requests: List<LanPairingRequest> = emptyList(),
    val peers: List<LanPeer> = emptyList(),
    val nearby: List<LanDiscoveredDevice> = emptyList(),
    val remotes: List<LanRemoteDeviceView> = emptyList(),
    val tasks: List<LanLocalTransfer> = emptyList(),
    val connectedDevices: Int = 0,
    val message: String = "开启后可连接电脑和其他神羊阅读设备",
)

@Singleton
@Suppress("TooManyFunctions")
class LanHost @Inject constructor(
    @ApplicationContext private val context: Context,
    private val library: WebReadingRepository,
    @IoDispatcher private val io: CoroutineDispatcher,
    private val management: LanManagementRepository? = null,
    private val transfers: LanTransferEngine? = null,
    private val sender: LanTransferClient? = null,
    private val bookSearch: LanBookSearchService? = null,
    private val notes: LanReadingNotesService? = null,
    private val catalog: io.shenread.core.contracts.repository.LanCatalogRepository? = null,
    private val progress: io.shenread.core.contracts.repository.WebProgressRepository? = null,
    private val coordinator: LanReadingProgressCoordinator? = null,
    private val readingProgress: LanReadingProgressRepository? = null,
    private val events: io.shenread.core.contracts.repository.LanEventsRepository? = null,
    private val epubResources: io.shenread.core.contracts.repository.LanEpubResourcesRepository? = null,
) {
    private val pairing by lazy { LanPairing(LanVault(context)) }
    private val lock = Mutex()
    private val lease = LanServiceLease()
    private val scope = CoroutineScope(SupervisorJob() + io)
    private val connectivity get() = context.getSystemService(ConnectivityManager::class.java)
    private var server: LanHttpServer? = null
    private var mdns: JmDNS? = null
    private var discovery: LanDiscovery? = null

    @Volatile private var discoveryEpoch = 0L
    private var multicast: WifiManager.MulticastLock? = null
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var watcher: Job? = null
    private var progressWatcher: Job? = null

    @Volatile private var boundNetwork: Network? = null
    private var boundAddress: String? = null
    private val found = ConcurrentHashMap<String, LanDiscoveredDevice>()
    private val progressJobs = ConcurrentHashMap<LanProgressTarget, Deferred<Boolean>>()
    private val progressClients = ConcurrentHashMap<LanProgressTarget, LanDeviceClient>()
    private val progressForeground = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val pairingWake = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    private val state = MutableStateFlow(LanHostState())
    val status = state.asStateFlow()

    init {
        pairing.onPending = { pairingWake.tryEmit(Unit) }
        scope.launch {
            pairingWake.collect { refresh() }
        }
        scope.launch {
            transfers?.imports?.collect { imported -> autoLinkImported(imported) }
        }
    }
    private val connections by lazy {
        LanConnections(
            pairing,
            scope,
            ::client,
            { state.value.directUrl.takeIf { state.value.running } },
            { found.values.toList() },
        ) { devices, message ->
            state.update { it.copy(remotes = devices, message = message ?: it.message) }
            scheduleResume()
        }
    }

    suspend fun refresh() = withContext(io) {
        val identity = pairing.snapshot()
        val requests = pairing.requests()
        val code = pairing.windowCode()
        val tasks = transferTasks()
        state.update {
            it.copy(
                name = identity.name,
                requests = requests,
                peers = identity.peers,
                pairingCode = code,
                pairingPasswordSet = identity.pairingPassword != null,
                tasks = tasks,
                remotes = connections.views(),
                connectedDevices = pairing.devices().count { device -> device.connection == "ONLINE" },
            )
        }
    }

    suspend fun start(lease: String = "manual") = withContext(io) {
        lock.withLock {
            val generation = this@LanHost.lease.begin(lease)
            state.update { it.copy(enabled = true) }
            observeNetwork(generation)
            rebind(generation)
            sender?.activate()
            connections.start(generation, this@LanHost.lease::accepts)
            watcher?.cancel()
            watcher = scope.launch {
                while (this@LanHost.lease.accepts(generation)) {
                    delay(NETWORK_RETRY_MS)
                    scheduleRebind(generation)
                    refresh()
                }
            }
        }
    }

    suspend fun stop(lease: String? = null) = withContext(io) {
        lock.withLock {
            if (!this@LanHost.lease.stop(lease)) return@withLock
            watcher?.cancel()
            watcher = null
            unobserveNetwork()
            connections.stop()
            cancelProgressSync()
            try {
                sender?.pause()
                transfers?.pause()
            } finally {
                closeBinding()
                pairing.closePairing()
                state.update {
                    it.copy(
                        enabled = false,
                        running = false,
                        pairingCode = null,
                        requests = emptyList(),
                        nearby = emptyList(),
                        message = "服务已停止，设备配对仍保留",
                    )
                }
            }
        }
    }

    suspend fun rename(name: String) = withContext(io) {
        pairing.rename(name)
        refresh()
        // Refresh the advertised display name without changing the stable DNS hostname or pairing identity.
        lock.withLock {
            if (state.value.running) {
                discovery?.close()
                mdns?.unregisterAllServices()
                discovery = mdns?.let { createDiscovery(it, requireNotNull(lease.current())) }
                discovery?.start(LanHttpServer.DEFAULT_PORT)
            }
        }
    }
    suspend fun renamePeer(id: String, name: String) = withContext(io) {
        pairing.renamePeer(id, name)
        refresh()
    }
    suspend fun reorderPeers(ids: List<String>) = withContext(io) {
        pairing.reorderPeers(ids)
        refresh()
    }
    suspend fun revoke(id: String) = withContext(io) {
        lock.withLock {
            val owner = pairing.snapshot().peers.find { it.id == id }?.deviceId ?: id
            pairing.revoke(id)
            cancelProgressSync(owner)
            management?.cancelTasks(id)
            catalog?.cancelAll(id)
            sender?.pausePeer(owner)
            transfers?.pausePeer(id)
            if (owner != id) transfers?.pausePeer(owner)
            connections.changed()
        }
        refresh()
    }
    suspend fun deviceAction(action: String, id: String? = null) = withContext(io) {
        lock.withLock {
            if (action == "auto-receive-on" || action == "auto-receive-off") {
                pairing.autoReceive(requireNotNull(id), action == "auto-receive-on")
                return@withLock
            }
            val snapshot = pairing.snapshot()
            val peers = if (action == "revoke-all") snapshot.peers else snapshot.peers.filter { it.id == id }
            require(action == "disconnect" || action == "revoke-all") { "设备操作无效" }
            if (action == "revoke-all") pairing.revokeAll() else pairing.disconnect(requireNotNull(id))
            peers.forEach { peer ->
                val owner = peer.deviceId ?: peer.id
                cancelProgressSync(owner)
                management?.cancelTasks(peer.id)
                catalog?.cancelAll(peer.id)
                sender?.pausePeer(owner)
                transfers?.pausePeer(peer.id)
                if (owner != peer.id) transfers?.pausePeer(owner)
            }
            if (action == "revoke-all") {
                snapshot.remotes.orEmpty().forEach { remote ->
                    sender?.pausePeer(remote.id)
                    transfers?.pausePeer(remote.id)
                }
            }
            connections.changed()
        }
        refresh()
    }
    suspend fun openPairing() = withContext(io) {
        lock.withLock {
            check(state.value.running) { "请先开启局域网服务并连接局域网" }
            val code = pairing.openPairing()
            state.update { it.copy(pairingCode = code) }
        }
    }

    suspend fun setPairingPassword(password: String?) = withContext(io) {
        pairing.setPairingPassword(password)
        refresh()
        report(
            if (password == null) {
                "新设备配对时会在这里等待确认，不需要配对码"
            } else {
                "已设置配对密码，新设备需要输入 ${LanPairing.PASSWORD_DIGITS} 位密码"
            },
        )
    }

    /** Reads the other device before pairing so the UI knows whether it asks for a password. */
    suspend fun inspectRemote(endpoint: String): LanRemoteTarget = withContext(io) {
        check(state.value.running) { "请先开启局域网服务" }
        val server = client().use { it.info(endpointOnNetwork(endpoint)) }
        report("将向 ${server.name} 发起配对")
        LanRemoteTarget(server.name, server.requiresPassword, server.endpoint)
    }
    suspend fun decide(id: String, approve: Boolean) = withContext(io) {
        pairing.decide(id, approve)
        if (approve) management?.activateTasks(id)
        if (approve) catalog?.activate(id)
        refresh()
    }
    suspend fun pairRemote(endpoint: String, code: String = "") = withContext(io) {
        check(state.value.running) { "请先开启局域网服务" }
        val normalized = endpointOnNetwork(endpoint)
        connections.pair(normalized, code, requireNotNull(lease.current()), lease::accepts)
    }
    suspend fun renameRemote(id: String, name: String) = withContext(io) {
        pairing.renameRemote(id, name)
        connections.changed()
        refresh()
    }
    suspend fun forgetRemote(id: String) = withContext(io) {
        lock.withLock {
            val incoming = pairing.snapshot().peers.filter { it.deviceId == id }.map { it.id }
            pairing.forgetRemote(id)
            cancelProgressSync(id)
            incoming.forEach {
                management?.cancelTasks(it)
                catalog?.cancelAll(it)
            }
            sender?.pausePeer(id)
            transfers?.pausePeer(id)
            incoming.forEach { transfers?.pausePeer(it) }
            connections.changed()
        }
        refresh()
    }

    /** Internal sending capability: never return this object from an HTTP endpoint. */
    suspend fun remoteConnection(id: String): LanRemotePeer = withContext(io) {
        check(state.value.running) { "局域网服务尚未连接" }
        val generation = requireNotNull(lease.current())
        val peer = pairing.remotePeers().find { it.id == id } ?: error("设备尚未配对")
        val address = found.values.find { it.id == id }?.endpoint ?: peer.endpoint
        val checked = client().use { it.probe(peer, endpointOnNetwork(address)) }
        check(lease.accepts(generation) && state.value.running) { "局域网服务已停止" }
        check(pairing.refreshRemote(peer.token, checked)) { "设备授权已变化，请重新操作" }
        checked
    }
    suspend fun acceptReciprocal(authenticated: LanPeer, grant: LanReciprocalGrant): LanRemoteDeviceView =
        withContext(io) {
            val generation = requireNotNull(lease.current()) { "局域网服务已停止" }
            require(authenticated.platform == "android" && authenticated.deviceId == grant.id) { "回程授权设备身份不一致" }
            require(LanPairing.validDeviceId(grant.peerId)) { "回程授权记录无效" }
            val address = endpointOnNetwork(grant.endpoint)
            val candidate = LanRemotePeer(
                grant.id,
                grant.name,
                address,
                grant.token,
                System.currentTimeMillis(),
                peerId = grant.peerId,
            )
            val verified = client().use { it.probe(candidate) }
            check(lease.accepts(generation)) { "服务已停止，未保存回程授权" }
            pairing.acceptReciprocal(authenticated, verified)
            connections.changed()
            connections.views().first { it.id == grant.id }
        }

    suspend fun availableBooks(): List<WebBook> = library.books()
    suspend fun readingProgressLinks(): List<LanProgressLink> = withContext(io) {
        val devices = pairing.remotePeers().map { it.id }.toSet()
        coordinator?.links()?.filter { it.deviceId in devices }.orEmpty()
    }
    suspend fun readingProgressBooks(id: String): Pair<List<LanProgressBook>, List<LanProgressBook>> = withContext(io) {
        val service = requireNotNull(coordinator) { "阅读位置同步组件尚未初始化" }
        val peer = remoteConnection(id)
        client().use { service.localBooks() to service.remoteBooks(peer, it) }
    }
    suspend fun associateReadingProgress(id: String, bookId: String, remote: LanProgressBook) = withContext(io) {
        lock.withLock {
            require(pairing.remotePeers().any { it.id == id }) { "设备配对已撤销" }
            requireNotNull(coordinator).associate(id, bookId, remote)
        }
    }
    suspend fun enableReadingProgress(id: String, bookId: String, enabled: Boolean) = withContext(io) {
        lock.withLock {
            require(pairing.remotePeers().any { it.id == id }) { "设备配对已撤销" }
            if (!enabled) cancelProgressSync(id, bookId)
            requireNotNull(coordinator).enable(id, bookId, enabled)
        }
    }
    suspend fun readingProgressCandidates(id: String, bookId: String) = withContext(io) {
        requireNotNull(coordinator).candidates(id, bookId)
    }
    suspend fun chooseReadingProgress(
        id: String,
        bookId: String,
        eventId: String,
        heads: Set<String>,
        current: ReadingLocator?,
    ) = withContext(io) {
        require(pairing.remotePeers().any { it.id == id }) { "设备配对已撤销" }
        requireNotNull(coordinator).choose(id, bookId, eventId, heads, current)
    }
    suspend fun syncReadingProgress(id: String) {
        coordinator?.links(id)?.filter { it.enabled }?.forEach {
            syncReadingProgressBook(id, it.localBookId)
        }
    }
    suspend fun syncReadingProgressBook(id: String, bookId: String) {
        val synced = exchangeProgress(LanProgressTarget(id, bookId), manual = true)
        if (state.value.running) {
            report(
                if (synced) {
                    "阅读位置已交换，请选择接续位置"
                } else {
                    "阅读位置暂未交换，请查看关联图书中的原因后重试"
                },
            )
        }
    }

    fun refreshReadingProgressOnForeground() {
        if (status.value.running) progressForeground.tryEmit(Unit)
    }
    suspend fun sendBook(id: String, bookId: String, kind: LanTransferKind = LanTransferKind.BOOK) =
        exportAndSend(id, LanTransferExportRequest(kind, bookId, allowPartial = true))
    suspend fun sendSources(id: String, sourceUrls: Set<String>? = null) =
        exportAndSend(id, LanTransferExportRequest(LanTransferKind.SOURCES, sourceUrls = sourceUrls))
    suspend fun sendShelf(id: String) = exportAndSend(id, LanTransferExportRequest(LanTransferKind.SHELF))
    suspend fun resumeTransfer(ownerId: String, taskId: String) = withContext(io) {
        val peer = remoteConnection(ownerId)
        requireNotNull(sender) { "传输组件未初始化" }.push(peer.id, peer.endpoint, peer.token, taskId)
        report("传输已完成校验，请在对方设备查看导入状态")
        refresh()
    }
    suspend fun previewTransfer(ownerId: String, taskId: String) = withContext(io) {
        lock.withLock {
            val engine = requireNotNull(transfers)
            val task = engine.status(ownerId, taskId)
            if (task.state == LanTransferState.WAITING_APPROVAL) {
                require(pairing.snapshot().peers.any { it.id == ownerId }) { "发送方设备配对已撤销" }
                engine.approve(ownerId, taskId)
            } else {
                engine.preview(ownerId, taskId)
            }
        }
        refresh()
    }
    suspend fun commitTransfer(ownerId: String, taskId: String, previewId: String, decision: LanTransferDecision) =
        withContext(io) {
            requireNotNull(transfers).commit(ownerId, taskId, LanTransferCommitRequest(previewId, decision))
            refresh()
        }
    suspend fun importNewBook(ownerId: String, taskId: String) = withContext(io) {
        val engine = requireNotNull(transfers)
        val task = engine.status(ownerId, taskId)
        require(task.kind in setOf(LanTransferKind.BOOK, LanTransferKind.ORIGINAL)) { "此任务需要预览导入" }
        val previewed = if (task.state == LanTransferState.PREVIEW) task else engine.preview(ownerId, taskId)
        val preview = requireNotNull(previewed.preview)
        if (!preview.existing && preview.decisions == listOf(LanTransferDecision.ADD_NEW)) {
            engine.commit(ownerId, taskId, LanTransferCommitRequest(preview.id, LanTransferDecision.ADD_NEW))
        } else {
            report("请检查图书并选择导入方式")
        }
        refresh()
    }
    suspend fun cancelTransfer(ownerId: String, taskId: String) = withContext(io) {
        val engine = requireNotNull(transfers)
        if (engine.status(ownerId, taskId).state == LanTransferState.WAITING_APPROVAL) {
            engine.decline(ownerId, taskId)
        } else {
            engine.cancel(ownerId, taskId)
        }
        refresh()
    }
    suspend fun deleteTransfer(ownerId: String, taskId: String) = withContext(io) {
        requireNotNull(transfers).deleteFinished(ownerId, taskId)
        refresh()
    }
    fun report(message: String) {
        state.update { it.copy(message = message) }
    }

    private suspend fun exportAndSend(id: String, request: LanTransferExportRequest) = withContext(io) {
        val peer = remoteConnection(id)
        val task = lock.withLock {
            check(state.value.running) { "局域网服务已停止" }
            require(pairing.remotePeers().any { it.id == peer.id && it.token == peer.token }) { "设备授权已撤销" }
            requireNotNull(transfers) { "传输组件未初始化" }.createExport(peer.id, request)
        }
        refresh()
        requireNotNull(sender).push(peer.id, peer.endpoint, peer.token, task.id)
        report("文件已发送并校验，请在对方设备预览并确认导入")
        autoLinkProgress(peer.id, request.bookId, task.title)
        refresh()
    }

    /** A successful book transfer means both devices hold the same original; link it without a manual step. */
    @Suppress("TooGenericExceptionCaught") // Background link keeps the completed transfer and reports the reason.
    private fun autoLinkProgress(deviceId: String?, bookId: String?, title: String?) {
        if (deviceId.isNullOrBlank() || bookId.isNullOrBlank()) return
        scope.launch {
            try {
                if (coordinator?.autoLink(deviceId, bookId) != null) {
                    report("已自动关联「${title ?: "图书"}」的阅读位置，双方阅读后会交换位置")
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                report("图书已传输，阅读位置未自动关联：${error.message ?: "请手动关联"}")
            }
        }
    }

    private fun autoLinkImported(imported: LanImportedTask) {
        val bookId = imported.bookId ?: return
        val deviceId = pairing.snapshot().peers.find { it.id == imported.peerId }?.deviceId ?: return
        autoLinkProgress(deviceId, bookId, imported.title)
    }
    private suspend fun transferTasks(): List<LanLocalTransfer> {
        val engine = transfers ?: return emptyList()
        val names = pairing.snapshot().peers.associate { it.id to it.name } +
            pairing.remotePeers().associate { it.id to (it.alias ?: it.name) }
        return names.flatMap { (id, name) -> engine.list(id).map { LanLocalTransfer(id, name, it) } }
            .sortedByDescending { it.task.updatedAt }
    }
    private fun authorizedOwners(): Set<String> = pairing.snapshot().peers
        .map { it.id }.toSet() + connections.views().filter {
        it.connection == "ONLINE"
    }.map { it.id }

    @Suppress("TooGenericExceptionCaught") // Background resume keeps durable tasks when storage/provider work fails.
    private fun scheduleResume() {
        val generation = lease.current() ?: return
        if (!state.value.running) return
        scope.launch {
            try {
                lock.withLock {
                    if (!lease.accepts(generation) || !state.value.running) return@withLock
                    transfers?.resumeExports(authorizedOwners())
                    val online = connections.views().filter { it.connection == "ONLINE" }.map { it.id }.toSet()
                    pairing.remotePeers().filter {
                        it.id in online
                    }.forEach {
                        sender?.allowPeer(it.id)
                        sender?.resume(it.id, it.endpoint, it.token)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                report(error.message ?: "传输恢复失败，任务已保留，可稍后重试")
            }
        }
    }

    private fun watchProgressChanges() {
        val repository = readingProgress ?: return
        if (coordinator == null) return
        val online = status.map { host ->
            host.remotes.filter { it.connection == "ONLINE" }.map { it.id }.toSet()
        }.distinctUntilChanged()
        progressWatcher = scope.launch {
            watchLanProgress(repository.observeLinks(), online, { book ->
                merge(repository.observePositionChanges(book), progressForeground)
            }) { target ->
                exchangeProgress(target, manual = false)
            }
        }
    }

    private suspend fun exchangeProgress(target: LanProgressTarget, manual: Boolean): Boolean {
        progressJobs[target]?.join()
        return try {
            startProgressSync(target, manual)?.await() == true
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            false
        }
    }

    private suspend fun startProgressSync(target: LanProgressTarget, manual: Boolean): Deferred<Boolean>? =
        lock.withLock {
            val service = coordinator ?: return@withLock null
            if (!state.value.running) {
                if (manual) report("请先开启局域网服务")
                return@withLock null
            }
            val generation = lease.current() ?: return@withLock null
            progressJobs[target]?.takeIf { it.isActive }?.let { return@withLock it }
            if (pairing.remotePeers().none { it.id == target.peerId }) return@withLock null
            val enabled = service.links(target.peerId).any { it.enabled && it.localBookId == target.bookId }
            if (!enabled) return@withLock null
            val job = scope.async(start = CoroutineStart.LAZY) { runProgressSync(target, generation, service) }
            progressJobs[target] = job
            job.start()
            job
        }

    // Background boundary retains associations after transport/provider failures.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun runProgressSync(
        target: LanProgressTarget,
        generation: Long,
        service: LanReadingProgressCoordinator,
    ): Boolean {
        val id = target.peerId
        var http: LanDeviceClient? = null
        return try {
            val original = requireNotNull(pairing.remotePeers().find { it.id == id }) { "设备配对已撤销" }
            http = lock.withLock {
                currentCoroutineContext().ensureActive()
                check(lease.accepts(generation) && state.value.running) { "局域网服务已停止" }
                client().also { progressClients[target] = it }
            }
            currentCoroutineContext().ensureActive()
            check(lease.accepts(generation) && state.value.running) { "局域网服务已停止" }
            val address = found.values.find { it.id == id }?.endpoint ?: original.endpoint
            val peer = requireNotNull(http).probe(original, endpointOnNetwork(address))
            currentCoroutineContext().ensureActive()
            check(pairing.refreshRemote(original.token, peer)) { "设备授权已撤销" }
            service.sync(peer, requireNotNull(http), target.bookId) > 0
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (lease.accepts(generation)) report(error.message ?: "阅读位置同步失败，原有位置已保留")
            false
        } finally {
            http?.let {
                progressClients.remove(target, it)
                it.close()
            }
            progressJobs.remove(target, currentCoroutineContext()[Job])
        }
    }

    private fun cancelProgressSync(id: String? = null, bookId: String? = null) {
        (progressJobs.keys + progressClients.keys).filter {
            (id == null || it.peerId == id) && (bookId == null || it.bookId == bookId)
        }.forEach { target ->
            progressJobs.remove(target)?.cancel()
            progressClients.remove(target)?.close()
        }
    }

    private fun observeNetwork(generation: Long) {
        unobserveNetwork()
        val listener = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = scheduleRebind(generation)
            override fun onLost(network: Network) = scheduleRebind(generation)
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) =
                scheduleRebind(generation)
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
                scheduleRebind(generation)
        }
        connectivity.registerNetworkCallback(
            NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET).build(),
            listener,
        )
        callback = listener
    }
    private fun unobserveNetwork() {
        callback?.let { listener ->
            try {
                connectivity.unregisterNetworkCallback(listener)
            } catch (
                _: IllegalArgumentException,
            ) { /* already removed */ }
        }
        callback = null
    }

    // Network callbacks surface provider failures while the retry watcher remains active.
    @Suppress("TooGenericExceptionCaught")
    private fun scheduleRebind(generation: Long) {
        scope.launch {
            lock.withLock {
                if (!lease.accepts(generation)) return@withLock
                try {
                    rebind(generation)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    report(error.message ?: "局域网重连失败，将自动重试")
                }
            }
        }
    }
    private fun selectNetwork(): Network? {
        val manager = connectivity
        val networks = listOfNotNull(manager.activeNetwork) + manager.allNetworks.toList()
        return networks.distinct().firstOrNull { network ->
            val capabilities = manager.getNetworkCapabilities(network)
            capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != true &&
                (
                    capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
                        capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
                    ) &&
                manager.getLinkProperties(network)?.linkAddresses?.any { it.address is Inet4Address } == true
        }
    }

    // Release partially opened sockets and multicast locks before rethrowing.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun rebind(generation: Long) {
        if (!lease.accepts(generation)) return
        val network = selectNetwork()
        val address = network?.let { connectivity.getLinkProperties(it)?.linkAddresses }
            ?.map { it.address }?.filterIsInstance<Inet4Address>()?.firstOrNull { !it.isLoopbackAddress }
        if (network == boundNetwork && address?.hostAddress == boundAddress && server != null) return
        try {
            sender?.pause()
            transfers?.pause()
        } finally {
            closeBinding()
        }
        if (network == null || address == null) {
            report("服务已开启，正在等待 Wi-Fi 或有线局域网；配对仍保留")
            return
        }
        val host = LanHttpServer(
            pairing, library, { path ->
                try {
                    context.assets.open("lan-web/$path").use { it.readBytes() }
                } catch (_: java.io.IOException) {
                    null
                }
            }, setOf(address.hostAddress.orEmpty(), "127.0.0.1"), management = management, transfers = transfers,
            acceptReciprocal = { peer, grant -> acceptReciprocal(peer, grant) }, revokeDevice = { id -> revoke(id) },
            disconnectDevice = { id ->
                deviceAction("disconnect", id)
            }, revokeAllDevices = { deviceAction("revoke-all") },
            searchBook = bookSearch?.let { service ->
                service::search
            },
            notes = notes, catalog = catalog, progress = progress,
            deviceProgress = readingProgress, events = events,
            epubResources = epubResources,
        )
        try {
            host.start()
            multicast = context.getSystemService(WifiManager::class.java).createMulticastLock("shenread-lan").apply {
                setReferenceCounted(false)
                acquire()
            }
            mdns = JmDNS.create(address, pairing.snapshot().hostname.removeSuffix(".local"))
            val actual = requireNotNull(mdns).hostName.trimEnd('.')
            require(actual.equals(pairing.snapshot().hostname, true)) { "局域网名称冲突，请停止冲突设备后重试" }
            discovery = createDiscovery(requireNotNull(mdns), generation).also { it.start(host.port) }
            currentCoroutineContext().ensureActive()
            check(lease.accepts(generation)) { "局域网服务已停止" }
            server = host
            boundNetwork = network
            boundAddress = address.hostAddress
            state.update {
                it.copy(
                    running = true,
                    enabled = true,
                    url = "http://${pairing.snapshot().hostname}:${host.port}",
                    directUrl = "http://${address.hostAddress}:${host.port}",
                    message = "HTTP＋配对：已连接局域网",
                )
            }
            sender?.activate()
            connections.networkChanged()
            watchProgressChanges()
            transfers?.resumeExports(authorizedOwners())
            refresh()
        } catch (error: Exception) {
            host.stop()
            closeBinding()
            throw error
        }
    }
    private fun createDiscovery(dns: JmDNS, generation: Long): LanDiscovery {
        val epoch = ++discoveryEpoch
        return LanDiscovery(dns, pairing.snapshot()) { key, device ->
            if (lease.accepts(generation) && discoveryEpoch == epoch) {
                if (device == null) found.remove(key) else found[key] = device
                state.update {
                    it.copy(nearby = found.values.distinctBy { device -> device.id }.sortedBy { device -> device.name })
                }
                connections.changed()
            }
        }
    }
    private fun closeBinding() {
        progressWatcher?.cancel()
        progressWatcher = null
        cancelProgressSync()
        discoveryEpoch++
        state.update { it.copy(running = false, directUrl = "", nearby = emptyList()) }
        boundNetwork = null
        boundAddress = null
        connections.networkChanged()
        found.clear()
        val old = server
        server = null
        try {
            old?.stop()
        } finally {
            try {
                discovery?.close()
                mdns?.close()
            } finally {
                discovery = null
                mdns = null
                multicast?.let { if (it.isHeld) it.release() }
                multicast = null
            }
        }
    }
    private fun client(): LanDeviceClient {
        val network = boundNetwork ?: error("局域网暂未连接")
        return LanDeviceClient(
            { network.getAllByName(it).toList() },
            network.socketFactory,
            { endpoint -> endpointOnNetwork(endpoint, network) },
        )
    }
    private fun endpointOnNetwork(endpoint: String, network: Network = boundNetwork ?: error("局域网暂未连接")): String {
        val normalized = LanEndpoint.normalize(endpoint)
        val addresses = network.getAllByName(URI(normalized).host)
        val local = connectivity.getLinkProperties(network)?.linkAddresses.orEmpty()
        require(
            addresses.isNotEmpty() && addresses.all { target ->
                target is Inet4Address && local.any { source ->
                    source.address is Inet4Address && LanEndpoint.inSubnet(
                        target.hostAddress.orEmpty(),
                        source.address.hostAddress.orEmpty(),
                        source.prefixLength,
                    )
                }
            },
        ) { "只能连接当前局域网内的设备" }
        return normalized
    }
    companion object {
        private const val NETWORK_RETRY_MS = 5000L
    }
}
