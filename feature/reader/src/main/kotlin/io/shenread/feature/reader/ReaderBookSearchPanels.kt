package io.shenread.feature.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun ReaderBookSearchPanel(viewModel: ReaderViewModel, isLocal: Boolean) {
    val visible by viewModel.bookSearchVisible.collectAsStateWithLifecycle()
    if (!visible) return
    val state by viewModel.bookSearchState.collectAsStateWithLifecycle()
    val reader by viewModel.uiState.collectAsStateWithLifecycle()
    val pending by viewModel.pendingRestore.collectAsStateWithLifecycle()
    val download by viewModel.bookSearchDownload.collectAsStateWithLifecycle()
    if (pending != null) return
    BookSearchSheet(
        state, (reader as? ReaderUiState.Reading)?.chapter?.index, isLocal,
        onQueryChange = viewModel::updateBookSearch, onHit = viewModel::openSearchHit,
        onCancel = viewModel::cancelBookSearch, onDismiss = viewModel::closeBookSearch,
        downloadState = download.takeUnless { isLocal },
        onDownload = if (isLocal) null else viewModel::startFullBookSearch,
        onCancelDownload = if (isLocal) null else viewModel::cancelFullBookSearch,
        onNextPage = viewModel::nextSearchPage,
    )
}

@Composable
internal fun EpubBookSearchPanel(viewModel: EpubReaderViewModel) {
    val visible by viewModel.bookSearchVisible.collectAsStateWithLifecycle()
    if (!visible) return
    val state by viewModel.bookSearchState.collectAsStateWithLifecycle()
    val location by viewModel.location.collectAsStateWithLifecycle()
    BookSearchSheet(
        state,
        location?.chapterIndex,
        isLocal = true,
        unit = "节",
        onQueryChange = viewModel::updateBookSearch,
        onHit = viewModel::openSearchHit,
        onCancel = viewModel::cancelBookSearch,
        onDismiss = viewModel::closeBookSearch,
        onNextPage = viewModel::nextSearchPage,
    )
}
