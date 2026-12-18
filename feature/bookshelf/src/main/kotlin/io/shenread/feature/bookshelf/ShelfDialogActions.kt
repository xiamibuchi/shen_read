package io.shenread.feature.bookshelf

import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSummary

internal val LocalShelfDialogs = androidx.compose.runtime.compositionLocalOf<ShelfDialogActions?> { null }

internal data class ShelfDialogActions(
    val more: (BookSummary, androidx.compose.ui.unit.IntRect) -> Unit,
    val delete: (List<BookId>) -> Unit,
    val archive: (List<BookId>) -> Unit,
    val clearDownloads: (List<BookId>) -> Unit,
    val send: (List<BookId>) -> Unit,
)
