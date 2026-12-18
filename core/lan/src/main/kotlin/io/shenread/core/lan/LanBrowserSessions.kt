package io.shenread.core.lan

import java.security.MessageDigest
import java.security.SecureRandom

/** Recovery material stays in the encrypted, excluded-from-backup vault. Short access tokens are memory-only. */
data class LanBrowserGrant(
    val peerId: String,
    val recoveryHash: String,
    val recoveryToken: String,
    val previousHash: String?,
    val previousExpiresAt: Long,
    val generation: Long,
    val rotatedAt: Long,
    val expiresAt: Long,
    val suspended: Boolean,
    val awaitingSuccessorAck: Boolean = false,
)

data class LanBrowserCredentials(
    val session: String,
    val recovery: String,
    val slot: Int,
    val sessionSeconds: Int,
    val peerId: String,
)
data class LanBrowserRestore(val status: String, val credentials: LanBrowserCredentials? = null)

/** Called exclusively under LanPairing's monitor, including authentication and persistent revocation. */
internal class LanBrowserSessions(
    private val identity: () -> LanIdentity,
    private val persist: (LanIdentity) -> Unit,
    private val now: () -> Long,
) {
    private data class Session(val peerId: String, val version: Long, val expiresAt: Long)
    private val sessions = linkedMapOf<String, Session>()
    private val random = SecureRandom()

    fun protected(peer: String) = identity().browserGrants.orEmpty().any { it.peerId == peer }

    fun authenticate(token: String): LanPeer? {
        val session = sessions[digest(token)] ?: return null
        if (session.expiresAt <= now()) {
            sessions.remove(digest(token))
            return null
        }
        val value = identity()
        if (value.browserGrants.orEmpty().any { it.peerId == session.peerId && it.suspended }) return null
        return value.peers.find { it.id == session.peerId && it.sessionVersion == session.version }
    }

    fun issue(peer: LanPeer, initialToken: String): LanBrowserCredentials {
        val previous = identity().browserGrants.orEmpty().find { it.peerId == peer.id }
        val grant = previous ?: LanBrowserGrant(
            peer.id, digest(initialToken), initialToken, null, 0, 0,
            now(), now() + RECOVERY_MS, false,
        )
        if (previous == null) save(grant)
        require(!grant.suspended) { "此浏览器已断开，请明确点击重新连接" }
        return credentials(peer, grant)
    }

    fun restore(a: String?, b: String?, resume: Boolean, owner: String?): LanBrowserRestore {
        val supplied = listOfNotNull(a, b).filter { it.length == TOKEN_LENGTH }.map(::digest)
        val found = identity().browserGrants.orEmpty().find { grant ->
            (owner == null || grant.peerId == owner) && matches(grant, supplied)
        } ?: return LanBrowserRestore("unpaired")
        val peer = identity().peers.find { it.id == found.peerId } ?: return LanBrowserRestore("unpaired")
        if (found.suspended && !resume) return LanBrowserRestore("disconnected")
        val currentSupplied = supplied.any { equals(it, found.recoveryHash) }
        var grant = found.copy(suspended = false)
        // A retry carrying only the old token always receives the same successor; it never advances the chain.
        if (currentSupplied && found.awaitingSuccessorAck) {
            // The returned successor proves its cookie reached the browser. Start grace once, without extending
            // the predecessor's original expiration. Retries carrying only the predecessor never renew it.
            grant = grant.copy(
                awaitingSuccessorAck = false,
                previousExpiresAt = minOf(found.previousExpiresAt, now() + ROTATION_MS),
            )
        } else if (currentSupplied && now() - found.rotatedAt >= ROTATION_MS) {
            grant = rotate(grant)
        }
        if (grant != found) save(grant)
        return LanBrowserRestore("connected", credentials(peer, grant))
    }

    private fun matches(grant: LanBrowserGrant, supplied: List<String>): Boolean {
        if (grant.expiresAt <= now()) return false
        return supplied.any { hash ->
            equals(hash, grant.recoveryHash) ||
                (grant.previousExpiresAt > now() && grant.previousHash?.let { equals(hash, it) } == true)
        }
    }

    private fun rotate(grant: LanBrowserGrant): LanBrowserGrant {
        require(grant.generation < Long.MAX_VALUE) { "恢复凭证版本已达到上限，请重新配对" }
        val next = token()
        return grant.copy(
            recoveryHash = digest(next),
            recoveryToken = next,
            previousHash = grant.recoveryHash,
            previousExpiresAt = grant.expiresAt,
            generation = grant.generation + 1,
            rotatedAt = now(),
            expiresAt = now() + RECOVERY_MS,
            awaitingSuccessorAck = true,
        )
    }

    private fun credentials(peer: LanPeer, grant: LanBrowserGrant): LanBrowserCredentials {
        sessions.entries.removeAll {
            it.value.expiresAt <= now() ||
                identity().peers.none { peer -> peer.id == it.value.peerId }
        }
        val owned = sessions.entries.filter { it.value.peerId == peer.id }
        owned.take(maxOf(0, owned.size - MAX_SESSIONS_PER_PEER + 1)).forEach { sessions.remove(it.key) }
        val secret = token()
        sessions[digest(secret)] = Session(peer.id, peer.sessionVersion, now() + SESSION_SECONDS * 1000L)
        return LanBrowserCredentials(
            secret,
            grant.recoveryToken,
            (grant.generation % RECOVERY_SLOTS).toInt(),
            SESSION_SECONDS,
            peer.id,
        )
    }
    private fun save(grant: LanBrowserGrant) {
        persist(
            identity().copy(
                browserGrants =
                    identity().browserGrants.orEmpty().filterNot { it.peerId == grant.peerId } + grant,
            ),
        )
    }
    private fun token() = ByteArray(TOKEN_BYTES).also(random::nextBytes).joinToString("") { "%02x".format(it) }
    private fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    private fun equals(left: String, right: String) = MessageDigest.isEqual(
        left.toByteArray(Charsets.UTF_8),
        right.toByteArray(Charsets.UTF_8),
    )
    companion object {
        const val SESSION_SECONDS = 15 * 60
        const val RECOVERY_SECONDS = 365 * 24 * 60 * 60
        private const val RECOVERY_MS = RECOVERY_SECONDS * 1000L
        private const val ROTATION_MS = 7 * 24 * 60 * 60 * 1000L
        private const val RECOVERY_SLOTS = 2L
        private const val MAX_SESSIONS_PER_PEER = 32
        private const val TOKEN_BYTES = 32
        private const val TOKEN_LENGTH = TOKEN_BYTES * 2
    }
}
