package io.shenread.core.model.book

/** Original image identity; independent of reading position and renderer-private URLs. */
data class EpubImage(val href: String, val title: String = "书内图片")

data class ReaderImageInfo(val fileName: String, val mimeType: String)
