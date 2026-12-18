package io.shenread.feature.reader

import io.shenread.core.model.book.BookId

internal fun ReaderViewModel.editChapter() {
    val (resume, _) = correctionSnapshot() ?: return
    correction.open(BookId(readingBookId), resume)
}

internal fun ReaderViewModel.editSelection(range: IntRange) {
    val (resume, selection) = correctionSnapshot(range) ?: return
    correction.open(BookId(readingBookId), resume, selection)
    cancelSelection()
}

internal fun ReaderViewModel.undoCorrection() {
    val (resume, _) = correctionSnapshot() ?: return
    correction.undo(BookId(readingBookId), resume)
}

internal fun ReaderViewModel.exportCorrected(uri: String) = correction.export(BookId(readingBookId), uri)
