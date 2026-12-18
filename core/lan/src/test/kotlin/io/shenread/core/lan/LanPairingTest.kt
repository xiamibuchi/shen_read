package io.shenread.core.lan

import com.google.common.truth.Truth.assertThat
import io.shenread.core.contracts.repository.LanFailure
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.UUID

class LanPairingTest {
    private class Storage : LanStateStorage {
        var value: LanIdentity? = null
        var fail = false
        override fun read() = value
        override fun write(value: LanIdentity) {
            check(!fail) { "write failed" }
            this.value = value
        }
    }

    @Test fun restartAndRenamePreserveIdentityAndPairing() {
        val storage = Storage()
        val pairing = LanPairing(storage)
        val identity = pairing.snapshot()
        val ticket = pairing.request(pairing.openPairing(), "电脑")
        pairing.decide(ticket.id, true)
        val token = pairing.result(ticket.id, ticket.proof).token
        pairing.rename("我的书库")
        pairing.renamePeer(ticket.id, "书房电脑")
        val restarted = LanPairing(storage)
        assertThat(restarted.snapshot().id).isEqualTo(identity.id)
        assertThat(restarted.snapshot().hostname).isEqualTo(identity.hostname)
        assertThat(restarted.authenticate(token)?.name).isEqualTo("书房电脑")
        assertThat(storage.value.toString()).doesNotContain(requireNotNull(token))
    }

    @Test fun successfulCodeIsSingleUseAndPhoneApprovalIsRequired() {
        val pairing = LanPairing(Storage())
        val code = pairing.openPairing()
        val ticket = pairing.request(code, "电脑")
        assertThat(pairing.result(ticket.id, ticket.proof).status).isEqualTo("pending")
        assertThat(pairing.snapshot().peers).isEmpty()
        assertThrows(LanFailure::class.java) { pairing.request(code, "其他电脑") }
        assertThrows(IllegalArgumentException::class.java) { pairing.result(ticket.id, "wrong") }
        pairing.decide(ticket.id, true)
        assertThat(pairing.result(ticket.id, ticket.proof).status).isEqualTo("approved")
    }

    @Test fun reorderedPeersSurviveRestartAndRejectStaleLists() {
        val storage = Storage()
        val pairing = LanPairing(storage)
        repeat(2) {
            val ticket = pairing.request(pairing.openPairing(), "设备 $it")
            pairing.decide(ticket.id, true)
        }
        val original = pairing.snapshot().peers.map { it.id }
        pairing.reorderPeers(original.reversed())
        assertThat(LanPairing(storage).snapshot().peers.map { it.id }).isEqualTo(original.reversed())
        assertThrows(IllegalArgumentException::class.java) { pairing.reorderPeers(original.take(1)) }
    }

    @Test fun nativePairingEnablesAutomaticReceiveAndMigratesExistingOptOutWithoutLosingIdentity() {
        val storage = Storage()
        val pairing = LanPairing(storage)
        val ticket = pairing.request(pairing.openPairing(), "阅读平板", UUID.randomUUID().toString(), "android")
        pairing.decide(ticket.id, true)
        val token = pairing.result(ticket.id, ticket.proof).token
        val approved = pairing.snapshot().peers.single()
        assertThat(approved.autoReceiveTransfers).isTrue()
        pairing.autoReceive(ticket.id, false)
        val restarted = LanPairing(storage)
        assertThat(restarted.snapshot().peers.single()).isEqualTo(approved)
        assertThat(restarted.authenticate(token)?.id).isEqualTo(ticket.id)
    }

    @Test fun reciprocalNativePairingAlsoEnablesAutomaticReceive() {
        val pairing = LanPairing(Storage())
        pairing.completeRemotePairing(
            LanRemotePeer(UUID.randomUUID().toString(), "手机", "http://192.168.1.2:8080", "a".repeat(64), 0),
            "http://192.168.1.3:8080",
        )
        assertThat(pairing.snapshot().peers.single().autoReceiveTransfers).isTrue()
    }

    @Test fun revokeRejectsExistingCredentialIncludingLostPairingReceipt() {
        val pairing = LanPairing(Storage())
        val ticket = pairing.request(pairing.openPairing(), "电脑")
        pairing.decide(ticket.id, true)
        val token = pairing.result(ticket.id, ticket.proof).token
        pairing.revoke(ticket.id)
        assertThat(pairing.authenticate(token)).isNull()
        assertThrows(IllegalStateException::class.java) { pairing.result(ticket.id, ticket.proof) }
    }

    @Test fun expiresAndLocksOutGuesses() {
        var time = 0L
        val pairing = LanPairing(Storage()) { time }
        var code = pairing.openPairing()
        time = LanPairing.PAIRING_MS
        assertThrows(LanFailure::class.java) { pairing.request(code, "电脑") }
        code = pairing.openPairing()
        repeat(5) { assertThrows(IllegalArgumentException::class.java) { pairing.request("bad", "电脑") } }
        assertThrows(LanFailure::class.java) { pairing.request(code, "电脑") }
        val ticket = pairing.request(pairing.openPairing(), "电脑")
        time += LanPairing.PAIRING_MS
        assertThrows(IllegalStateException::class.java) { pairing.decide(ticket.id, true) }
    }

    @Test fun failedWritesDoNotPublishPairingRenameOrRevocation() {
        val storage = Storage()
        val pairing = LanPairing(storage)
        val ticket = pairing.request(pairing.openPairing(), "电脑")
        storage.fail = true
        assertThrows(IllegalStateException::class.java) { pairing.decide(ticket.id, true) }
        assertThat(pairing.result(ticket.id, ticket.proof).status).isEqualTo("pending")
        storage.fail = false
        pairing.decide(ticket.id, true)
        val token = pairing.result(ticket.id, ticket.proof).token
        storage.fail = true
        assertThrows(IllegalStateException::class.java) { pairing.rename("new") }
        assertThrows(IllegalStateException::class.java) { pairing.revoke(ticket.id) }
        assertThat(pairing.snapshot().name).isEqualTo("神羊阅读 ${pairing.snapshot().id.take(6)}")
        assertThat(pairing.authenticate(token)).isNotNull()
    }

    @Test fun legacyDefaultNameGetsDistinctSuffixWithoutChangingIdentityOrCustomName() {
        val original = LanIdentity(name = "神羊阅读")
        val storage = Storage().apply { value = original }
        val migrated = LanPairing(storage).snapshot()
        assertThat(migrated.id).isEqualTo(original.id)
        assertThat(migrated.name).isEqualTo("神羊阅读 ${original.id.take(6)}")
        assertThat(migrated.hostname).isEqualTo("shenread-${original.id.take(6)}.local")
        assertThat(storage.value).isEqualTo(migrated)
        storage.value = original.copy(name = "我的平板")
        assertThat(LanPairing(storage).snapshot().name).isEqualTo("我的平板")
    }

    @Test fun lostApprovalReceiptCanBeRecoveredWithoutCreatingAnotherDevice() {
        val pairing = LanPairing(Storage())
        val ticket = pairing.request(pairing.openPairing(), "电脑")
        pairing.decide(ticket.id, true)
        val first = pairing.result(ticket.id, ticket.proof)
        pairing.decide(ticket.id, true)
        assertThat(pairing.result(ticket.id, ticket.proof)).isEqualTo(first)
        assertThat(pairing.snapshot().peers).hasSize(1)
    }
}
