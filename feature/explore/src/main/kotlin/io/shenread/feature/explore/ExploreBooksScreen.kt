package io.shenread.feature.explore

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.ShenCircularProgress
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.designsystem.component.ShenTopAppBar
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.SearchResult
import io.shenread.core.ui.component.BOOK_COVER_ASPECT_RATIO
import io.shenread.core.ui.component.BookCover
import io.shenread.core.ui.component.EmptyContent
import io.shenread.core.ui.component.LoadingContent
import io.shenread.core.ui.component.NextPageLoad
import io.shenread.core.ui.component.ShenLazyColumn
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExploreBooksScreen(
    onBack: () -> Unit,
    onBook: (io.shenread.core.model.book.BookId) -> Unit = {},
    modifier: Modifier = Modifier,
    viewModel: ExploreBooksViewModel = hiltViewModel(),
    onManageSource: (String, Boolean) -> Unit = { _, _ -> },
) {
    LaunchedEffect(viewModel) { viewModel.opened.collect(onBook) }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val isFavorite by viewModel.isFavorite.collectAsStateWithLifecycle()
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var showFilters by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val diagnose = { onManageSource(viewModel.sourceUrl, true) }
    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        snackbar.showSnackbar(message)
        viewModel.consumeMessage(message)
    }
    LifecycleStartEffect(viewModel) {
        viewModel.setActive(true)
        onStopOrDispose { viewModel.setActive(false) }
    }
    Scaffold(
        modifier = modifier.testTag("explore-books"),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            ExploreBooksTopBar(
                state,
                isFavorite,
                showFilters,
                onBack,
                onToggleFilters = {
                    showFilters = !showFilters
                    if (showFilters) scope.launch { scroll.scrollToItem(0) }
                },
                onToggleFavorite = { viewModel.setFavorite(!isFavorite) },
                menu = listOf(
                    "刷新书单" to {
                        viewModel.refresh()
                        scope.launch { scroll.scrollToItem(0) }
                    },
                    "管理书源" to { onManageSource(viewModel.sourceUrl, false) },
                    "诊断书源" to diagnose,
                ),
            )
        },
    ) { padding ->
        if (state.isPrivate) {
            Box(Modifier.fillMaxSize().padding(padding)) {
                EmptyContent("私密内容已锁定", actionLabel = "返回发现", onAction = onBack)
            }
            return@Scaffold
        }
        PullToRefreshBox(
            isRefreshing = state.isRefreshing && state.items.isNotEmpty(),
            onRefresh = viewModel::refresh,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (state.items.isNotEmpty()) {
                    state.error?.let { message ->
                        Box(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 20.dp)) {
                            ExploreInlineError(message, viewModel::retry, "刷新书单失败", diagnose)
                        }
                    }
                }
                ExploreBooksContent(state, scroll, viewModel, diagnose, showFilters)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExploreBooksTopBar(
    state: ExploreBooksUiState,
    isFavorite: Boolean,
    showFilters: Boolean,
    onBack: () -> Unit,
    onToggleFilters: () -> Unit,
    onToggleFavorite: () -> Unit,
    menu: List<Pair<String, () -> Unit>>,
) {
    ShenTopAppBar(
        title = {
            Column {
                Text(
                    state.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                state.source?.let {
                    Text(
                        it.name,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        navigationIcon = { ShenIconButton(onClick = onBack) { ShenIcon(ShenIcon.BACK, "返回发现") } },
        actions = { ExploreBooksActions(state, isFavorite, showFilters, onToggleFilters, onToggleFavorite, menu) },
    )
}

@Composable
private fun ExploreBooksActions(
    state: ExploreBooksUiState,
    isFavorite: Boolean,
    showFilters: Boolean,
    onToggleFilters: () -> Unit,
    onToggleFavorite: () -> Unit,
    menu: List<Pair<String, () -> Unit>>,
) {
    if (state.isPrivate) return
    val colors = MaterialTheme.colorScheme
    if (state.filters.items.isNotEmpty()) {
        val label = if (showFilters) "收起书单筛选" else "书单筛选"
        val tint = if (showFilters) colors.primary else colors.onSurface
        ShenIconButton(onClick = onToggleFilters) {
            ShenIcon(ShenIcon.FILTER, label, tint = tint)
        }
    }
    val favoriteIcon = if (isFavorite) ShenIcon.CHECK else ShenIcon.BOOKMARK
    val favoriteLabel = if (isFavorite) "移出常用分类" else "加入常用分类"
    val favoriteTint = if (isFavorite) colors.primary else colors.onSurface
    ShenIconButton(onClick = onToggleFavorite, enabled = state.source != null) {
        ShenIcon(favoriteIcon, favoriteLabel, tint = favoriteTint)
    }
    ExploreMoreMenu(menu)
}

@Composable
private fun ExploreBooksContent(
    state: ExploreBooksUiState,
    scroll: LazyListState,
    viewModel: ExploreBooksViewModel,
    onDiagnose: () -> Unit,
    showFilters: Boolean,
) {
    when {
        state.items.isEmpty() && !showFilters && state.isLoading -> LoadingContent()

        state.items.isEmpty() && !showFilters && state.error == null -> EmptyContent(
            "「${state.title}」暂时没有内容",
            actionLabel = "刷新",
            onAction = viewModel::refresh,
        )

        else -> ShenLazyColumn(
            state = scroll,
            modifier = Modifier.widthIn(max = 720.dp).fillMaxSize().testTag("explore-books-list"),
            contentPadding = PaddingValues(bottom = 16.dp),
            nextPage = NextPageLoad(
                hasItems = state.items.isNotEmpty(),
                hasMore = state.hasMore,
                isLoading = state.isLoading,
                hasError = state.error != null || state.loadMoreError != null,
                onLoadNext = viewModel::loadMore,
            ),
        ) {
            if (showFilters && state.filters.items.isNotEmpty()) {
                item(key = "filters") { ExploreBookFilters(state, viewModel) }
            }
            if (state.items.isEmpty()) {
                state.error?.let { error ->
                    item(key = "refresh-error") {
                        Box(Modifier.padding(horizontal = 20.dp)) {
                            ExploreInlineError(error, viewModel::retry, "书单加载失败", onDiagnose)
                        }
                    }
                }
            }
            items(state.items, key = { it.bookUrl }, contentType = { "book" }) { book ->
                ExploreBookRow(book, state.source) { viewModel.openDetails(book) }
            }
            if (state.error == null) {
                item(key = "footer") { ExploreBooksFooter(state, viewModel::retry, viewModel::loadMore, onDiagnose) }
            }
        }
    }
}

@Composable
private fun ExploreBookFilters(state: ExploreBooksUiState, viewModel: ExploreBooksViewModel) {
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.small).padding(12.dp),
    ) {
        ExploreKindsLayout(
            state.filters,
            onOpen = { viewModel.filter(it) },
            onAction = { viewModel.filter(it) },
            onValueChange = { kind, value -> viewModel.filter(kind, value) },
        )
    }
}

@Composable
private fun ExploreBooksFooter(
    state: ExploreBooksUiState,
    retry: () -> Unit,
    more: () -> Unit,
    onDiagnose: () -> Unit,
) {
    when {
        state.loadMoreError != null -> Box(Modifier.padding(horizontal = 20.dp)) {
            ExploreInlineError(state.loadMoreError, retry, "加载下一页失败", onDiagnose)
        }

        state.isLoading -> Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
            ShenCircularProgress(Modifier.size(24.dp))
        }

        state.items.isEmpty() -> Text(
            "这个分类暂时没有内容",
            Modifier.padding(20.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        state.hasMore -> TextButton(onClick = more, modifier = Modifier.fillMaxWidth()) { Text("加载更多") }

        else -> Text(
            "已加载全部内容",
            Modifier.fillMaxWidth().padding(16.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

@Composable
private fun ExploreBookRow(book: SearchResult, source: BookSource?, onOpen: () -> Unit) {
    val type = book.effectiveType(source?.type ?: 0)
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(onClickLabel = "查看详情", onClick = onOpen)
                .testTag("explore-book:${book.bookUrl}").padding(horizontal = 20.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BookCover(
                name = book.name,
                coverUrl = book.coverUrl,
                sourceUrl = source?.url,
                type = type,
                modifier = Modifier.width(52.dp).aspectRatio(BOOK_COVER_ASPECT_RATIO),
            )
            Column(Modifier.weight(1f).padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    book.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                ExploreBookSummary(book.author, maxLines = 1)
                ExploreBookSummary(book.intro.orEmpty(), maxLines = 2)
            }
        }
        HorizontalDivider(Modifier.padding(start = 86.dp, end = 20.dp))
    }
}

@Composable
private fun ExploreBookSummary(text: String, maxLines: Int) {
    if (text.isBlank()) return
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}
