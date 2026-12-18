package io.shenread.feature.reader

import io.shenread.core.model.book.ReadingAnchorMatch
import io.shenread.core.model.book.ReadingLocator

internal data class PendingReadingRestore(
    val original: ReadingLocator,
    val match: ReadingAnchorMatch,
    val initial: Boolean,
    val bookmarkId: Long? = null,
)
