@file:Suppress("MagicNumber")

package io.shenread.core.epub

import io.shenread.core.model.settings.ReaderSettings
import io.shenread.core.model.settings.readingColumns

/** Uses the current window, not device orientation or a device-wide tablet flag. */
internal fun ReaderSettings.epubColumns(widthDp: Float, heightDp: Float, vertical: Boolean = false): Int =
    readingColumns(widthDp, heightDp, vertical)
