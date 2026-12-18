package io.shenread.feature.reader

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.ShenSearchField
import io.shenread.core.designsystem.component.ShenSortOrderIcon
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.BookChapter

@Composable
internal fun ReaderDirectoryToolbar(
    query: String,
    onQuery: (String) -> Unit,
    reversed: Boolean,
    onReverse: (Boolean) -> Unit,
    searchTag: String = "reader-directory-search",
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ShenSearchField(
            value = query,
            onValueChange = onQuery,
            hint = "搜索",
            imeAction = ImeAction.Default,
            modifier = Modifier.weight(1f).testTag(searchTag),
        )
        TextButton(
            onClick = { onReverse(!reversed) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("reader-directory-order"),
        ) {
            ShenSortOrderIcon(reversed, Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text(if (reversed) "倒序" else "正序")
        }
    }
}

@Composable
internal fun rememberReaderDirectoryListState(
    selectedIndex: Int,
    itemCount: Int,
    query: String,
    reversed: Boolean,
): LazyListState {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = selectedIndex.coerceAtLeast(0))
    var lastOrder by remember { mutableStateOf(reversed) }
    LaunchedEffect(selectedIndex, itemCount, query, reversed) {
        val orderChanged = lastOrder != reversed
        lastOrder = reversed
        if (itemCount > 0) {
            list.requestScrollToItem(if (orderChanged) 0 else selectedIndex.coerceAtLeast(0))
        }
    }
    return list
}

internal fun orderedDirectory(chapters: List<BookChapter>, query: String, reversed: Boolean): List<BookChapter> {
    val term = query.trim()
    val matching = if (term.isEmpty()) {
        chapters
    } else {
        chapters.filter { it.title.contains(term, ignoreCase = true) || term in it.index.toString() }
    }
    return if (reversed) matching.asReversed() else matching
}
