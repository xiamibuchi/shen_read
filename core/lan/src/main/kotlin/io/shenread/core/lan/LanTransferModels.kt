package io.shenread.core.lan

import io.shenread.core.contracts.repository.LanArchivePreview
import io.shenread.core.contracts.repository.LanImportReceipt
import io.shenread.core.contracts.repository.LanTransferDecision
import io.shenread.core.contracts.repository.LanTransferExportRequest
import io.shenread.core.contracts.repository.LanTransferKind

enum class LanTransferDirection { EXPORT, IMPORT }
enum class LanTransferState {
    PREPARING,
    PAUSED,
    READY,
    DELIVERED,
    WAITING_APPROVAL,
    RECEIVING,
    VERIFIED,
    PREVIEW,
    COMMITTING,
    COMPLETED,
    CANCELLED,
    FAILED,
    NEEDS_REVIEW,
}

data class LanTransferManifest(
    val id: String,
    val kind: LanTransferKind,
    val fileName: String,
    val title: String,
    val bytes: Long,
    val sha256: String,
    val chunkHashes: List<String>,
    val chunkBytes: Int = 1_048_576,
    val version: Int = 1,
    val cachedChapters: Int = 0,
    val totalChapters: Int = 0,
)

data class LanTransferPreview(
    val id: String,
    val title: String,
    val author: String,
    val existing: Boolean,
    val compatible: Boolean,
    val added: Int,
    val changed: Int,
    val count: Int,
    val bookmarks: Int,
    val highlights: Int,
    val cachedChapters: Int,
    val totalChapters: Int,
    val decisions: List<LanTransferDecision>,
)

data class LanTransferCommitRequest(val previewId: String, val decision: LanTransferDecision)

data class LanTransferTask(
    val id: String,
    val direction: LanTransferDirection,
    val state: LanTransferState,
    val kind: LanTransferKind,
    val title: String,
    val fileName: String,
    val bytes: Long,
    val receivedBytes: Long,
    val missingChunks: List<Int>,
    val createdAt: Long,
    val updatedAt: Long,
    val manifest: LanTransferManifest?,
    val preview: LanTransferPreview?,
    val receipt: LanImportReceipt?,
    val error: String?,
)

internal data class LanTransferRecord(
    val id: String,
    val peerId: String,
    val direction: LanTransferDirection,
    val state: LanTransferState,
    val kind: LanTransferKind,
    val createdAt: Long,
    val updatedAt: Long,
    val manifest: LanTransferManifest? = null,
    val request: LanTransferExportRequest? = null,
    val received: Set<Int> = emptySet(),
    val archivePreview: LanArchivePreview? = null,
    val previewId: String? = null,
    val decision: LanTransferDecision? = null,
    val receipt: LanImportReceipt? = null,
    val error: String? = null,
    val autoImport: Boolean = false,
)
