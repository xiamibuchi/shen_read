package io.shenread.core.model.book

/** Density of bookshelf cards.  Compact changes geometry while keeping the same fields. */
enum class ShelfDensity(val defaultTitleLines: Int) {
    NORMAL(defaultTitleLines = 2),
    COMPACT(defaultTitleLines = 1),
}

enum class ShelfProgressKind {
    READING,
    PLAYING,
    DOWNLOADING,
    UPDATING,
}

enum class ShelfProgressUnit {
    CHAPTER,
    PAGE,
    EPISODE,
    DURATION,
    PERCENT,
}

enum class ShelfDownloadState {
    WAITING,
    RUNNING,
    PAUSED,
    FAILED,
    COMPLETED,
    PARTIAL,
}

/** Structured progress shared by shelf, history and download surfaces. */
data class ShelfProgress(
    val kind: ShelfProgressKind,
    val title: String? = null,
    val current: Long? = null,
    val total: Long? = null,
    val unit: ShelfProgressUnit = ShelfProgressUnit.PERCENT,
    val percent: Int? = null,
    val error: String? = null,
    val downloadState: ShelfDownloadState? = null,
)

enum class ShelfMainBadge {
    UPDATING,
    UPDATE_PENDING,
    UPDATED_UNREAD,
    DOWNLOAD_WAITING,
    DOWNLOAD_RUNNING,
    DOWNLOAD_FAILED,
    DOWNLOAD_PARTIAL,
    DOWNLOAD_COMPLETED,
    UNCACHED,
    CACHED,
}

enum class ShelfReadMarker {
    NEVER_OPENED,
    UPDATED_UNREAD,
}

data class ShelfBadgeState(
    val main: ShelfMainBadge? = null,
    val readMarker: ShelfReadMarker? = null,
    val unreadCount: Int? = null,
)

/**
 * Resolves durable book data into the shelf badge contract.  In-flight update/download work is
 * supplied by the caller so the same resolver can be used by the history and download pages.
 */
fun BookSummary.shelfBadgeState(
    updating: Boolean = false,
    updatePending: Boolean = false,
    downloadState: ShelfDownloadState? = null,
): ShelfBadgeState {
    val updatedUnread = updatedAt > 0L && if (hasRead) {
        updatedAt > (lastReadAt ?: 0L)
    } else {
        updatedAt > addedAt
    }
    val readMarker = when {
        updatedUnread && hasRead -> ShelfReadMarker.UPDATED_UNREAD
        !hasRead -> ShelfReadMarker.NEVER_OPENED
        else -> null
    }
    val main = shelfMainBadge(updating, updatePending, updatedUnread, downloadState)
    val unread = when {
        finished -> 0
        !hasRead && totalChapterCount > 0 -> totalChapterCount
        else -> unreadChapters
    }
    return ShelfBadgeState(main, readMarker, unread?.takeIf { it > 0 })
}

private fun BookSummary.shelfMainBadge(
    updating: Boolean,
    updatePending: Boolean,
    updatedUnread: Boolean,
    downloadState: ShelfDownloadState?,
): ShelfMainBadge? = when {
    isLocal -> null
    updating -> ShelfMainBadge.UPDATING
    updatePending -> ShelfMainBadge.UPDATE_PENDING
    updatedUnread -> ShelfMainBadge.UPDATED_UNREAD
    downloadState != null -> downloadState.shelfMainBadge()
    totalChapterCount > 0 && cachedChapters >= totalChapterCount -> ShelfMainBadge.CACHED
    totalChapterCount > 0 && cachedChapters == 0 -> ShelfMainBadge.UNCACHED
    else -> null
}

private fun ShelfDownloadState.shelfMainBadge(): ShelfMainBadge = when (this) {
    ShelfDownloadState.WAITING, ShelfDownloadState.PAUSED -> ShelfMainBadge.DOWNLOAD_WAITING
    ShelfDownloadState.RUNNING -> ShelfMainBadge.DOWNLOAD_RUNNING
    ShelfDownloadState.FAILED -> ShelfMainBadge.DOWNLOAD_FAILED
    ShelfDownloadState.PARTIAL -> ShelfMainBadge.DOWNLOAD_PARTIAL
    ShelfDownloadState.COMPLETED -> ShelfMainBadge.DOWNLOAD_COMPLETED
}

/** Chapter/page progress that is safe to show when the data layer has a reliable index. */
fun BookSummary.readingShelfProgress(): ShelfProgress? {
    val index = readIndex?.takeIf { it >= 0 && totalChapterCount > 0 } ?: return null
    val unit = when {
        type == BookType.VIDEO -> ShelfProgressUnit.EPISODE

        origin in setOf(
            "loc_book:pdf",
            "loc_book:azw4",
            "loc_book:cbz",
            "loc_book:cbr",
            "loc_book:rar",
            "loc_book:7z",
        ) -> ShelfProgressUnit.PAGE

        else -> ShelfProgressUnit.CHAPTER
    }
    val current = (index + 1).coerceAtMost(totalChapterCount)
    return ShelfProgress(
        kind = if (type == BookType.VIDEO || type == BookType.AUDIO) {
            ShelfProgressKind.PLAYING
        } else {
            ShelfProgressKind.READING
        },
        title = progressLabel,
        current = current.toLong(),
        total = totalChapterCount.toLong(),
        unit = unit,
        percent = ((current * 100L) / totalChapterCount).toInt().coerceIn(0, 100),
    )
}
