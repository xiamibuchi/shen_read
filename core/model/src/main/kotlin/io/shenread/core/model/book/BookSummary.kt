package io.shenread.core.model.book

/**
 * 书架列表用的轻量投影。
 *
 * 刻意与 [Book] 分开：列表页不需要 `intro` 这类大字段，
 * 让 Dao 直接查询投影可以避免把整行数据读进内存。
 */
data class BookSummary(
    val id: BookId,
    val name: String,
    val author: String,
    val coverUrl: String?,
    val lastReadChapterTitle: String?,
    val type: BookType = BookType.TEXT,
    val updatedAt: Long = 0,
    val lastReadAt: Long? = null,
    val isLocal: Boolean = false,
    val totalChapterCount: Int = 0,
    val readIndex: Int? = null,
    val latestChapter: String? = null,
    val cachedChapters: Int = 0,
    val pinned: Boolean = false,
    val finished: Boolean = false,
    val archived: Boolean = false,
    val onShelf: Boolean = true,
    val tags: String = "",
    val refreshError: String? = null,
    val origin: String = "",
    val fileName: String? = null,
    val customCoverUrl: String? = null,
    /** 首次加入的时间，独立于内容刷新和阅读进度。 */
    val addedAt: Long = 0,
    val groupId: Long = 0,
    /** Whether the immutable imported original is still present in app-managed storage. */
    val localOriginalAvailable: Boolean = true,
    /** Last completed network chapter check; zero means this book has not been checked yet. */
    val checkedAt: Long = 0,
    /** Effective private state: direct book mark or private containing group. */
    val isPrivate: Boolean = false,
) {
    val effectiveCoverUrl: String? get() = customCoverUrl ?: coverUrl

    /** 无可靠目录定位时不推算百分比或待读数。 */
    val unreadChapters: Int?
        get() = if (finished) 0 else readIndex?.let { (totalChapterCount - it - 1).coerceAtLeast(0) }
    val hasRead: Boolean get() = lastReadAt != null || !lastReadChapterTitle.isNullOrBlank()

    /** 列表未读角标用；null 表示未读过。 */
    val progressLabel: String?
        get() = lastReadChapterTitle?.takeIf { it.isNotBlank() }

    /** Content position, not a percentage inferred from equally sized chapters. */
    val resumeLabel: String?
        get() {
            if (!hasRead) return null
            val index = readIndex?.takeIf { it in 0 until totalChapterCount } ?: return progressLabel
            val unit = when {
                type == BookType.VIDEO -> "集"

                origin in
                    setOf(
                        "loc_book:pdf",
                        "loc_book:azw4",
                        "loc_book:cbz",
                        "loc_book:cbr",
                        "loc_book:rar",
                        "loc_book:7z",
                    ) -> "页"

                origin == "loc_book:epub" || origin == "loc_book:mobi" -> "节"

                else -> "章"
            }
            return "第 ${index + 1} / $totalChapterCount $unit"
        }
}
