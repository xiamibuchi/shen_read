package io.shenread.core.lan

/** Gson may omit Kotlin defaults for records with required constructor arguments. Normalize at the vault boundary. */
internal object LanStateValidation {
    fun normalize(value: LanIdentity): LanIdentity {
        require(LanPairing.validDeviceId(value.id)) { "局域网身份文件无效" }
        require(value.peers.size <= MAX_DEVICES && value.remotes.orEmpty().size <= MAX_DEVICES) { "局域网设备记录过多" }
        val peers = value.peers.map { peer ->
            require(LanPairing.validDeviceId(peer.id) && secret(peer.tokenHash) && peer.pairedAt >= 0) { "局域网授权记录无效" }
            require(peer.deviceId == null || (LanPairing.validDeviceId(peer.deviceId) && peer.deviceId != value.id)) {
                "局域网设备身份无效"
            }
            val platform = peer.platform ?: "browser"
            require(platform in setOf("browser", "android") && (platform != "android" || peer.deviceId != null)) {
                "局域网设备类型无效"
            }
            peer.copy(
                name = LanPairing.checkedName(peer.name),
                platform = platform,
                // The native UI no longer exposes an opt-in; existing paired devices receive the same default.
                autoReceiveTransfers = platform == "android" || peer.autoReceiveTransfers,
            )
        }
        require(peers.map { it.id }.distinct().size == peers.size) { "局域网授权记录重复" }
        val remotes = value.remotes.orEmpty().map { remote ->
            require(
                LanPairing.validDeviceId(remote.id) && remote.id != value.id && secret(remote.token) &&
                    remote.pairedAt >= 0,
            ) {
                "局域网连接记录无效"
            }
            require(remote.peerId == null || LanPairing.validDeviceId(remote.peerId)) { "局域网回程授权标识无效" }
            remote.copy(
                name = LanPairing.checkedName(remote.name),
                endpoint = LanEndpoint.normalize(remote.endpoint),
                alias = remote.alias?.let(LanPairing::checkedName),
                pendingReciprocal = remote.pendingReciprocal?.let { grant ->
                    require(
                        grant.id == value.id && secret(grant.token) && peers.any {
                            it.id == grant.peerId && it.deviceId == remote.id
                        },
                    ) { "局域网回程授权不一致" }
                    grant.copy(
                        name = LanPairing.checkedName(grant.name),
                        endpoint = LanEndpoint.normalize(grant.endpoint),
                    )
                },
            )
        }
        require(remotes.map { it.id }.distinct().size == remotes.size) { "局域网连接记录重复" }
        val browserGrants = value.browserGrants.orEmpty().filter { grant -> peers.any { it.id == grant.peerId } }
        validateBrowserGrants(browserGrants)
        require(peers.all { it.sessionVersion >= 0 }) { "局域网会话版本无效" }
        val pairingPassword = value.pairingPassword
        require(pairingPassword == null || secret(pairingPassword)) { "配对密码记录无效" }
        return value.copy(
            name = LanPairing.checkedName(value.name),
            peers = peers,
            remotes = remotes,
            browserGrants = browserGrants,
            pairingPassword = pairingPassword,
        )
    }
    private fun validateBrowserGrants(browserGrants: List<LanBrowserGrant>) {
        val unique = browserGrants.map { it.peerId }.distinct().size == browserGrants.size
        require(browserGrants.size <= MAX_DEVICES && unique) {
            "浏览器恢复授权记录无效"
        }
        browserGrants.forEach { grant ->
            require(
                secret(grant.recoveryHash) && secret(grant.recoveryToken) &&
                    (grant.previousHash == null || secret(grant.previousHash)) && grant.generation >= 0 &&
                    grant.rotatedAt >= 0 && grant.expiresAt >= grant.rotatedAt,
            ) { "浏览器恢复授权记录损坏" }
        }
    }
    private fun secret(value: String): Boolean = value.length == SECRET_LENGTH && value.all { it in "0123456789abcdef" }
    private const val SECRET_LENGTH = 64
    private const val MAX_DEVICES = 32
}
