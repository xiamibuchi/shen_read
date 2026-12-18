package io.shenread.core.model.book

enum class BookExportKind { ORIGINAL, TXT, EPUB, CBZ, READING_BACKUP, READING_DATA_BACKUP }

data class BookExportOption(val kind: BookExportKind, val fileName: String, val mimeType: String)

data class BookExportInfo(
    val options: List<BookExportOption>,
    val cachedChapters: Int,
    val totalChapters: Int,
    val isLocal: Boolean,
    val backupUnavailableReason: String? = null,
)
