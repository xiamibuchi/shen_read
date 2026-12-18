package io.shenread.core.lan

import io.shenread.core.contracts.repository.LanImportReceipt
import io.shenread.core.contracts.repository.LanTransferDecision
import io.shenread.core.contracts.repository.LanTransferKind
import io.shenread.protocol.lan.v1.ImportReceipt
import io.shenread.protocol.lan.v1.TransferManifest
import io.shenread.protocol.lan.v1.TransferPreview
import io.shenread.protocol.lan.v1.TransferTask

internal fun LanTransferManifest.toProto(): TransferManifest = TransferManifest.newBuilder()
    .setId(id).setKind(kind.name).setFileName(fileName).setTitle(title).setBytes(bytes).setSha256(sha256)
    .addAllChunkHashes(chunkHashes).setChunkBytes(chunkBytes).setVersion(version)
    .setCachedChapters(cachedChapters).setTotalChapters(totalChapters).build()

internal fun TransferManifest.toModel(): LanTransferManifest = LanTransferManifest(
    id, LanTransferKind.valueOf(kind), fileName, title, bytes, sha256, chunkHashesList,
    chunkBytes, version, cachedChapters, totalChapters,
)

internal fun LanTransferTask.toProto(): TransferTask {
    val builder = TransferTask.newBuilder().setId(id).setDirection(direction.name).setState(state.name)
        .setKind(kind.name).setTitle(title).setFileName(fileName).setBytes(bytes).setReceivedBytes(receivedBytes)
        .addAllMissingChunks(missingChunks).setCreatedAt(createdAt).setUpdatedAt(updatedAt)
    manifest?.let { builder.setManifest(it.toProto()) }
    preview?.let {
        builder.setPreview(
            TransferPreview.newBuilder().setId(it.id).setTitle(it.title).setAuthor(it.author)
                .setExisting(it.existing).setCompatible(it.compatible).setAdded(it.added).setChanged(it.changed)
                .setCount(it.count).setBookmarks(it.bookmarks).setHighlights(it.highlights)
                .setCachedChapters(it.cachedChapters).setTotalChapters(it.totalChapters)
                .addAllDecisions(it.decisions.map { decision -> decision.name }),
        )
    }
    receipt?.let {
        val value = ImportReceipt.newBuilder().setAdded(it.added).setUpdated(it.updated)
        it.bookId?.let(value::setBookId)
        it.safetyId?.let(value::setSafetyId)
        it.message?.let(value::setMessage)
        builder.setReceipt(value)
    }
    error?.let(builder::setError)
    return builder.build()
}

internal fun TransferTask.toModel(): LanTransferTask = LanTransferTask(
    id, LanTransferDirection.valueOf(direction), LanTransferState.valueOf(state), LanTransferKind.valueOf(kind),
    title, fileName, bytes, receivedBytes, missingChunksList, createdAt, updatedAt,
    if (hasManifest()) manifest.toModel() else null,
    if (hasPreview()) {
        preview.let {
            LanTransferPreview(
                it.id, it.title, it.author, it.existing, it.compatible, it.added, it.changed, it.count, it.bookmarks,
                it.highlights, it.cachedChapters, it.totalChapters, it.decisionsList.map(LanTransferDecision::valueOf),
            )
        }
    } else {
        null
    },
    if (hasReceipt()) {
        receipt.let {
            LanImportReceipt(
                if (it.hasBookId()) it.bookId else null,
                it.added,
                it.updated,
                if (it.hasSafetyId()) it.safetyId else null,
                if (it.hasMessage()) it.message else null,
            )
        }
    } else {
        null
    },
    if (hasError()) error else null,
)
