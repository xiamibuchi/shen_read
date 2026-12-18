@file:Suppress("MagicNumber")

package io.shenread.core.lan

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import io.shenread.core.contracts.repository.LanArchiveDescription
import io.shenread.core.contracts.repository.LanArchivePreview
import io.shenread.core.contracts.repository.LanImportReceipt
import io.shenread.core.contracts.repository.LanTransferDecision
import io.shenread.core.contracts.repository.LanTransferExportRequest
import io.shenread.core.contracts.repository.LanTransferKind
import io.shenread.core.contracts.repository.LanTransferRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class LanTransferEngineTest {
    @get:Rule val temporary = TemporaryFolder()

    private class Archives(val bytes: ByteArray = "exported archive".toByteArray()) : LanTransferRepository {
        var previews = 0
        var commits = 0
        var exports = 0
        var failAfterCommit = false
        var existing = false
        var failExport = false
        var exportGate: CompletableDeferred<Unit>? = null
        var exportCleanupGate: CompletableDeferred<Unit>? = null
        override suspend fun export(request: LanTransferExportRequest, destination: String): LanArchiveDescription {
            exports++
            try {
                exportGate?.await()
            } finally {
                exportCleanupGate?.let { withContext(NonCancellable) { it.await() } }
            }
            if (failExport) throw IOException("export failed")
            File(URI(destination)).writeBytes(bytes)
            return LanArchiveDescription("图书", "图书.lgrb")
        }
        override suspend fun preview(kind: LanTransferKind, uri: String): LanArchivePreview {
            previews++
            require(File(URI(uri)).readBytes().contentEquals(bytes))
            return LanArchivePreview(
                "private-token-${UUID.randomUUID()}",
                "图书",
                existing = existing,
                decisions = listOf(LanTransferDecision.ADD_NEW),
            )
        }
        override suspend fun commit(
            kind: LanTransferKind,
            token: String,
            decision: LanTransferDecision,
        ): LanImportReceipt {
            commits++
            if (failAfterCommit) throw IOException("reply lost after mutation")
            return LanImportReceipt(bookId = "book-id")
        }
        override suspend fun discard(kind: LanTransferKind, token: String) = Unit
    }

    @Test fun automaticImportCompletesNewBooksAndRetainsConflictsAndFailures() = runTest {
        val bytes = "exported archive".toByteArray()
        val archives = Archives(bytes)
        val engine = LanTransferEngine(
            temporary.newFolder(),
            archives,
            StandardTestDispatcher(testScheduler),
            backgroundScope,
        )
        suspend fun receive(): LanTransferManifest {
            val manifest = manifest(bytes)
            engine.receive("alice", manifest, autoImport = true)
            engine.putChunk("alice", manifest.id, 0, bytes)
            engine.verify("alice", manifest.id)
            return manifest
        }
        val first = receive()
        assertThat(engine.autoImport("alice", first.id).state).isEqualTo(LanTransferState.COMPLETED)
        archives.existing = true
        val duplicate = receive()
        val blocked = engine.autoImport("alice", duplicate.id)
        assertThat(blocked.state).isEqualTo(LanTransferState.PREVIEW)
        assertThat(blocked.error).contains("本机已有")
        archives.existing = false
        archives.failAfterCommit = true
        val failing = receive()
        val failed = engine.autoImport("alice", failing.id)
        assertThat(failed.state).isEqualTo(LanTransferState.NEEDS_REVIEW)
        assertThat(failed.error).contains("自动导入未完成")
        engine.autoImport("alice", failing.id)
        assertThat(archives.commits).isEqualTo(2)
    }

    @Test fun chunksResumeAfterRestartAndOnlyExplicitConfirmationImportsOnce() = runTest {
        val bytes = ByteArray(40_000) { (it % 251).toByte() }
        val archives = Archives(bytes)
        val root = temporary.newFolder()
        val dispatcher = StandardTestDispatcher(testScheduler)
        var engine = LanTransferEngine(root, archives, dispatcher, backgroundScope)
        val manifest = manifest(bytes)
        engine.receive("alice", manifest)
        engine.putChunk("alice", manifest.id, 0, chunk(bytes, 0))
        engine.putChunk("alice", manifest.id, 0, chunk(bytes, 0))
        assertThat(engine.status("alice", manifest.id).receivedBytes).isEqualTo(CHUNK.toLong())
        engine = LanTransferEngine(root, archives, dispatcher, backgroundScope)
        assertThat(engine.status("alice", manifest.id).missingChunks).containsExactly(1, 2).inOrder()
        for (index in listOf(2, 1)) engine.putChunk("alice", manifest.id, index, chunk(bytes, index))
        engine.verify("alice", manifest.id)
        assertThat(archives.previews).isEqualTo(0)
        assertThat(archives.commits).isEqualTo(0)
        val preview = requireNotNull(engine.preview("alice", manifest.id).preview)
        assertThat(preview.toString()).doesNotContain("private-token")
        val request = LanTransferCommitRequest(preview.id, LanTransferDecision.ADD_NEW)
        val completed = engine.commit("alice", manifest.id, request)
        assertThat(completed.receipt?.bookId).isEqualTo("book-id")
        assertThat(engine.commit("alice", manifest.id, request)).isEqualTo(completed)
        assertThat(archives.commits).isEqualTo(1)
        val freshArchives = Archives(bytes)
        val restarted = LanTransferEngine(root, freshArchives, dispatcher, backgroundScope)
        assertThat(restarted.commit("alice", manifest.id, request).receipt).isEqualTo(completed.receipt)
        assertThat(freshArchives.commits).isEqualTo(0)
    }

    @Test fun shelfArchiveCanBeReceivedVerifiedAndPreviewed() = runTest {
        val bytes = "shelf archive".toByteArray()
        val archives = Archives(bytes)
        val engine =
            LanTransferEngine(temporary.newFolder(), archives, StandardTestDispatcher(testScheduler), backgroundScope)
        val manifest = manifest(bytes).copy(kind = LanTransferKind.SHELF, fileName = "shelf.zip")
        engine.receive("alice", manifest)
        engine.putChunk("alice", manifest.id, 0, bytes)
        engine.verify("alice", manifest.id)
        assertThat(engine.preview("alice", manifest.id).kind).isEqualTo(LanTransferKind.SHELF)
        assertThat(archives.previews).isEqualTo(1)
        assertThat(archives.commits).isEqualTo(0)
    }

    @Test fun everyTaskOperationIsIsolatedToItsApprovedPeer() = runTest {
        val bytes = "private archive".toByteArray()
        val archives = Archives(bytes)
        val engine = LanTransferEngine(
            temporary.newFolder(),
            archives,
            StandardTestDispatcher(testScheduler),
            backgroundScope,
        )
        val manifest = manifest(bytes)
        engine.receive("alice", manifest)
        rejected { engine.receive("bob", manifest) }
        rejected { engine.status("bob", manifest.id) }
        rejected { engine.deleteFinished("bob", manifest.id) }
        rejected { engine.deleteFinished("alice", manifest.id) }
        rejected { engine.putChunk("bob", manifest.id, 0, bytes) }
        rejected { engine.verify("bob", manifest.id) }
        rejected { engine.preview("bob", manifest.id) }
        rejected { engine.commit("bob", manifest.id, LanTransferCommitRequest("fake", LanTransferDecision.ADD_NEW)) }
        rejected { engine.cancel("bob", manifest.id) }
        rejected { engine.openDownload("bob", manifest.id) }
        assertThat(engine.list("bob")).isEmpty()
        assertThat(engine.status("alice", manifest.id).receivedBytes).isEqualTo(0)
        assertThat(archives.commits).isEqualTo(0)
    }

    @Test fun deletingCompletedAndCancelledTasksPersistsWithoutReimport() = runTest {
        val bytes = "archive".toByteArray()
        val archives = Archives(bytes)
        val root = temporary.newFolder()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = LanTransferEngine(root, archives, dispatcher, backgroundScope)
        val first = manifest(bytes)
        engine.receive("alice", first)
        engine.putChunk("alice", first.id, 0, bytes)
        engine.verify("alice", first.id)
        val preview = requireNotNull(engine.preview("alice", first.id).preview)
        engine.commit("alice", first.id, LanTransferCommitRequest(preview.id, LanTransferDecision.ADD_NEW))
        engine.deleteFinished("alice", first.id)
        val second = manifest(bytes)
        engine.receive("alice", second)
        engine.cancel("alice", second.id)
        engine.deleteFinished("alice", second.id)
        val restarted = LanTransferEngine(root, archives, dispatcher, backgroundScope)
        rejected { restarted.status("alice", first.id) }
        rejected { restarted.status("alice", second.id) }
        assertThat(archives.commits).isEqualTo(1)
    }

    @Test fun badChunkOrWholeFileDigestNeverReachesArchiveImport() = runTest {
        val bytes = "original".toByteArray()
        val archives = Archives(bytes)
        val engine = LanTransferEngine(
            temporary.newFolder(),
            archives,
            StandardTestDispatcher(testScheduler),
            backgroundScope,
        )
        val manifest = manifest(bytes).copy(sha256 = "0".repeat(64))
        engine.receive("alice", manifest)
        rejected { engine.putChunk("alice", manifest.id, 0, "tampered".toByteArray()) }
        assertThat(engine.status("alice", manifest.id).missingChunks).containsExactly(0)
        engine.putChunk("alice", manifest.id, 0, bytes)
        rejected { engine.verify("alice", manifest.id) }
        rejected { engine.preview("alice", manifest.id) }
        assertThat(archives.previews).isEqualTo(0)
        assertThat(archives.commits).isEqualTo(0)
    }

    @Test fun damagedReceivedChunkIsRemovedAndCanBeResent() = runTest {
        val bytes = ByteArray(20_000) { 7 }
        val archives = Archives(bytes)
        val root = temporary.newFolder()
        val engine = LanTransferEngine(root, archives, StandardTestDispatcher(testScheduler), backgroundScope)
        val manifest = manifest(bytes)
        engine.receive("alice", manifest)
        for (index in manifest.chunkHashes.indices) engine.putChunk("alice", manifest.id, index, chunk(bytes, index))
        File(File(root, manifest.id), "chunk-0").writeBytes(ByteArray(CHUNK) { 1 })
        rejected { engine.verify("alice", manifest.id) }
        assertThat(engine.status("alice", manifest.id).missingChunks).containsExactly(0)
        engine.putChunk("alice", manifest.id, 0, chunk(bytes, 0))
        assertThat(engine.verify("alice", manifest.id).state).isEqualTo(LanTransferState.VERIFIED)
    }

    @Test fun uncertainCommitCannotBeReplayedAndRequiresFreshPreview() = runTest {
        val archives = Archives().apply { failAfterCommit = true }
        val root = temporary.newFolder()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = LanTransferEngine(root, archives, dispatcher, backgroundScope)
        val manifest = manifest(archives.bytes)
        engine.receive("alice", manifest)
        engine.putChunk("alice", manifest.id, 0, archives.bytes)
        engine.verify("alice", manifest.id)
        val preview = requireNotNull(engine.preview("alice", manifest.id).preview)
        val request = LanTransferCommitRequest(preview.id, LanTransferDecision.ADD_NEW)
        val failed = runCatching { engine.commit("alice", manifest.id, request) }.exceptionOrNull()
        assertThat(failed).isInstanceOf(IOException::class.java)
        assertThat(engine.status("alice", manifest.id).state).isEqualTo(LanTransferState.NEEDS_REVIEW)
        rejected { engine.commit("alice", manifest.id, request) }
        val restarted = LanTransferEngine(root, archives, dispatcher, backgroundScope)
        rejected { restarted.commit("alice", manifest.id, request) }
        assertThat(archives.commits).isEqualTo(1)
        assertThat(restarted.preview("alice", manifest.id).preview?.id).isNotEqualTo(preview.id)
        rejected { restarted.commit("alice", manifest.id, request) }
    }

    @Test fun processDeathDuringCommitRecoversToReviewWithoutCallingImporter() = runTest {
        val archives = Archives()
        val root = temporary.newFolder()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = LanTransferEngine(root, archives, dispatcher, backgroundScope)
        val manifest = manifest(archives.bytes)
        engine.receive("alice", manifest)
        engine.putChunk("alice", manifest.id, 0, archives.bytes)
        engine.verify("alice", manifest.id)
        engine.preview("alice", manifest.id)
        val file = File(File(root, manifest.id), "task.json")
        val record = Gson().fromJson(file.readText(), LanTransferRecord::class.java)
        LanTransferFiles(root).save(
            record.copy(
                state = LanTransferState.COMMITTING,
                decision = LanTransferDecision.ADD_NEW,
            ),
        )
        val restarted = LanTransferEngine(root, archives, dispatcher, backgroundScope)
        assertThat(restarted.status("alice", manifest.id).state).isEqualTo(LanTransferState.NEEDS_REVIEW)
        assertThat(archives.commits).isEqualTo(0)
    }

    @Test fun cancelledTasksCleanOnlyPrivatePayloadsAndRejectFurtherWrites() = runTest {
        var now = 0L
        val outside = temporary.newFile("original.epub").apply { writeText("keep original") }
        val root = temporary.newFolder()
        val archives = Archives()
        val engine = LanTransferEngine(root, archives, StandardTestDispatcher(testScheduler), backgroundScope) { now }
        val manifest = manifest(archives.bytes)
        rejected { engine.receive("alice", manifest.copy(id = "../original.epub")) }
        engine.receive("alice", manifest)
        engine.putChunk("alice", manifest.id, 0, archives.bytes)
        assertThat(engine.cancel("alice", manifest.id).state).isEqualTo(LanTransferState.CANCELLED)
        assertThat(File(File(root, manifest.id), "chunk-0").exists()).isFalse()
        assertThat(File(File(root, manifest.id), "task.json").isFile).isTrue()
        rejected { engine.putChunk("alice", manifest.id, 0, archives.bytes) }
        now = LanTransferEngine.RETENTION_MS + 1
        assertThat(engine.cleanup()).isEqualTo(1)
        assertThat(outside.readText()).isEqualTo("keep original")
    }

    @Test fun stoppedExportsResumeOnlyForStillAuthorizedDevices() = runTest {
        val archives = Archives().apply { exportGate = CompletableDeferred() }
        val root = temporary.newFolder()
        val engine = LanTransferEngine(root, archives, StandardTestDispatcher(testScheduler), backgroundScope)
        val task = engine.createExport("alice", LanTransferExportRequest(LanTransferKind.BOOK, "book"))
        runCurrent()
        assertThat(archives.exports).isEqualTo(1)
        engine.pause()
        assertThat(engine.status("alice", task.id).state).isEqualTo(LanTransferState.PAUSED)
        assertThat(File(File(root, task.id), "export.part").exists()).isFalse()
        archives.exportGate?.complete(Unit)
        engine.resumeExports(setOf("bob"))
        assertThat(engine.status("alice", task.id).state).isEqualTo(LanTransferState.PAUSED)
        engine.resumeExports(setOf("alice"))
        runCurrent()
        assertThat(engine.status("alice", task.id).state).isEqualTo(LanTransferState.READY)
        assertThat(engine.readChunk("alice", task.id, 0)).isEqualTo(archives.bytes)
        assertThat(engine.openDownload("alice", task.id).readBytes()).isEqualTo(archives.bytes)
    }

    @Test fun revokingOnePeerPausesOnlyItsArchivePreparation() = runTest {
        val archives = Archives().apply { exportGate = CompletableDeferred() }
        val engine = LanTransferEngine(
            temporary.newFolder(),
            archives,
            StandardTestDispatcher(testScheduler),
            backgroundScope,
        )
        val alice = engine.createExport("alice", LanTransferExportRequest(LanTransferKind.SOURCES))
        val bob = engine.createExport("bob", LanTransferExportRequest(LanTransferKind.SOURCES))
        runCurrent()
        engine.pausePeer("alice")
        assertThat(engine.status("alice", alice.id).state).isEqualTo(LanTransferState.PAUSED)
        assertThat(engine.status("bob", bob.id).state).isEqualTo(LanTransferState.PREPARING)
        archives.exportGate?.complete(Unit)
        runCurrent()
        assertThat(engine.status("bob", bob.id).state).isEqualTo(LanTransferState.READY)
        engine.resumeExports(setOf("bob"))
        assertThat(engine.status("alice", alice.id).state).isEqualTo(LanTransferState.PAUSED)
        engine.resumeExports(setOf("alice"))
        runCurrent()
        assertThat(engine.status("alice", alice.id).state).isEqualTo(LanTransferState.READY)
    }

    @Test fun archivePreparationReservesItsMaximumBeforeAnyExporterWritesAndReleasesAfterReady() = runTest {
        val archives = Archives().apply { exportGate = CompletableDeferred() }
        val root = temporary.newFolder()
        val engine = LanTransferEngine(
            root,
            archives,
            StandardTestDispatcher(testScheduler),
            backgroundScope,
        )
        val first = engine.createExport("alice", LanTransferExportRequest(LanTransferKind.BOOK, "book"))
        rejected { engine.createExport("bob", LanTransferExportRequest(LanTransferKind.BOOK, "book")) }
        val incoming = reservedManifest(LanTransferEngine.MAX_BYTES / 2 + 16L * 1024 * 1024)
        rejected { engine.receive("receiver", incoming) }
        assertThat(File(File(root, first.id), "export.part").exists()).isFalse()
        runCurrent()
        assertThat(archives.exports).isEqualTo(1)
        archives.exportGate?.complete(Unit)
        runCurrent()
        assertThat(engine.status("alice", first.id).state).isEqualTo(LanTransferState.READY)
        assertThat(engine.receive("receiver", incoming).state).isEqualTo(LanTransferState.RECEIVING)
    }

    @Test fun failedExportReleasesItsMaximumReservationForTheNextPreparation() = runTest {
        val archives = Archives().apply {
            failExport = true
            exportGate = CompletableDeferred()
        }
        val engine = LanTransferEngine(
            temporary.newFolder(),
            archives,
            StandardTestDispatcher(testScheduler),
            backgroundScope,
        )
        val failed = engine.createExport("alice", LanTransferExportRequest(LanTransferKind.BOOK, "book"))
        rejected { engine.createExport("bob", LanTransferExportRequest(LanTransferKind.BOOK, "book")) }
        archives.exportGate?.complete(Unit)
        runCurrent()
        assertThat(engine.status("alice", failed.id).state).isEqualTo(LanTransferState.FAILED)
        archives.failExport = false
        val next = engine.createExport("bob", LanTransferExportRequest(LanTransferKind.BOOK, "book"))
        runCurrent()
        assertThat(engine.status("bob", next.id).state).isEqualTo(LanTransferState.READY)
    }

    @Test fun preparationLimitIncludesCancellingJobsAndQueuedCancellationDoesNotLeakCapacity() = runTest {
        val archives = Archives().apply {
            exportGate = CompletableDeferred()
            exportCleanupGate = CompletableDeferred()
        }
        val engine = LanTransferEngine(
            temporary.newFolder(),
            archives,
            StandardTestDispatcher(testScheduler),
            backgroundScope,
        )
        val first = engine.createExport("alice", LanTransferExportRequest(LanTransferKind.SOURCES))
        engine.createExport("bob", LanTransferExportRequest(LanTransferKind.SOURCES))
        rejected { engine.createExport("carol", LanTransferExportRequest(LanTransferKind.SOURCES)) }
        runCurrent()
        engine.cancel("alice", first.id)
        rejected { engine.createExport("carol", LanTransferExportRequest(LanTransferKind.SOURCES)) }
        archives.exportCleanupGate?.complete(Unit)
        runCurrent()
        val queued = engine.createExport("carol", LanTransferExportRequest(LanTransferKind.SOURCES))
        engine.cancel("carol", queued.id)
        runCurrent()
        assertThat(engine.createExport("dave", LanTransferExportRequest(LanTransferKind.SOURCES)).state)
            .isEqualTo(LanTransferState.PREPARING)
        engine.pause()
    }

    private fun reservedManifest(bytes: Long) = LanTransferManifest(
        UUID.randomUUID().toString(),
        LanTransferKind.BOOK,
        "reserved.lgrb",
        "预留测试",
        bytes,
        "0".repeat(64),
        List(((bytes + LanTransferEngine.CHUNK_BYTES - 1) / LanTransferEngine.CHUNK_BYTES).toInt()) { "0".repeat(64) },
    )

    @Test fun pendingNativeReceiveSurvivesRestartAndCannotWriteVerifyOrImportUntilThePhoneApproves() = runTest {
        val archives = Archives()
        val directory = temporary.newFolder()
        val dispatcher = StandardTestDispatcher(testScheduler)
        var engine = LanTransferEngine(directory, archives, dispatcher, backgroundScope)
        val manifest = manifest(archives.bytes)
        assertThat(engine.receive("alice", manifest, requireApproval = true).state)
            .isEqualTo(LanTransferState.WAITING_APPROVAL)
        rejected { engine.putChunk("alice", manifest.id, 0, archives.bytes) }
        rejected { engine.verify("alice", manifest.id) }
        rejected { engine.preview("alice", manifest.id) }
        rejected { engine.approve("bob", manifest.id) }
        engine.pause()
        engine = LanTransferEngine(directory, archives, dispatcher, backgroundScope)
        assertThat(engine.status("alice", manifest.id).state).isEqualTo(LanTransferState.WAITING_APPROVAL)
        // Merely resending a manifest, including after the auto-receive setting changes, is not approval.
        assertThat(engine.receive("alice", manifest, requireApproval = false).state)
            .isEqualTo(LanTransferState.WAITING_APPROVAL)
        assertThat(engine.approve("alice", manifest.id).state).isEqualTo(LanTransferState.RECEIVING)
        engine.putChunk("alice", manifest.id, 0, archives.bytes)
        assertThat(engine.approve("alice", manifest.id).receivedBytes).isEqualTo(archives.bytes.size.toLong())
        assertThat(engine.verify("alice", manifest.id).state).isEqualTo(LanTransferState.VERIFIED)
        assertThat(archives.commits).isEqualTo(0)
        assertThat(archives.previews).isEqualTo(0)
    }

    @Test fun declinedOrRevokedReceiveRequestsNeverReviveThroughResendOrRestart() = runTest {
        val archives = Archives()
        val directory = temporary.newFolder()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = LanTransferEngine(directory, archives, dispatcher, backgroundScope)
        val declined = manifest(archives.bytes)
        val revoked = manifest(archives.bytes)
        engine.receive("alice", declined, requireApproval = true)
        engine.receive("bob", revoked, requireApproval = true)
        rejected { engine.decline("bob", declined.id) }
        assertThat(engine.decline("alice", declined.id).state).isEqualTo(LanTransferState.CANCELLED)
        engine.pausePeer("bob")
        val restarted = LanTransferEngine(directory, archives, dispatcher, backgroundScope)
        for ((owner, manifest) in listOf("alice" to declined, "bob" to revoked)) {
            assertThat(restarted.receive(owner, manifest, requireApproval = true).state)
                .isEqualTo(LanTransferState.CANCELLED)
            rejected { restarted.approve(owner, manifest.id) }
            rejected { restarted.putChunk(owner, manifest.id, 0, archives.bytes) }
        }
        assertThat(archives.commits).isEqualTo(0)
    }

    private fun manifest(bytes: ByteArray) = LanTransferManifest(
        UUID.randomUUID().toString(),
        LanTransferKind.BOOK,
        "图书.lgrb",
        "图书",
        bytes.size.toLong(),
        LanTransferFiles.hash(bytes),
        (bytes.indices step CHUNK).map { index ->
            LanTransferFiles.hash(bytes.copyOfRange(index, minOf(bytes.size, index + CHUNK)))
        },
        CHUNK,
    )
    private fun chunk(bytes: ByteArray, index: Int) = bytes.copyOfRange(
        index * CHUNK,
        minOf(
            bytes.size,
            (index + 1) * CHUNK,
        ),
    )
    private suspend fun rejected(block: suspend () -> Unit) {
        val failure = runCatching { block() }.exceptionOrNull()
        assertThat(failure).isNotNull()
        assertThat(failure is IllegalArgumentException || failure is IllegalStateException).isTrue()
    }
    private companion object {
        const val CHUNK = 16 * 1024
    }
}
