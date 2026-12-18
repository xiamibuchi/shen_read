package io.shenread.core.lan

import com.google.common.truth.Truth.assertThat
import io.shenread.core.contracts.repository.LanFailure
import io.shenread.core.contracts.repository.LanProgressBook
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.UUID

/** A paired device asks for approval unless the host set a password; no shared code is required by default. */
class LanPairingApprovalTest {
    private class Storage : LanStateStorage {
        var value: LanIdentity? = null
        override fun read() = value
        override fun write(value: LanIdentity) {
            this.value = value
        }
    }

    private val device = UUID.randomUUID().toString()

    @Test fun newDeviceWithoutCodeWaitsForApprovalAndCanBeDenied() {
        val pairing = LanPairing(Storage())
        val ticket = pairing.request("", "朋友的手机", device, "android")
        assertThat(pairing.result(ticket.id, ticket.proof).status).isEqualTo("pending")
        assertThat(pairing.requests().single().name).isEqualTo("朋友的手机")
        pairing.decide(ticket.id, false)
        assertThat(pairing.result(ticket.id, ticket.proof).status).isEqualTo("denied")
        assertThat(pairing.snapshot().peers).isEmpty()
    }

    @Test fun approvalPromptNotifiesTheHost() {
        var prompts = 0
        val pairing = LanPairing(Storage()).apply { onPending = { prompts++ } }
        pairing.request("", "平板", device, "android")
        assertThat(prompts).isEqualTo(1)
    }

    @Test fun approvalIsRequiredEvenWhileAnUnusedPairingWindowIsOpen() {
        val pairing = LanPairing(Storage())
        pairing.openPairing()
        val ticket = pairing.request("", "浏览器")
        assertThat(pairing.result(ticket.id, ticket.proof).status).isEqualTo("pending")
    }

    @Test fun staleCodeIsRejectedInsteadOfOpeningAPrompt() {
        val pairing = LanPairing(Storage())
        assertThrows(LanFailure::class.java) { pairing.request("123456", "浏览器") }
        assertThat(pairing.requests()).isEmpty()
    }

    @Test fun passwordReplacesApprovalAndSurvivesRestart() {
        val storage = Storage()
        val pairing = LanPairing(storage)
        pairing.setPairingPassword("246810")
        val restarted = LanPairing(storage)
        assertThat(restarted.pairingPasswordConfigured()).isTrue()
        val ticket = restarted.request("246810", "平板", device, "android")
        assertThat(restarted.result(ticket.id, ticket.proof).status).isEqualTo("approved")
        assertThat(restarted.snapshot().peers).hasSize(1)
        assertThat(storage.value.toString()).doesNotContain("246810")
    }

    @Test fun passwordIsRequiredAndWrongInputIsRejected() {
        val pairing = LanPairing(Storage())
        pairing.setPairingPassword("246810")
        val failure = assertThrows(LanFailure::class.java) { pairing.request("", "平板", device, "android") }
        assertThat(failure.code).isEqualTo(io.shenread.core.contracts.repository.LanErrorCode.PAIRING_PASSWORD_REQUIRED)
        repeat(4) {
            assertThrows(IllegalArgumentException::class.java) { pairing.request("111111", "平板", device, "android") }
        }
        assertThrows(IllegalArgumentException::class.java) { pairing.request("111111", "平板", device, "android") }
        val locked = assertThrows(LanFailure::class.java) {
            pairing.request("246810", "平板", device, "android")
        }
        assertThat(locked.code).isEqualTo(io.shenread.core.contracts.repository.LanErrorCode.PAIRING_LOCKED)
    }

    @Test fun clearingPasswordReturnsToPromptApproval() {
        val pairing = LanPairing(Storage())
        pairing.setPairingPassword("246810")
        pairing.setPairingPassword(null)
        assertThat(pairing.pairingPasswordConfigured()).isFalse()
        val ticket = pairing.request("", "平板", device, "android")
        assertThat(pairing.result(ticket.id, ticket.proof).status).isEqualTo("pending")
    }

    @Test fun invalidPasswordFormatIsRejected() {
        val pairing = LanPairing(Storage())
        assertThrows(IllegalArgumentException::class.java) { pairing.setPairingPassword("12ab") }
        assertThrows(IllegalArgumentException::class.java) { pairing.setPairingPassword("1234567") }
        assertThat(pairing.pairingPasswordConfigured()).isFalse()
    }

    @Test fun transferredBookLinksItselfForReadingProgress() = runTest {
        val links = FakeProgress()
        val coordinator = LanReadingProgressCoordinator(links)
        val link = coordinator.autoLink(device, "book-1")
        assertThat(link?.enabled).isTrue()
        assertThat(links.associated.single().first).isEqualTo(device)
        assertThat(coordinator.autoLink(device, "book-1")).isNull()
        assertThat(links.associated).hasSize(1)
    }

    private class FakeProgress : io.shenread.core.contracts.repository.LanReadingProgressRepository {
        val associated = mutableListOf<Pair<String, String>>()
        override suspend fun books() = listOf(LanProgressBook("book-1", "样张", "txt", "a".repeat(64), "r1"))
        override suspend fun links(deviceId: String?) = associated.map { (device, book) ->
            io.shenread.core.contracts.repository.LanProgressLink(
                device,
                book,
                "样张",
                LanProgressBook(book, "样张", "txt", "a".repeat(64), "r1"),
            )
        }
        override fun observeLinks() =
            kotlinx.coroutines.flow.flowOf(emptyList<io.shenread.core.contracts.repository.LanProgressLink>())
        override fun observePositionChanges(localBookId: String) = kotlinx.coroutines.flow.flowOf(Unit)
        override suspend fun associate(
            deviceId: String,
            localBookId: String,
            remote: LanProgressBook,
        ): io.shenread.core.contracts.repository.LanProgressLink {
            associated += deviceId to localBookId
            return io.shenread.core.contracts.repository.LanProgressLink(deviceId, localBookId, remote.title, remote)
        }
        override suspend fun enable(deviceId: String, localBookId: String, enabled: Boolean) =
            io.shenread.core.contracts.repository.LanProgressLink(
                deviceId,
                localBookId,
                "样张",
                LanProgressBook(localBookId, "样张", "txt", "a".repeat(64), "r1"),
                enabled,
            )
        override suspend fun snapshot(deviceId: String, localBookId: String) = error("unused")
        override suspend fun receive(
            deviceId: String,
            localBookId: String,
            snapshot: io.shenread.core.contracts.repository.LanProgressSnapshot,
        ) = error("unused")
        override suspend fun choose(
            deviceId: String,
            localBookId: String,
            eventId: String,
            expectedHeads: Set<String>,
            expectedPosition: io.shenread.core.model.book.ReadingLocator?,
        ) = error("unused")
        override suspend fun report(deviceId: String, localBookId: String, message: String) = Unit
    }
}
