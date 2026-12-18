package io.shenread.feature.reader

import io.shenread.core.model.book.Bookmark
import java.util.Locale

/** Saved content coordinates, never a rendered page or a zero offset from an unrelated format. */
internal fun Bookmark.positionLabel(): String {
    val anchor = locator
    return when (anchor?.resource) {
        "epub-v1" -> {
            val progression = anchor.epub?.progression?.takeIf { it.isFinite() && it in 0.0..1.0 }
            progression?.let { "资源内进度 ${(it * PERCENT_SCALE).toInt()}%" } ?: "图文资源位置"
        }

        "pdf-page-v1", "page-v1" -> {
            val zoom = anchor.viewport?.zoom?.takeIf { it.isFinite() && it > 0f }
            val page = "第 ${anchor.chapterIndex + 1} 页"
            zoom?.let { "$page · 缩放 ${String.format(Locale.ROOT, "%.1f", it)} 倍" } ?: page
        }

        else -> "章内第 ${charOffset.coerceAtLeast(0)} 字"
    }
}

internal fun Bookmark.excerpt(): String? = (
    locator?.epub?.highlight?.takeIf { it.isNotBlank() }
        ?: locator?.quote?.takeIf { it.isNotBlank() }
    )
    ?.take(EXCERPT_LENGTH)

private const val PERCENT_SCALE = 100
private const val EXCERPT_LENGTH = 160
