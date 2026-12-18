package io.shenread.core.lan

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import io.shenread.core.contracts.repository.LanErrorCode
import io.shenread.core.contracts.repository.LanFailure
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.UUID

class LanPairingPermissionsTest {
    private class Storage : LanStateStorage {
        var value: LanIdentity? = null
        var fail = false
        override fun read() = value
        override fun write(value: LanIdentity) {
            check(!fail)
            this.value = value
        }
    }
    private fun approve(pairing: LanPairing, device: String? = null): Pair<LanPeer, String> {
        val ticket = pairing.request(pairing.openPairing(), "设备", device, if (device == null) "browser" else "android")
        pairing.decide(ticket.id, true)
        val secret = requireNotNull(pairing.result(ticket.id, ticket.proof).token)
        return requireNotNull(pairing.authenticate(secret)) to secret
    }

    @Test fun defaultPairingGrantsOneTrustedDeviceIdentityWithoutPermissionFields() {
        val pairing = LanPairing(Storage())
        val (peer, token) = approve(pairing)
        val request = kotlinx.coroutines.Job()
        try {
            assertThat(pairing.authorizeRequest(token, request).id).isEqualTo(peer.id)
            assertThat(Gson().toJson(pairing.devices())).doesNotContain("permissions")
            assertThat(Gson().toJson(peer)).doesNotContain("permissions")
        } finally {
            request.cancel()
        }
    }

    @Test fun aSuppliedStableDeviceIdCannotResumeAccessAndFreshApprovedRepairRevokesTheOldToken() {
        val pairing = LanPairing(Storage())
        val device = UUID.randomUUID().toString()
        val (old, secret) = approve(pairing, device)
        val closed = assertThrows(LanFailure::class.java) {
            pairing.request("000000", "伪造设备", device, "android")
        }
        assertThat(closed.code).isEqualTo(LanErrorCode.PAIRING_EXPIRED)
        val (_, replacement) = approve(pairing, device)
        assertThat(pairing.devices()).hasSize(1)
        assertThat(pairing.authenticate(secret)).isNull()
        assertThat(pairing.authenticate(replacement)?.id).isNotEqualTo(old.id)
    }

    @Test fun legacyGsonPeerDefaultsAreNormalizedAtTheStorageBoundary() {
        val id = UUID.randomUUID().toString()
        val peerId = UUID.randomUUID().toString()
        val json = """{"id":"$id","name":"书库","peers":[{"id":"$peerId","name":"旧电脑","tokenHash":"${"a".repeat(
            64,
        )}","pairedAt":1}]}"""
        val identity = LanStateValidation.normalize(Gson().fromJson(json, LanIdentity::class.java))
        assertThat(identity.peers.single().id).isEqualTo(peerId)
        assertThat(identity.peers.single().platform).isEqualTo("browser")
        assertThat(identity.remotes).isEmpty()
    }

    @Test fun deviceProjectionNeverLeaksHashesOrReverseCredentialsAndDoesNotInventOnlineStateAfterRestart() {
        val storage = Storage()
        var now = 0L
        val pairing = LanPairing(storage) { now }
        approve(pairing)
        assertThat(pairing.devices().single().connection).isEqualTo("ONLINE")
        now = 60_000L
        assertThat(pairing.devices().single().connection).isEqualTo("UNKNOWN")
        assertThat(Gson().toJson(pairing.devices())).doesNotContain("tokenHash")
        assertThat(Gson().toJson(pairing.devices())).doesNotContain("token")
        assertThat(LanPairing(storage).devices().single().lastConnectedAt).isNull()
    }

    @Test fun mutualPairingCommitsBothDirectionsAndPersistsTheRetryUntilTheExactAcknowledgement() {
        val storage = Storage()
        val pairing = LanPairing(storage)
        val remote = LanRemotePeer(
            UUID.randomUUID().toString(),
            "手机 A",
            "http://192.168.1.2:18765",
            "a".repeat(64),
            1,
        )
        pairing.completeRemotePairing(remote, "http://192.168.1.3:18765")
        val saved = pairing.remotePeers().single()
        val grant = requireNotNull(saved.pendingReciprocal)
        assertThat(pairing.authenticate(grant.token)?.deviceId).isEqualTo(remote.id)
        val restarted = LanPairing(storage)
        assertThat(restarted.remotePeers().single().pendingReciprocal).isEqualTo(grant)
        restarted.reciprocalDelivered(remote.id, "bad", grant.peerId)
        assertThat(restarted.remotePeers().single().pendingReciprocal).isNotNull()
        restarted.reciprocalDelivered(remote.id, saved.token, grant.peerId)
        assertThat(restarted.remotePeers().single().pendingReciprocal).isNull()
    }

    @Test fun failedMutualPairingWriteLeavesBothDirectionsUntouched() {
        val storage = Storage()
        val pairing = LanPairing(storage)
        storage.fail = true
        val remote = LanRemotePeer(
            UUID.randomUUID().toString(),
            "手机 A",
            "http://192.168.1.2:18765",
            "a".repeat(64),
            1,
        )
        assertThrows(IllegalStateException::class.java) {
            pairing.completeRemotePairing(remote, "http://192.168.1.3:18765")
        }
        assertThat(pairing.remotePeers()).isEmpty()
        assertThat(pairing.devices()).isEmpty()
    }

    @Test fun reciprocalRequiresTheExactStillAuthorizedAndroidDeviceAndRevokeRemovesBothDirections() {
        val pairing = LanPairing(Storage())
        val remoteId = UUID.randomUUID().toString()
        val (peer, _) = approve(pairing, remoteId)
        val remote = LanRemotePeer(remoteId, "手机 B", "http://192.168.1.2:18765", "b".repeat(64), 1)
        assertThrows(IllegalArgumentException::class.java) {
            pairing.acceptReciprocal(peer, remote.copy(id = UUID.randomUUID().toString()))
        }
        pairing.acceptReciprocal(peer, remote)
        assertThat(pairing.remotePeers()).hasSize(1)
        pairing.revoke(peer.id)
        assertThat(pairing.remotePeers()).isEmpty()
        assertThrows(IllegalArgumentException::class.java) { pairing.acceptReciprocal(peer, remote) }
    }

    @Test fun aLateProbeCannotRestoreForgottenOrRepairedCredentials() {
        val pairing = LanPairing(Storage())
        val remote = LanRemotePeer(
            UUID.randomUUID().toString(),
            "手机",
            "http://192.168.1.2:18765",
            "a".repeat(64),
            1,
        )
        pairing.saveRemote(remote)
        pairing.saveRemote(remote.copy(token = "b".repeat(64)))
        assertThat(pairing.refreshRemote(remote.token, remote)).isFalse()
        pairing.forgetRemote(remote.id)
        assertThat(pairing.refreshRemote("b".repeat(64), remote)).isFalse()
        assertThat(pairing.remotePeers()).isEmpty()
    }
}
