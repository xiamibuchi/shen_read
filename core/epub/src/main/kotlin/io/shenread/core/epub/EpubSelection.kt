package io.shenread.core.epub

import io.shenread.core.model.book.EpubLocation

/** Native selection remains in WebView; only its action menu and exact DOM anchor cross to UI. */
data class EpubSelection(
    val location: EpubLocation,
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)
