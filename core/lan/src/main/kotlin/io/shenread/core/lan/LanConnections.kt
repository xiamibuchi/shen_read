package io.shenread.core.lan

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

data class LanRemoteDeviceView(
    val id: String,
    val name: String,
    val endpoint: String,
    val connection: String,
    val lastConnectedAt: Long? = null,
    val message: String = "",
)

/** HTTP probes and pairing live only while the user-enabled service lease remains current. */
internal class LanConnections(
    private val pairing: LanPairing,
    private val scope: CoroutineScope,
    private val client: () -> LanDeviceClient,
    private val localEndpoint: () -> String?,
    private val discovered: () -> List<LanDiscoveredDevice>,
    private val publish: (List<LanRemoteDeviceView>, String?) -> Unit,
) {
    private data class Probe(
        val state: String,
        val at: Long?,
        val message: String,
        val retryAt: Long,
        val failures: Int,
    )
    private val probes = ConcurrentHashMap<String, Probe>()
    private val active = ConcurrentHashMap.newKeySet<LanDeviceClient>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var monitor: Job? = null
    private var pending: Job? = null

    @Volatile private var networkEpoch = 0L

    fun views(): List<LanRemoteDeviceView> = pairing.remotePeers().map { peer ->
        val probe = probes[peer.id]
        LanRemoteDeviceView(
            peer.id,
            peer.alias ?: peer.name,
            peer.endpoint,
            probe?.state ?: "UNKNOWN",
            probe?.at,
            probe?.message.orEmpty(),
        )
    }
    fun changed() {
        publish(views(), null)
        wake.trySend(Unit)
    }

    @Synchronized fun networkChanged() {
        networkEpoch++
        pending?.cancel()
        active.forEach(LanDeviceClient::close)
        probes.clear()
        changed()
    }
    fun start(generation: Long, current: (Long) -> Boolean) {
        monitor?.cancel()
        monitor = scope.launch {
            while (current(generation)) {
                if (localEndpoint() != null) {
                    for (peer in pairing.remotePeers()) {
                        currentCoroutineContext().ensureActive()
                        if (!current(generation)) return@launch
                        val probe = probes[peer.id]
                        if (probe?.state != "REVOKED" &&
                            (probe == null || probe.retryAt <= System.currentTimeMillis())
                        ) {
                            probe(peer, generation, current)
                        }
                    }
                }
                withTimeoutOrNull(CHECK_MS) { wake.receive() }
            }
        }
    }

    @Synchronized fun stop() {
        networkEpoch++
        monitor?.cancel()
        pending?.cancel()
        active.forEach(LanDeviceClient::close)
        active.clear()
        probes.clear()
        publish(views(), null)
    }

    @Suppress("TooGenericExceptionCaught") // Pairing UI boundary preserves saved grants after any failure.
    @Synchronized
    fun pair(
        endpoint: String,
        code: String,
        generation: Long,
        current: (Long) -> Boolean,
    ) {
        check(current(generation)) { "局域网服务已停止" }
        check(pending?.isActive != true) { "已有配对请求正在等待确认" }
        pending = scope.launch {
            try {
                withClient { http ->
                    val request = http.begin(endpoint, code, pairing.snapshot())
                    publish(views(), "已向 ${request.server.name} 发起配对，请在对方手机确认")
                    val started = System.nanoTime()
                    while (current(generation) &&
                        (System.nanoTime() - started) / NANOS_PER_MS < LanPairing.PAIRING_MS
                    ) {
                        currentCoroutineContext().ensureActive()
                        val result = http.poll(request)
                        if (result.status == "denied") error("对方已拒绝配对")
                        if (result.status == "approved") {
                            currentCoroutineContext().ensureActive()
                            check(current(generation)) { "局域网服务已停止" }
                            val local = requireNotNull(localEndpoint()) { "网络已断开，未保存配对" }
                            pairing.completeRemotePairing(requireNotNull(result.remote), local)
                            publish(views(), "配对已保存，正在建立双向连接")
                            changed()
                            return@withClient
                        }
                        delay(PAIR_POLL_MS)
                    }
                    error("配对请求已过期，请重新发起配对")
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (current(generation)) publish(views(), error.message ?: "配对失败，请重试")
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // Network/provider/parser failures retain saved credentials and retry later.
    private fun probe(peer: LanRemotePeer, generation: Long, current: (Long) -> Boolean) {
        val epoch = networkEpoch
        try {
            withClient { http ->
                val address = discovered().find { it.id == peer.id }?.endpoint ?: peer.endpoint
                val verified = http.probe(peer, address)
                if (!current(generation) || networkEpoch != epoch) return@withClient
                if (!pairing.refreshRemote(peer.token, verified)) return@withClient
                verified.pendingReciprocal?.let { pending ->
                    val local = localEndpoint() ?: return@withClient
                    val grant = pending.copy(endpoint = local, name = pairing.snapshot().name)
                    http.reciprocal(verified, grant)
                    if (current(generation) &&
                        networkEpoch == epoch
                    ) {
                        pairing.reciprocalDelivered(peer.id, peer.token, grant.peerId)
                    }
                }
                if (current(generation) && networkEpoch == epoch) {
                    val now = System.currentTimeMillis()
                    probes[peer.id] = Probe("ONLINE", now, "最近连接正常", now + PROBE_MS, 0)
                }
            }
        } catch (error: Exception) {
            if (!current(generation) || networkEpoch != epoch) return
            val old = probes[peer.id]
            val failures = minOf((old?.failures ?: 0) + 1, MAX_FAILURES)
            val revoked = error is LanRemoteException && error.status == 401
            val retry = System.currentTimeMillis() + minOf(MAX_RETRY_MS, BASE_RETRY_MS * (1L shl failures))
            probes[peer.id] = Probe(
                if (revoked) "REVOKED" else "OFFLINE",
                old?.at,
                error.message ?: "设备暂时无法连接，配对仍保留",
                retry,
                failures,
            )
        }
        publish(views(), null)
    }

    private inline fun <T> withClient(action: (LanDeviceClient) -> T): T {
        val http = client()
        active.add(http)
        try {
            return action(http)
        } finally {
            active.remove(http)
            http.close()
        }
    }
    companion object {
        private const val CHECK_MS = 5000L
        private const val PROBE_MS = 15000L
        private const val PAIR_POLL_MS = 1500L
        private const val BASE_RETRY_MS = 1000L
        private const val MAX_RETRY_MS = 30000L
        private const val MAX_FAILURES = 5
        private const val NANOS_PER_MS = 1_000_000L
    }
}
