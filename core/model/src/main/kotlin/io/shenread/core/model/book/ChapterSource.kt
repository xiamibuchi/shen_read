package io.shenread.core.model.book

import io.shenread.core.model.source.TocChapter

data class ChapterSourceOverride(
    val bookId: String,
    val chapterIndex: Int,
    val logicalUrl: String?,
    val logicalTitle: String,
    val baseOrigin: String,
    val baseBookUrl: String,
    val targetOrigin: String,
    val targetBookUrl: String,
    val targetChapterUrl: String,
    val targetTitle: String,
    val token: String,
    val active: Boolean = true,
    val pending: Boolean = false,
)

data class ChapterSourceDirectory(
    val original: ChapterSourceOverride,
    val chapters: List<TocChapter>,
    val sourceFingerprint: String,
)

data class ChapterSourcePreview(val directory: ChapterSourceDirectory, val targetIndex: Int, val body: String)
