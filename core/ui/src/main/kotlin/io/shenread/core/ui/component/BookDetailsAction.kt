package io.shenread.core.ui.component

import androidx.compose.runtime.staticCompositionLocalOf
import io.shenread.core.model.book.BookId

/** The app supplies cross-feature navigation; reusable previews only emit a book identity. */
val LocalBookDetailsAction = staticCompositionLocalOf<((BookId) -> Unit)?> { null }
