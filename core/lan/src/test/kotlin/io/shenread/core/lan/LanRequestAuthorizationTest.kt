@file:Suppress("MagicNumber")

package io.shenread.core.lan

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Job
import org.junit.Assert.assertThrows
import org.junit.Test

class LanRequestAuthorizationTest {
    private class Storage : LanStateStorage {
        var identity: LanIdentity? = null
        var fail = false
        override fun read() = identity
        override fun write(value: LanIdentity) {
            check(!fail)
            identity = value
        }
    }

    @Test fun revocationCancelsEveryRequestFromItsOwnerAndKeepsOtherDevicesActive() {
        val pairing = LanPairing(Storage())
        val (alice, first) = paired(pairing)
        val (bob, second) = paired(pairing)
        val read = Job()
        val manage = Job()
        val transfer = Job()
        val unrelated = Job()
        try {
            pairing.authorizeRequest(first, read)
            pairing.authorizeRequest(first, manage)
            pairing.authorizeRequest(first, transfer)
            pairing.authorizeRequest(second, unrelated)
            assertThat(pairing.activeRequestCount(alice.id)).isEqualTo(3)
            assertThat(manage.isActive).isTrue()
            assertThat(read.isActive).isTrue()
            assertThat(transfer.isActive).isTrue()
            assertThat(unrelated.isActive).isTrue()
            pairing.revoke(alice.id)
            assertThat(manage.isCancelled).isTrue()
            assertThat(read.isCancelled).isTrue()
            assertThat(transfer.isCancelled).isTrue()
            assertThat(unrelated.isActive).isTrue()
            assertThat(pairing.activeRequestCount(alice.id)).isEqualTo(0)
            assertThat(pairing.activeRequestCount(bob.id)).isEqualTo(1)
        } finally {
            read.cancel()
            manage.cancel()
            transfer.cancel()
            unrelated.cancel()
        }
    }

    @Test fun failedVaultWriteNeverCancelsAuthorizedWorkAndFinishedRequestsAreReleased() {
        val storage = Storage()
        val pairing = LanPairing(storage)
        val (peer, token) = paired(pairing)
        val job = Job()
        pairing.authorizeRequest(token, job)
        storage.fail = true
        assertThrows(IllegalStateException::class.java) { pairing.revoke(peer.id) }
        assertThat(job.isActive).isTrue()
        assertThat(pairing.activeRequestCount(peer.id)).isEqualTo(1)
        job.complete()
        assertThat(pairing.activeRequestCount(peer.id)).isEqualTo(0)
    }

    @Test fun lateRegistrationFailsAfterRevocationWithoutAttachingAnUnauthorizedJob() {
        val pairing = LanPairing(Storage())
        val (peer, token) = paired(pairing)
        val job = Job()
        try {
            pairing.revoke(peer.id)
            assertThrows(LanAuthorizationException::class.java) {
                pairing.authorizeRequest(token, job)
            }
        } finally {
            job.cancel()
        }
    }

    private fun paired(pairing: LanPairing): Pair<LanPeer, String> {
        val ticket = pairing.request(pairing.openPairing(), "电脑")
        pairing.decide(ticket.id, true)
        val token = requireNotNull(pairing.result(ticket.id, ticket.proof).token)
        return requireNotNull(pairing.authenticate(token)) to token
    }
}
