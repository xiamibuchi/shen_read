package io.shenread.core.model.book

/** A checked, staged archive. The opaque token never contains a provider URI or device path. */
data class ReadingBackupPreview(
    val token: String,
    val title: String,
    val author: String,
    val local: Boolean,
    val cachedChapters: Int,
    val totalChapters: Int,
    val imageCount: Int,
    val missingImages: Int,
    val bookmarks: Int,
    val highlights: Int,
    val hasCover: Boolean,
    val followedGlobal: Boolean,
    val fontName: String?,
    val backgroundName: String?,
    val expandedBytes: Long,
    val conflict: Boolean,
    val createdAt: Long = 0,
    val content: BookBackupContent = BookBackupContent.FULL,
    val existingCompatible: Boolean = false,
    val candidates: List<WorkCandidate> = emptyList(),
    val compatibleTargets: Set<BookId> = emptySet(),
)
