package io.shenread.core.contracts.repository

/** The LAN transport owns bytes; existing import/export repositories own all book/source mutations. */
interface LanTransferRepository {
    suspend fun export(request: LanTransferExportRequest, destination: String): LanArchiveDescription
    suspend fun preview(kind: LanTransferKind, uri: String): LanArchivePreview
    suspend fun commit(kind: LanTransferKind, token: String, decision: LanTransferDecision): LanImportReceipt
    suspend fun discard(kind: LanTransferKind, token: String)
}

enum class LanTransferKind { BOOK, READING_DATA, SOURCES, ORIGINAL, SHELF }
enum class LanTransferDecision {
    ADD_NEW,
    MERGE_NOTES,
    REPLACE_READING_DATA,
    KEEP_SOURCES,
    UPDATE_SOURCES,
    RESTORE_SHELF,
}

data class LanTransferExportRequest(
    val kind: LanTransferKind,
    val bookId: String? = null,
    val allowPartial: Boolean = false,
    val sourceUrls: Set<String>? = null,
)

data class LanArchiveDescription(
    val title: String,
    val fileName: String,
    val cachedChapters: Int = 0,
    val totalChapters: Int = 0,
)

/** token is private staging data and is never accepted directly from a remote caller. */
data class LanArchivePreview(
    val token: String,
    val title: String,
    val author: String = "",
    val existing: Boolean = false,
    val compatible: Boolean = false,
    val added: Int = 0,
    val changed: Int = 0,
    val count: Int = 0,
    val bookmarks: Int = 0,
    val highlights: Int = 0,
    val cachedChapters: Int = 0,
    val totalChapters: Int = 0,
    val decisions: List<LanTransferDecision>,
)

data class LanImportReceipt(
    val bookId: String? = null,
    val added: Int = 0,
    val updated: Int = 0,
    val safetyId: String? = null,
    val message: String? = null,
)
