package io.shenread.feature.bookshelf

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.designsystem.component.ShenPageTabs
import io.shenread.core.designsystem.component.ShenSearchField
import io.shenread.core.designsystem.component.ShenTab
import io.shenread.core.designsystem.component.shenPageHeaderTabWidth

@Composable
internal fun ShelfHeader(
    viewModel: BookshelfViewModel,
    onImport: () -> Unit,
    pagePosition: Float,
    onPageSelected: (Int) -> Unit,
    more: @Composable () -> Unit,
) {
    val choosing by viewModel.selectionMode.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    val selection by viewModel.selection.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    val folders by viewModel.selectedFolders.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    val history by viewModel.history.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    val query by viewModel.query.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    var searching by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val closeSearch: () -> Unit = {
        searching = false
        viewModel.setQuery("")
        keyboard?.hide()
    }
    BackHandler(searching && !choosing, onBack = closeSearch)
    BoxWithConstraints {
        val tabWidth = shenPageHeaderTabWidth(maxWidth)
        Row(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                )
                .padding(start = 16.dp, end = 8.dp).height(64.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (choosing) {
                Box(
                    Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .clickable { viewModel.setSelectionMode(false) },
                    contentAlignment = Alignment.CenterStart,
                ) { Text("取消", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }
                val label = if (folders.isEmpty()) {
                    "已选 ${selection.size} 本"
                } else {
                    "已选 ${folders.size} 组 · ${selection.size} 本"
                }
                Text(label, Modifier.weight(1f), fontSize = 14.sp, maxLines = 2)
                ShelfSelectionButtons(
                    viewModel::invertVisible,
                    viewModel::selectRange,
                    viewModel::selectVisible,
                )
            } else {
                ShenPageTabs(
                    listOf(ShenTab("书架", tabWidth), ShenTab("阅读历史", tabWidth + 28.dp)),
                    pagePosition,
                    onPageSelected,
                )
                if (searching) {
                    ShenSearchField(
                        value = query,
                        onValueChange = viewModel::setQuery,
                        hint = if (history) "搜索阅读历史" else "搜索当前分组",
                        onClose = closeSearch,
                        modifier = Modifier.weight(1f),
                        inputModifier = Modifier.focusRequester(focus).testTag("shelf-search"),
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                    )
                    LaunchedEffect(Unit) { focus.requestFocus() }
                } else {
                    Spacer(Modifier.weight(1f))
                    ShenIconButton(onClick = {
                        searching = true
                    }, Modifier.size(48.dp)) { ShenIcon(ShenIcon.SEARCH, "搜索书架", Modifier.size(20.dp)) }
                    ShelfFilterMenu(viewModel)
                    ShenIconButton(onClick = onImport, Modifier.size(48.dp)) {
                        ShenIcon(ShenIcon.ADD, "导入本地图书", Modifier.size(20.dp))
                    }
                    more()
                }
            }
        }
    }
}
