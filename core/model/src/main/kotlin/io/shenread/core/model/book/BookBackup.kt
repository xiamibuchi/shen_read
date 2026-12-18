package io.shenread.core.model.book

/** Book archives never contain the global source catalogue or account credentials. */
enum class BookBackupContent { FULL, READING_DATA }

enum class BookBackupRestoreMode { MERGE_NOTES, REPLACE_READING_DATA }

data class BookReadingRestoreOptions(
    val mode: BookBackupRestoreMode = BookBackupRestoreMode.MERGE_NOTES,
    val bookmarks: Boolean = true,
    val highlights: Boolean = true,
    val progress: Boolean = mode == BookBackupRestoreMode.REPLACE_READING_DATA,
) {
    val hasSelection: Boolean get() = bookmarks || highlights || progress
}

data class BookBackupHistory(val id: String, val title: String, val createdAt: Long, val bytes: Long)
