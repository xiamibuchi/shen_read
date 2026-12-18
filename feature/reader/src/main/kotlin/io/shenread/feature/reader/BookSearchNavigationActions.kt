package io.shenread.feature.reader

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.TextButton

@Composable
internal fun BookSearchNavigationActions(
    state: BookSearchUiState,
    previous: () -> Unit,
    next: () -> Unit,
    results: () -> Unit,
) {
    val index = state.result.hits.indexOfFirst { it.id == state.selectedHitId }
    if (index < 0) return
    TextButton(
        onClick = previous,
        enabled = !state.searching && index > 0,
        modifier = Modifier.testTag("book-search-previous-hit"),
    ) { Text("上一处", style = MaterialTheme.typography.labelSmall) }
    Text(
        "第 ${index + 1} 处",
        style = MaterialTheme.typography.labelSmall,
    )
    TextButton(
        onClick = next,
        enabled = !state.searching && (index < state.result.hits.lastIndex || state.result.nextCursor != null),
        modifier = Modifier.testTag("book-search-next-hit"),
    ) { Text("下一处", style = MaterialTheme.typography.labelSmall) }
    TextButton(onClick = results, modifier = Modifier.testTag("book-search-show-results")) {
        Text("结果", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun ReaderBookSearchActions(viewModel: ReaderViewModel) {
    val state by viewModel.bookSearchState.collectAsStateWithLifecycle()
    val canReturn by viewModel.canReturnFromSearch.collectAsStateWithLifecycle()
    if (canReturn) {
        BookSearchNavigationActions(
            state,
            viewModel::previousSearchHit,
            viewModel::nextSearchHit,
            viewModel::openBookSearch,
        )
    }
}
