package io.shenread.core.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

private const val LOAD_DEBOUNCE_MS = 180L

data class NextPageLoad(
    val hasItems: Boolean,
    val hasMore: Boolean,
    val isLoading: Boolean,
    val hasError: Boolean,
    val onLoadNext: () -> Unit,
)

/** Virtualized list with optional next-page loading. Provide stable item keys in the content. */
@Composable
fun ShenLazyColumn(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    nextPage: NextPageLoad? = null,
    content: LazyListScope.() -> Unit,
) {
    if (nextPage != null) {
        LoadNextPageOnScroll(
            state,
            nextPage.hasItems,
            nextPage.hasMore,
            nextPage.isLoading,
            nextPage.hasError,
            nextPage.onLoadNext,
        )
    }
    LazyColumn(
        modifier = modifier,
        state = state,
        contentPadding = contentPadding,
        verticalArrangement = verticalArrangement,
        content = content,
    )
}

/** Virtualized grid retaining the caller's stable keys and scroll state. */
@Composable
fun ShenLazyGrid(
    columns: GridCells,
    modifier: Modifier = Modifier,
    state: LazyGridState = rememberLazyGridState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: LazyGridScope.() -> Unit,
) {
    LazyVerticalGrid(
        columns = columns,
        modifier = modifier,
        state = state,
        contentPadding = contentPadding,
        horizontalArrangement = horizontalArrangement,
        verticalArrangement = verticalArrangement,
        content = content,
    )
}

/** Observe the last visible item; the caller owns paging, cancellation, errors and retries. */
@Composable
fun LoadNextPageOnScroll(
    listState: LazyListState,
    hasItems: Boolean,
    hasMore: Boolean,
    isLoading: Boolean,
    hasError: Boolean,
    onLoadNext: () -> Unit,
) {
    val canLoad by rememberUpdatedState(hasItems && hasMore && !isLoading && !hasError)
    val loadNext by rememberUpdatedState(onLoadNext)
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            canLoad && info.totalItemsCount > 0 && last >= info.totalItemsCount - 1
        }.distinctUntilChanged().collectLatest { atEnd ->
            if (atEnd) {
                delay(LOAD_DEBOUNCE_MS)
                loadNext()
            }
        }
    }
}
