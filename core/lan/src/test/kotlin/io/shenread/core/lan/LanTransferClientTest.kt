@file:Suppress("MagicNumber")

package io.shenread.core.lan

import com.google.common.truth.Truth.assertThat
import io.shenread.core.contracts.repository.LanArchiveDescription
import io.shenread.core.contracts.repository.LanArchivePreview
import io.shenread.core.contracts.repository.LanImportReceipt
import io.shenread.core.contracts.repository.LanTransferDecision
import io.shenread.core.contracts.repository.LanTransferExportRequest
import io.shenread.core.contracts.repository.LanTransferKind
import io.shenread.core.contracts.repository.LanTransferRepository
import io.shenread.core.contracts.repository.WebBook
import io.shenread.core.contracts.repository.WebChapter
import io.shenread.core.contracts.repository.WebHandoff
import io.shenread.core.contracts.repository.WebReadingRepository
import io.shenread.core.model.book.ReadingLocator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.ServerSocket
import java.net.URI
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Real HTTP sockets and task files cover manual approval and trusted automatic import. */
class LanTransferClientTest {
    @get:Rule val temporary = TemporaryFolder()
    private class Storage : LanStateStorage {
        var value: LanIdentity? = null
        override fun read() = value
        override fun write(value: LanIdentity) {
            this.value = value
        }
    }
    private class Archives(val bytes: ByteArray) : LanTransferRepository {
        var commits = 0
        var previews = 0
        override suspend fun export(request: LanTransferExportRequest, destination: String): LanArchiveDescription {
            File(URI(destination)).writeBytes(bytes)
            return LanArchiveDescription("图书", "图书.lgrb")
        }
        override suspend fun preview(kind: LanTransferKind, uri: String): LanArchivePreview {
            previews++
            require(File(URI(uri)).readBytes().contentEquals(bytes))
            return LanArchivePreview("private-token", "图书", decisions = listOf(LanTransferDecision.ADD_NEW))
        }
        override suspend fun commit(
            kind: LanTransferKind,
            token: String,
            decision: LanTransferDecision,
        ): LanImportReceipt {
            commits++
            return LanImportReceipt(bookId = "book")
        }
        override suspend fun discard(kind: LanTransferKind, token: String) = Unit
    }
    private val library = object : WebReadingRepository {
        override suspend fun books(): List<WebBook> = emptyList()
        override suspend fun read(id: String, chapter: Int?, offset: Long?): WebChapter = error("not used")
        override suspend fun handoff(id: String, request: WebHandoff): ReadingLocator = error("not used")
    }

    @Test fun pushResumesAnExistingMissingBlockAndWaitsForRecipientConfirmation() = runBlocking {
        val bytes = ByteArray(LanTransferEngine.CHUNK_BYTES + 137) { (it % 251).toByte() }
        val senderArchive = Archives(bytes)
        val receiverArchive = Archives(bytes)
        val sender = LanTransferEngine(temporary.newFolder(), senderArchive, Dispatchers.IO)
        val receiver = LanTransferEngine(temporary.newFolder(), receiverArchive, Dispatchers.IO)
        val pairing = LanPairing(Storage())
        val ticket = pairing.request(pairing.openPairing(), "发送设备")
        pairing.decide(ticket.id, true)
        val token = requireNotNull(pairing.result(ticket.id, ticket.proof).token)
        val id = sender.createExport("recipient", LanTransferExportRequest(LanTransferKind.BOOK, "book")).id
        val prepared = withTimeout(10_000) {
            var task = sender.status("recipient", id)
            while (task.state == LanTransferState.PREPARING) {
                delay(10)
                task = sender.status("recipient", id)
            }
            task
        }
        val manifest = requireNotNull(prepared.manifest)
        receiver.receive(ticket.id, manifest)
        receiver.putChunk(ticket.id, id, 0, sender.readChunk("recipient", id, 0))
        assertThat(receiver.status(ticket.id, id).missingChunks).containsExactly(1)
        val port = ServerSocket(0).use { it.localPort }
        val server = LanHttpServer(pairing, library, { null }, setOf("127.0.0.1"), port = port, transfers = receiver)
        val client = LanTransferClient(sender, Dispatchers.IO)
        try {
            server.start()
            val result = client.push("recipient", "http://127.0.0.1:$port", token, id)
            assertThat(result.state).isEqualTo(LanTransferState.VERIFIED)
            assertThat(result.missingChunks).isEmpty()
            assertThat(receiverArchive.commits).isEqualTo(0)
            assertThat(sender.status("recipient", id).state).isEqualTo(LanTransferState.DELIVERED)
            val again = client.push("recipient", "http://127.0.0.1:$port", token, id)
            assertThat(again.state).isEqualTo(LanTransferState.VERIFIED)
            assertThat(receiverArchive.commits).isEqualTo(0)
            val preview = requireNotNull(receiver.preview(ticket.id, id).preview)
            receiver.commit(ticket.id, id, LanTransferCommitRequest(preview.id, LanTransferDecision.ADD_NEW))
            assertThat(receiverArchive.commits).isEqualTo(1)
        } finally {
            client.pause()
            sender.pause()
            receiver.pause()
            server.stop()
        }
    }

    @Test fun stopCancelsAResponseBodyReadInsteadOfWaitingForNetworkTimeout() = runBlocking {
        cancelsResponseBodyRead(peerOnly = false)
    }

    @Test fun androidSenderWaitsForTrustedNativeApprovalBeforeUploadingAnyBytes() = runBlocking {
        nativeApprovalFlow(decline = false)
    }

    @Test fun declinedNativeReceiveCancelsTheSenderWithoutImportingOrUploading() = runBlocking {
        nativeApprovalFlow(decline = true)
    }

    @Test fun pairedNativeDeviceAutomaticallyImportsByDefaultWhenThereIsNoConflict() = runBlocking {
        nativeApprovalFlow(decline = false, automatic = true)
    }

    private suspend fun nativeApprovalFlow(decline: Boolean, automatic: Boolean = false) = coroutineScope {
        val bytes = "native approval archive".toByteArray()
        val senderArchive = Archives(bytes)
        val receiverArchive = Archives(bytes)
        val sender = LanTransferEngine(temporary.newFolder(), senderArchive, Dispatchers.IO)
        val receiver = LanTransferEngine(temporary.newFolder(), receiverArchive, Dispatchers.IO)
        val pairing = LanPairing(Storage())
        val ticket = pairing.request(pairing.openPairing(), "手机发送端", UUID.randomUUID().toString(), "android")
        pairing.decide(ticket.id, true)
        // Keep the legacy manual protocol covered; the normal paired-device path needs no opt-in.
        if (!automatic) pairing.autoReceive(ticket.id, false)
        val token = requireNotNull(pairing.result(ticket.id, ticket.proof).token)
        val id = sender.createExport("recipient", LanTransferExportRequest(LanTransferKind.BOOK, "book")).id
        val port = ServerSocket(0).use { it.localPort }
        val server = LanHttpServer(pairing, library, { null }, setOf("127.0.0.1"), port = port, transfers = receiver)
        val client = LanTransferClient(sender, Dispatchers.IO)
        try {
            server.start()
            val sending = async { runCatching { client.push("recipient", "http://127.0.0.1:$port", token, id) } }
            withTimeout(10_000) { while (receiver.list(ticket.id).isEmpty()) delay(10) }
            if (!automatic) {
                val pending = receiver.status(ticket.id, id)
                assertThat(pending.state).isEqualTo(LanTransferState.WAITING_APPROVAL)
                assertThat(pending.receivedBytes).isEqualTo(0)
                assertThat(sending.isCompleted).isFalse()
                assertThat(receiverArchive.previews).isEqualTo(0)
                if (decline) receiver.decline(ticket.id, id) else receiver.approve(ticket.id, id)
            }
            val result = withTimeout(10_000) { sending.await() }
            if (decline) {
                assertThat(result.isFailure).isTrue()
                assertThat(receiver.status(ticket.id, id).receivedBytes).isEqualTo(0)
                assertThat(sender.status("recipient", id).state).isEqualTo(LanTransferState.CANCELLED)
            } else {
                assertThat(result.getOrThrow().state)
                    .isEqualTo(if (automatic) LanTransferState.COMPLETED else LanTransferState.VERIFIED)
                assertThat(sender.status("recipient", id).state).isEqualTo(LanTransferState.DELIVERED)
            }
            assertThat(receiverArchive.commits).isEqualTo(if (automatic) 1 else 0)
            assertThat(receiverArchive.previews).isEqualTo(if (automatic) 1 else 0)
        } finally {
            client.pause()
            sender.pause()
            receiver.pause()
            server.stop()
        }
    }

    @Test fun revokingOnePeerCancelsItsBodyReadAndBlocksLateSendRegistration() = runBlocking {
        cancelsResponseBodyRead(peerOnly = true)
    }

    // This fixture distinguishes carriage returns and line feeds explicitly.
    @Suppress("StringShouldBeRawString")
    private suspend fun cancelsResponseBodyRead(peerOnly: Boolean) = coroutineScope {
        val archives = Archives("archive".toByteArray())
        val engine = LanTransferEngine(temporary.newFolder(), archives, Dispatchers.IO)
        val id = engine.createExport("recipient", LanTransferExportRequest(LanTransferKind.BOOK, "book")).id
        withTimeout(10_000) { while (engine.status("recipient", id).state == LanTransferState.PREPARING) delay(10) }
        val server = ServerSocket(0)
        val headersSent = CountDownLatch(1)
        val release = CountDownLatch(1)
        val worker = thread(isDaemon = true, name = "lan-slow-body-fixture") {
            server.accept().use { socket ->
                val reader = socket.getInputStream().bufferedReader()
                while (!reader.readLine().isNullOrEmpty()) { /* drain request headers */ }
                socket.getOutputStream().apply {
                    write(
                        (
                            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 10000\r\n" +
                                "Connection: close\r\n\r\n{"
                            ).toByteArray(),
                    )
                    flush()
                }
                headersSent.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        val client = LanTransferClient(engine, Dispatchers.IO)
        val endpoint = "http://127.0.0.1:${server.localPort}"
        val token = "a".repeat(64)
        val sending = launch(Dispatchers.IO) { runCatching { client.push("recipient", endpoint, token, id) } }
        try {
            assertThat(headersSent.await(5, TimeUnit.SECONDS)).isTrue()
            withTimeout(3000) {
                if (peerOnly) client.pausePeer("recipient") else client.pause()
                sending.join()
            }
            assertThat(engine.status("recipient", id).state).isEqualTo(LanTransferState.READY)
            assertThat(client.status.value.single().sending).isFalse()
            val blocked = runCatching { client.push("recipient", endpoint, token, id) }.exceptionOrNull()
            assertThat(blocked).isInstanceOf(IllegalStateException::class.java)
            if (peerOnly) {
                client.allowPeer("recipient")
                val unblocked = runCatching { client.push("recipient", endpoint, token, "missing") }.exceptionOrNull()
                assertThat(unblocked?.message).doesNotContain("已撤销")
                assertThat(unblocked?.message).doesNotContain("已停止")
            }
        } finally {
            client.pause()
            release.countDown()
            server.close()
            worker.join(2000)
            engine.pause()
        }
    }
}
