package io.shenread.feature.bookshelf.downloads

import java.util.Locale

internal fun downloadChapterLabel(book: NamedBookDownload): String {
    val total = book.totalChapters
    val task = book.task
    val completed = (task.completed - task.failed).coerceAtLeast(0)
    val chapters = if (total > 0) "章节：已完成 $completed / 共 $total 章" else "章节：目录尚未获取"
    return chapters + if (task.failed > 0) " · 失败 ${task.failed} 章" else ""
}

internal fun downloadBookSizeLabel(book: NamedBookDownload): String = if (book.hasCompleteCache) {
    "总大小：${formatDownloadBytes(book.cachedBytes)}（当前缓存）"
} else {
    "已缓存：${formatDownloadBytes(book.cachedBytes)} · 总大小未知"
}

internal fun downloadFileSizeLabel(downloaded: Long, total: Long): String =
    "已下载：${formatDownloadBytes(downloaded.coerceAtLeast(0))} · 总大小：${formatDownloadBytes(total)}"

internal fun formatDownloadBytes(bytes: Long): String = when {
    bytes < 0 -> "未知"
    bytes < KIBIBYTE -> "$bytes B"
    bytes < MEBIBYTE -> String.format(Locale.ROOT, "%.1f KB", bytes / KIBIBYTE)
    bytes < GIBIBYTE -> String.format(Locale.ROOT, "%.1f MB", bytes / MEBIBYTE)
    else -> String.format(Locale.ROOT, "%.1f GB", bytes / GIBIBYTE)
}

private const val KIBIBYTE = 1024.0
private const val MEBIBYTE = KIBIBYTE * KIBIBYTE
private const val GIBIBYTE = MEBIBYTE * KIBIBYTE
