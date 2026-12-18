package io.shenread.core.lan

import io.shenread.core.contracts.repository.LanErrorCode
import io.shenread.core.contracts.repository.LanFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

data class LanPeer(
    val id: String,
    val name: String,
    val tokenHash: String,
    val pairedAt: Long,
    val deviceId: String? = null,
    val platform: String? = null,
    val sessionVersion: Long = 0,
    val autoReceiveTransfers: Boolean = platform == "android",
)

/** Safe projection: token hashes and outgoing credentials never enter a device-list response. */
data class LanDeviceView(
    val id: String,
    val name: String,
    val deviceId: String?,
    val platform: String,
    val pairedAt: Long,
    val lastConnectedAt: Long?,
    val connection: String,
)

/** This record is only persisted in the encrypted vault; it must never be returned by HTTP routes. */
data class LanRemotePeer(
    val id: String,
    val name: String,
    val endpoint: String,
    val token: String,
    val pairedAt: Long,
    val alias: String? = null,
    val peerId: String? = null,
    val pendingReciprocal: LanReciprocalGrant? = null,
)

/** Encrypted retry payload; only exchanged over the already approved peer's authenticated endpoint. */
data class LanReciprocalGrant(
    val id: String,
    val name: String,
    val endpoint: String,
    val token: String,
    val peerId: String,
)

data class LanIdentity(
    val id: String = UUID.randomUUID().toString(),
    val name: String = defaultLanName(id),
    val peers: List<LanPeer> = emptyList(),
    val remotes: List<LanRemotePeer>? = null,
    val browserGrants: List<LanBrowserGrant>? = null,
    /** SHA-256 of the optional pairing password. Null means new devices ask this device for approval instead. */
    val pairingPassword: String? = null,
) {
    val hostname: String get() = "shenread-${id.take(LAN_ID_SUFFIX_LENGTH)}.local"
}

private const val LAN_ID_SUFFIX_LENGTH = 6
private fun defaultLanName(id: String) = "神羊阅读 ${id.take(LAN_ID_SUFFIX_LENGTH)}"

interface LanStateStorage {
    fun read(): LanIdentity?
    fun write(value: LanIdentity)
}

data class LanPairingRequest(
    val id: String,
    val name: String,
    val expiresAt: Long,
    val deviceId: String? = null,
    val platform: String = "browser",
)
data class LanPairingTicket(val id: String, val proof: String)
data class LanPairingResult(val status: String, val token: String? = null)

class LanAuthorizationException : IllegalStateException("请先与手机配对，或检查配对是否已撤销")

/** Persist-before-publish: a failed write must never appear paired, renamed or revoked. */
// Credential issuance, request admission and revocation intentionally share one monitor and persistent identity.
@Suppress("TooManyFunctions")
class LanPairing(private val storage: LanStateStorage, private val now: () -> Long = System::currentTimeMillis) {
    /** Set by the host so an unapproved request refreshes the UI and raises a prompt notification. */
    @Volatile var onPending: (() -> Unit)? = null
    private val random = SecureRandom()
    private var identity = storage.read()?.let(LanStateValidation::normalize)?.let { saved ->
        if (saved.name == "神羊阅读") {
            saved.copy(name = defaultLanName(saved.id)).also(storage::write)
        } else {
            saved
        }
    } ?: LanIdentity().also(storage::write)
    private var code: String? = null
    private var deadline = 0L
    private var attempts = 0
    private var passwordFailures = 0
    private var passwordLockedUntil = 0L
    private data class Pending(
        val request: LanPairingRequest,
        val proofHash: String,
        var result: LanPairingResult = LanPairingResult("pending"),
    )
    private val pending = linkedMapOf<String, Pending>()
    private val seen = mutableMapOf<String, Long>()
    private data class RequestGrant(val peerId: String, val sessionVersion: Long)
    private val requests = mutableMapOf<Job, RequestGrant>()
    private val browsers = LanBrowserSessions({ identity }, ::persist, now)

    @Synchronized fun snapshot(): LanIdentity = identity

    @Synchronized fun pairingPasswordConfigured(): Boolean = identity.pairingPassword != null

    /** Null clears the password, so new devices ask for approval on this device instead of entering a code. */
    @Synchronized fun setPairingPassword(password: String?) {
        val checked = password?.trim().orEmpty().ifEmpty { null }
        require(checked == null || checked.matches(PASSWORD)) { "配对密码应为 $PASSWORD_DIGITS 位数字" }
        passwordFailures = 0
        passwordLockedUntil = 0L
        persist(identity.copy(pairingPassword = checked?.let(::digest)))
    }

    @Synchronized fun rename(name: String) = persist(identity.copy(name = checkedName(name)))

    @Synchronized fun renamePeer(id: String, name: String) {
        val checked = checkedName(name)
        require(identity.peers.any { it.id == id }) { "设备已不存在" }
        persist(identity.copy(peers = identity.peers.map { if (it.id == id) it.copy(name = checked) else it }))
    }

    @Synchronized fun reorderPeers(ids: List<String>) {
        val peers = identity.peers.associateBy { it.id }
        require(ids.size == peers.size && ids.toSet() == peers.keys) { "设备列表已变化，请重试排序" }
        persist(identity.copy(peers = ids.map { peers.getValue(it) }))
    }

    @Synchronized fun revoke(id: String) {
        val device = identity.peers.find { it.id == id }?.deviceId
        persist(
            identity.copy(
                peers = identity.peers.filterNot { it.id == id },
                remotes = identity.remotes.orEmpty().filterNot { device != null && it.id == device },
            ),
        )
        seen.remove(id)
        pending.clear()
    }

    @Synchronized fun devices(): List<LanDeviceView> = identity.peers.map { peer ->
        val last = seen[peer.id]
        LanDeviceView(
            peer.id,
            peer.name,
            peer.deviceId,
            peer.platform ?: "browser",
            peer.pairedAt,
            last,
            if (last != null && now() - last in 0..ONLINE_MS) "ONLINE" else "UNKNOWN",
        )
    }

    @Synchronized fun remotePeers(): List<LanRemotePeer> = identity.remotes.orEmpty()

    @Synchronized fun saveRemote(peer: LanRemotePeer) {
        require(peer.id != identity.id && validDeviceId(peer.id)) { "对方设备身份无效" }
        require(peer.token.length == TOKEN_HEX_LENGTH && peer.token.all { it in "0123456789abcdef" }) { "配对凭证无效" }
        val previous = identity.remotes.orEmpty().find { it.id == peer.id }
        require(previous != null || identity.remotes.orEmpty().size < MAX_PEERS) { "配对设备数量已达上限" }
        val checked = peer.copy(
            name = checkedName(peer.name),
            endpoint = LanEndpoint.normalize(peer.endpoint),
            alias = peer.alias ?: previous?.alias,
        )
        persist(identity.copy(remotes = identity.remotes.orEmpty().filterNot { it.id == peer.id } + checked))
    }

    @Synchronized fun renameRemote(id: String, name: String) {
        val checked = checkedName(name)
        require(identity.remotes.orEmpty().any { it.id == id }) { "设备已不存在" }
        val updated = identity.remotes.orEmpty().map { if (it.id == id) it.copy(alias = checked) else it }
        persist(identity.copy(remotes = updated))
    }

    @Synchronized fun forgetRemote(id: String) {
        persist(
            identity.copy(
                remotes = identity.remotes.orEmpty().filterNot { it.id == id },
                peers = identity.peers.filterNot { it.deviceId == id },
            ),
        )
    }

    @Synchronized fun refreshRemote(expectedToken: String, peer: LanRemotePeer): Boolean {
        val current = identity.remotes.orEmpty().find { it.id == peer.id } ?: return false
        if (current.token != expectedToken) return false
        saveRemote(peer.copy(alias = current.alias, pendingReciprocal = current.pendingReciprocal))
        return true
    }

    @Synchronized fun completeRemotePairing(remote: LanRemotePeer, localEndpoint: String) {
        require(remote.id != identity.id && validDeviceId(remote.id)) { "对方设备身份无效" }
        require(remote.token.length == TOKEN_HEX_LENGTH && remote.token.all { it in "0123456789abcdef" }) { "配对凭证无效" }
        val secret = token()
        val peerId = UUID.randomUUID().toString()
        val incoming = LanPeer(peerId, remote.name, digest(secret), now(), remote.id, "android")
        val reciprocal = LanReciprocalGrant(
            identity.id,
            identity.name,
            LanEndpoint.normalize(localEndpoint),
            secret,
            peerId,
        )
        val saved = remote.copy(
            name = checkedName(remote.name),
            endpoint = LanEndpoint.normalize(remote.endpoint),
            pendingReciprocal = reciprocal,
        )
        require(identity.peers.size < MAX_PEERS || identity.peers.any { it.deviceId == remote.id }) { "配对设备数量已达上限" }
        require(identity.remotes.orEmpty().size < MAX_PEERS || identity.remotes.orEmpty().any { it.id == remote.id }) {
            "配对设备数量已达上限"
        }
        // Both directions commit together; an interrupted reciprocal request can be retried after process death.
        persist(
            identity.copy(
                peers = identity.peers.filterNot { it.deviceId == remote.id } + incoming,
                remotes = identity.remotes.orEmpty().filterNot { it.id == remote.id } + saved,
            ),
        )
    }

    @Synchronized fun acceptReciprocal(authenticated: LanPeer, verifiedRemote: LanRemotePeer) {
        require(authenticated.deviceId == verifiedRemote.id && authenticated.platform == "android") {
            "回程授权与配对设备不一致"
        }
        require(identity.peers.any { it.id == authenticated.id && it.tokenHash == authenticated.tokenHash }) {
            "设备授权已撤销"
        }
        saveRemote(verifiedRemote.copy(pendingReciprocal = null))
    }

    @Synchronized fun reciprocalDelivered(id: String, expectedToken: String, peerId: String) {
        val current = identity.remotes.orEmpty().find { it.id == id } ?: return
        if (current.token != expectedToken || current.pendingReciprocal?.peerId != peerId) return
        persist(
            identity.copy(
                remotes = identity.remotes.orEmpty().map {
                    if (it.id == id) it.copy(pendingReciprocal = null) else it
                },
            ),
        )
    }

    @Synchronized fun authenticate(token: String?): LanPeer? {
        if (token == null || token.length != TOKEN_HEX_LENGTH) return null
        browsers.authenticate(token)?.let {
            seen[it.id] = now()
            return it
        }
        val hash = digest(token)
        val peer = identity.peers.find { constantEquals(it.tokenHash, hash) && !browsers.protected(it.id) }
        peer?.let { seen[it.id] = now() }
        return peer
    }

    /** Authentication and request registration must be atomic with persistent revocation and disconnection. */
    @Synchronized fun authorizeRequest(token: String?, job: Job): LanPeer {
        job.ensureActive()
        val peer = authenticate(token) ?: throw LanAuthorizationException()
        val previous = requests[job]
        require(previous == null || previous.peerId == peer.id) { "请求设备身份已变化" }
        requests[job] = RequestGrant(peer.id, peer.sessionVersion)
        if (previous == null) job.invokeOnCompletion { synchronized(this) { requests.remove(job) } }
        return peer
    }

    @Synchronized internal fun activeRequestCount(peerId: String): Int = requests.values.count { it.peerId == peerId }

    @Synchronized fun browserResult(id: String, proof: String): LanBrowserCredentials? {
        val result = result(id, proof)
        if (result.status != "approved") return null
        val peer = requireNotNull(identity.peers.find { it.id == id }) { "配对授权已撤销" }
        return if (peer.platform == "android") null else browsers.issue(peer, requireNotNull(result.token))
    }

    @Synchronized
    fun restoreBrowser(a: String?, b: String?, resume: Boolean = false, owner: String? = null): LanBrowserRestore =
        browsers.restore(a, b, resume, owner)

    @Synchronized fun autoReceive(id: String, value: Boolean) {
        require(identity.peers.any { it.id == id }) { "设备已不存在" }
        persist(
            identity.copy(
                peers = identity.peers.map {
                    if (it.id ==
                        id
                    ) {
                        it.copy(autoReceiveTransfers = value)
                    } else {
                        it
                    }
                },
            ),
        )
    }

    @Synchronized fun disconnect(id: String) {
        val peer = requireNotNull(identity.peers.find { it.id == id }) { "设备已不存在" }
        require(peer.sessionVersion < Long.MAX_VALUE) { "会话版本已达到上限，请撤销后重新配对" }
        persist(
            identity.copy(
                peers = identity.peers.map {
                    if (it.id == id) it.copy(sessionVersion = it.sessionVersion + 1) else it
                },
                browserGrants = identity.browserGrants.orEmpty().map {
                    if (it.peerId == id) it.copy(suspended = true) else it
                },
            ),
        )
        seen.remove(id)
    }

    @Synchronized fun revokeAll() {
        persist(identity.copy(peers = emptyList(), remotes = emptyList(), browserGrants = emptyList()))
        seen.clear()
        closePairing()
    }

    @Synchronized fun openPairing(): String {
        code = (random.nextInt(CODE_RANGE) + CODE_MIN).toString()
        deadline = now() + PAIRING_MS
        attempts = 0
        return requireNotNull(code)
    }

    @Synchronized fun closePairing() {
        code = null
        pending.clear()
    }

    @Synchronized fun windowCode(): String? = code?.takeIf { now() < deadline && attempts < MAX_ATTEMPTS }

    @Synchronized fun requests(): List<LanPairingRequest> {
        expire()
        return pending.values.filter { it.result.status == "pending" }.map { it.request }
    }

    @Synchronized fun request(
        input: String,
        name: String,
        deviceId: String? = null,
        platform: String = "browser",
    ): LanPairingTicket {
        expire()
        val approveNow = authorize(input)
        require(pending.size < MAX_PENDING && identity.peers.size < MAX_PEERS) { "配对设备数量已达上限" }
        require(platform in setOf("browser", "android")) { "设备类型无效" }
        require(deviceId == null || (validDeviceId(deviceId) && deviceId != identity.id)) { "设备身份无效" }
        require(platform != "android" || deviceId != null) { "Android 设备缺少稳定身份" }
        val request = LanPairingRequest(
            UUID.randomUUID().toString(),
            checkedName(name),
            now() + PAIRING_MS,
            deviceId,
            platform,
        )
        val proof = token()
        pending[request.id] = Pending(request, digest(proof))
        if (approveNow) decide(request.id, true) else onPending?.invoke()
        return LanPairingTicket(request.id, proof)
    }

    /**
     * Empty input asks this device to confirm the new device, which requires no shared secret.
     * A supplied input is always verified: the pairing password when configured, otherwise the opened window code.
     */
    private fun authorize(input: String): Boolean {
        val password = identity.pairingPassword
        if (password != null) return authorizePassword(input, password)
        if (input.isEmpty()) return false
        authorizeWindowCode(input)
        // A window code only proves proximity; the host still confirms the device.
        return false
    }

    private fun authorizePassword(input: String, password: String): Boolean {
        if (now() < passwordLockedUntil) {
            throw LanFailure(LanErrorCode.PAIRING_LOCKED, "配对密码输入次数过多，请稍后再试")
        }
        if (input.isEmpty()) {
            throw LanFailure(
                LanErrorCode.PAIRING_PASSWORD_REQUIRED,
                "对方已设置配对密码，请输入 $PASSWORD_DIGITS 位配对密码",
            )
        }
        verifyPassword(input, password)
        return true
    }

    private fun verifyPassword(input: String, password: String) {
        if (constantEquals(digest(input), password)) {
            passwordFailures = 0
            return
        }
        passwordFailures++
        if (passwordFailures >= MAX_ATTEMPTS) {
            passwordFailures = 0
            passwordLockedUntil = now() + PASSWORD_LOCKOUT_MS
        }
        throw IllegalArgumentException("配对密码不正确")
    }

    private fun authorizeWindowCode(input: String) {
        if (code == null || now() >= deadline || attempts >= MAX_ATTEMPTS) {
            throw LanFailure(LanErrorCode.PAIRING_EXPIRED, "配对窗口已关闭，请在手机重新开启")
        }
        attempts++
        require(constantEquals(input, requireNotNull(code))) { "配对码不正确" }
        code = null
    }

    @Synchronized fun decide(id: String, approve: Boolean) {
        expire()
        val entry = pending[id] ?: throw LanFailure(LanErrorCode.PAIRING_EXPIRED, "配对请求已过期，请重新配对")
        if (entry.result.status != "pending") return
        if (approve) {
            val secret = token()
            val request = entry.request
            val peer = LanPeer(
                request.id,
                request.name,
                digest(secret),
                now(),
                request.deviceId,
                request.platform,
            )
            // A supplied device ID never restores access. Replacement only happens after a fresh code and approval.
            val previous = identity.peers.filterNot { request.deviceId != null && it.deviceId == request.deviceId }
            persist(identity.copy(peers = previous + peer))
            entry.result = LanPairingResult("approved", secret)
        } else {
            entry.result = LanPairingResult("denied")
        }
    }

    @Synchronized fun result(id: String, proof: String): LanPairingResult {
        expire()
        val entry = pending[id] ?: throw LanFailure(LanErrorCode.PAIRING_EXPIRED, "配对请求已过期，请重新配对")
        require(constantEquals(entry.proofHash, digest(proof))) { "配对凭证无效" }
        return entry.result
    }
    private fun expire() {
        pending.entries.removeAll { it.value.request.expiresAt <= now() }
    }
    private fun persist(value: LanIdentity) {
        val retained = value.copy(
            browserGrants = value.browserGrants.orEmpty().filter { grant ->
                value.peers.any { it.id == grant.peerId }
            },
        )
        storage.write(retained)
        identity = retained
        val invalid = requests.filterValues { grant ->
            val current = value.peers.find { it.id == grant.peerId && it.sessionVersion == grant.sessionVersion }
            current == null
        }.keys.toList()
        invalid.forEach { it.cancel(CancellationException("设备配对已撤销或会话已断开")) }
    }
    private fun token() = ByteArray(TOKEN_BYTES).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    companion object {
        const val PAIRING_MS = 120_000L
        private const val PASSWORD_LOCKOUT_MS = 5 * 60_000L
        const val PASSWORD_DIGITS = 6
        val PASSWORD = Regex("[0-9]{$PASSWORD_DIGITS}")
        private const val ONLINE_MS = 45_000L
        private const val MAX_ATTEMPTS = 5
        private const val MAX_PENDING = 8
        private const val MAX_PEERS = 32
        private const val TOKEN_BYTES = 32
        private const val TOKEN_HEX_LENGTH = TOKEN_BYTES * 2
        private const val CODE_RANGE = 900000
        private const val CODE_MIN = 100000
        private const val MAX_NAME = 40
        fun validDeviceId(value: String): Boolean = DEVICE_ID.matches(value)
        private val DEVICE_ID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        fun checkedName(value: String): String {
            val name = value.trim()
            require(
                name.isNotEmpty() && name.codePointCount(0, name.length) <= MAX_NAME && name.none(Char::isISOControl),
            ) {
                "设备名称应为 1–40 个字符，不能包含控制字符"
            }
            return name
        }
        private fun digest(value: String) = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        private fun constantEquals(a: String, b: String): Boolean {
            val left = a.toByteArray(Charsets.UTF_8)
            val right = b.toByteArray(Charsets.UTF_8)
            return MessageDigest.isEqual(left, right)
        }
    }
}
