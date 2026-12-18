@file:Suppress("MagicNumber")

package io.shenread.core.lan

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Job
import org.junit.Assert.assertThrows
import org.junit.Test

class LanBrowserSessionsTest {
    private class Storage : LanStateStorage {
        var identity: LanIdentity? = null
        var fail = false
        override fun read() = identity
        override fun write(value: LanIdentity) {
            check(!fail)
            identity = value
        }
    }
    private data class Fixture(val pairing: LanPairing, val peer: String, val credentials: LanBrowserCredentials)
    private fun paired(storage: Storage, now: () -> Long): Fixture {
        val pairing = LanPairing(storage, now)
        val ticket = pairing.request(pairing.openPairing(), "电脑")
        pairing.decide(ticket.id, true)
        return Fixture(pairing, ticket.id, requireNotNull(pairing.browserResult(ticket.id, ticket.proof)))
    }

    @Test fun recoveryCredentialsNeverAuthorizeBusinessAndShortSessionsExpireWithoutLosingPairing() {
        var now = 0L
        val fixture = paired(Storage()) { now }
        assertThat(fixture.pairing.authenticate(fixture.credentials.recovery)).isNull()
        assertThat(fixture.pairing.authenticate(fixture.credentials.session)?.id).isEqualTo(fixture.peer)
        now += LanBrowserSessions.SESSION_SECONDS * 1000L
        assertThat(fixture.pairing.authenticate(fixture.credentials.session)).isNull()
        val restored = fixture.pairing.restoreBrowser(fixture.credentials.recovery, null)
        assertThat(restored.status).isEqualTo("connected")
        assertThat(fixture.pairing.authenticate(restored.credentials?.session)?.id).isEqualTo(fixture.peer)
    }

    @Test fun processRestartDiscardsAccessSessionsButDurableRecoveryKeepsTheSamePairedIdentity() {
        val storage = Storage()
        val fixture = paired(storage) { 0L }
        val restarted = LanPairing(storage) { 0L }
        assertThat(restarted.authenticate(fixture.credentials.session)).isNull()
        val restored = restarted.restoreBrowser(fixture.credentials.recovery, null)
        assertThat(restarted.authenticate(restored.credentials?.session)?.id).isEqualTo(fixture.peer)
        assertThat(restarted.snapshot().peers).hasSize(1)
    }

    @Test fun aLostRotationReceiptRetriesTheSameSuccessorAcrossRestartAndMultipleTabs() {
        var now = 0L
        val storage = Storage()
        val fixture = paired(storage) { now }
        now = 7 * 24 * 60 * 60 * 1000L
        val first = requireNotNull(fixture.pairing.restoreBrowser(fixture.credentials.recovery, null).credentials)
        assertThat(first.recovery).isNotEqualTo(fixture.credentials.recovery)
        assertThat(first.slot).isNotEqualTo(fixture.credentials.slot)
        val restarted = LanPairing(storage) { now }
        val retry = requireNotNull(restarted.restoreBrowser(fixture.credentials.recovery, null).credentials)
        assertThat(retry.recovery).isEqualTo(first.recovery)
        val otherTab =
            requireNotNull(restarted.restoreBrowser(first.recovery, fixture.credentials.recovery).credentials)
        assertThat(otherTab.recovery).isEqualTo(first.recovery)
        assertThat(restarted.authenticate(retry.session)?.id).isEqualTo(fixture.peer)
        assertThat(restarted.authenticate(otherTab.session)?.id).isEqualTo(fixture.peer)
    }

    @Test fun failedRotationWriteKeepsTheOriginalRecoveryAndActiveWorkValid() {
        var now = 0L
        val storage = Storage()
        val fixture = paired(storage) { now }
        now = 7 * 24 * 60 * 60 * 1000L
        storage.fail = true
        assertThrows(IllegalStateException::class.java) {
            fixture.pairing.restoreBrowser(fixture.credentials.recovery, null)
        }
        storage.fail = false
        assertThat(fixture.pairing.restoreBrowser(fixture.credentials.recovery, null).status).isEqualTo("connected")
    }

    @Test fun phoneDisconnectCancelsWorkAndSuspendsAutomaticRecoveryUntilExplicitResume() {
        val fixture = paired(Storage()) { 0L }
        val job = Job()
        fixture.pairing.authorizeRequest(fixture.credentials.session, job)
        fixture.pairing.disconnect(fixture.peer)
        assertThat(job.isCancelled).isTrue()
        assertThat(fixture.pairing.authenticate(fixture.credentials.session)).isNull()
        assertThat(fixture.pairing.restoreBrowser(fixture.credentials.recovery, null).status).isEqualTo("disconnected")
        val resumed = fixture.pairing.restoreBrowser(fixture.credentials.recovery, null, true)
        assertThat(fixture.pairing.authenticate(resumed.credentials?.session)?.id).isEqualTo(fixture.peer)
    }

    @Test fun revokingAllCancelsAllSessionsAndRecoveryWithoutDeletingBooksOrRecreatingPeers() {
        val fixture = paired(Storage()) { 0L }
        val job = Job()
        fixture.pairing.authorizeRequest(fixture.credentials.session, job)
        fixture.pairing.revokeAll()
        assertThat(job.isCancelled).isTrue()
        assertThat(fixture.pairing.authenticate(fixture.credentials.session)).isNull()
        assertThat(
            fixture.pairing.restoreBrowser(fixture.credentials.recovery, null, true).status,
        ).isEqualTo("unpaired")
        assertThat(fixture.pairing.snapshot().peers).isEmpty()
    }

    @Test fun unrelatedDeviceRevocationKeepsAnExistingBrowserSessionAndItsWork() {
        val storage = Storage()
        val fixture = paired(storage) { 0L }
        val second = fixture.pairing.request(fixture.pairing.openPairing(), "第二台电脑")
        fixture.pairing.decide(second.id, true)
        val work = Job()
        try {
            fixture.pairing.authorizeRequest(fixture.credentials.session, work)
            fixture.pairing.revoke(second.id)
            assertThat(work.isActive).isTrue()
            assertThat(fixture.pairing.authenticate(fixture.credentials.session)?.id).isEqualTo(fixture.peer)
        } finally {
            work.cancel()
        }
    }

    @Test fun previousRecoveryGraceHasAFixedDeadlineAndRetriesCannotKeepItAliveForever() {
        var now = 0L
        val fixture = paired(Storage()) { now }
        now = 7 * 24 * 60 * 60 * 1000L
        val successor = requireNotNull(fixture.pairing.restoreBrowser(fixture.credentials.recovery, null).credentials)
        fixture.pairing.restoreBrowser(successor.recovery, fixture.credentials.recovery)
        now += 6 * 24 * 60 * 60 * 1000L
        assertThat(fixture.pairing.restoreBrowser(fixture.credentials.recovery, null).status).isEqualTo("connected")
        now += 24 * 60 * 60 * 1000L
        assertThat(fixture.pairing.restoreBrowser(fixture.credentials.recovery, null).status).isEqualTo("unpaired")
    }

    @Test fun aCookieSlotLeftFromAnotherPairingCannotRestoreThatOtherDevicesIdentity() {
        val storage = Storage()
        val first = paired(storage) { 0L }
        val ticket = first.pairing.request(first.pairing.openPairing(), "新的电脑授权")
        first.pairing.decide(ticket.id, true)
        val second = requireNotNull(first.pairing.browserResult(ticket.id, ticket.proof))
        val restored = first.pairing.restoreBrowser(first.credentials.recovery, second.recovery, owner = second.peerId)
        assertThat(first.pairing.authenticate(restored.credentials?.session)?.id).isEqualTo(second.peerId)
    }

    @Test fun autoReceiveDefaultsToAskingAndChangingItKeepsTheSamePairing() {
        val fixture = paired(Storage()) { 0L }
        assertThat(fixture.pairing.snapshot().peers.single().autoReceiveTransfers).isFalse()
        fixture.pairing.autoReceive(fixture.peer, true)
        assertThat(fixture.pairing.snapshot().peers.single().autoReceiveTransfers).isTrue()
        assertThat(fixture.pairing.authenticate(fixture.credentials.session)?.id).isEqualTo(fixture.peer)
    }

    @Test fun anUnacknowledgedRotationReceiptCanBeRecoveredOnDay90WithoutPairingAgain() {
        var now = 0L
        val storage = Storage()
        val fixture = paired(storage) { now }
        now = 7 * DAY_MS
        val lost = requireNotNull(fixture.pairing.restoreBrowser(fixture.credentials.recovery, null).credentials)
        now = 90 * DAY_MS
        val restarted = LanPairing(storage) { now }
        val recovered = requireNotNull(restarted.restoreBrowser(fixture.credentials.recovery, null).credentials)
        assertThat(recovered.recovery).isEqualTo(lost.recovery)
        assertThat(restarted.authenticate(recovered.session)?.id).isEqualTo(fixture.peer)
        assertThat(restarted.snapshot().peers).hasSize(1)
        assertThat(restarted.snapshot().browserGrants?.single()?.awaitingSuccessorAck).isTrue()
        restarted.restoreBrowser(recovered.recovery, fixture.credentials.recovery)
        now = 96 * DAY_MS
        assertThat(restarted.restoreBrowser(fixture.credentials.recovery, null).status).isEqualTo("connected")
        now = 97 * DAY_MS
        assertThat(restarted.restoreBrowser(fixture.credentials.recovery, null).status).isEqualTo("unpaired")
    }

    @Test fun unacknowledgedPredecessorRetriesNeverExtendItsOriginalOneYearLifetime() {
        var now = 0L
        val fixture = paired(Storage()) { now }
        now = 7 * DAY_MS
        val successor = requireNotNull(fixture.pairing.restoreBrowser(fixture.credentials.recovery, null).credentials)
        for (day in listOf(90, 180, 364)) {
            now = day * DAY_MS
            val retry = requireNotNull(fixture.pairing.restoreBrowser(fixture.credentials.recovery, null).credentials)
            assertThat(retry.recovery).isEqualTo(successor.recovery)
        }
        now = 365 * DAY_MS
        assertThat(fixture.pairing.restoreBrowser(fixture.credentials.recovery, null).status).isEqualTo("unpaired")
    }

    private companion object {
        const val DAY_MS = 24 * 60 * 60 * 1000L
    }
}
