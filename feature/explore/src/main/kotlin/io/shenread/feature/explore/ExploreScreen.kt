package io.shenread.feature.explore

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.datastore.ExploreFavorite
import io.shenread.core.designsystem.component.Card
import io.shenread.core.designsystem.component.FilterGroup
import io.shenread.core.designsystem.component.FilterMenu
import io.shenread.core.designsystem.component.LocalRootNavigation
import io.shenread.core.designsystem.component.MoreMenu
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.designsystem.component.ShenPageTabs
import io.shenread.core.designsystem.component.ShenSearchField
import io.shenread.core.designsystem.component.ShenTab
import io.shenread.core.designsystem.component.ShenTopAppBar
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.designsystem.component.shenPageHeaderTabWidth
import io.shenread.core.model.book.BookType
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.ExploreKind
import io.shenread.core.ui.component.EmptyContent
import io.shenread.core.ui.component.ErrorContent
import io.shenread.core.ui.component.LoadingContent
import io.shenread.core.ui.component.PrivacyUnlockDialog
import io.shenread.core.ui.component.ShenLazyColumn
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

private const val COLLAPSED_CHEVRON_ROTATION = -90f

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExploreScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ExploreViewModel = hiltViewModel(),
    onOpenCategory: (String, String, String) -> Unit = { _, _, _ -> },
    onOpenSource: () -> Unit = {},
    onSubscriptions: () -> Unit = {},
    searchContent: (@Composable (active: Boolean) -> Unit)? = null,
    onManageSource: (String, Boolean) -> Unit = { _, _ -> },
    biometricAvailable: Boolean = false,
    onBiometricRequest: (Boolean, () -> Unit) -> Unit = { _, _ -> },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var selectedType by rememberSaveable { mutableStateOf<BookType?>(null) }
    var selectedGroup by rememberSaveable { mutableStateOf<String?>(null) }
    val privateSources by viewModel.privateSources.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val message by viewModel.message.collectAsStateWithLifecycle()
    val pager = rememberPagerState { if (searchContent == null) 1 else 2 }
    val availableSources = (state as? ExploreUiState.Ready)?.sources
    val filters = remember(availableSources) { availableSources?.let(::ExploreSourceFilters) }
    val type = selectedType?.takeIf { filters != null && it in filters.types }
    val group = selectedGroup?.takeIf { filters != null && it in filters.groups }
    val visibleSources = remember(filters, query, type, group) { filters?.matching(query, type, group).orEmpty() }
    LaunchedEffect(filters) {
        if (filters != null) {
            selectedType = type
            selectedGroup = group
        }
    }
    LifecycleStartEffect(viewModel) {
        viewModel.setActive(true)
        onStopOrDispose { viewModel.setActive(false) }
    }
    LaunchedEffect(message) {
        message?.let { snackbar.showSnackbar(it) }
        viewModel.consumeMessage()
    }
    Scaffold(
        modifier = modifier.testTag("explore-home"),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            ExploreTopBar(onBack, pager, searchContent != null) {
                ShenIconButton(onClick = {
                    searching = !searching
                    if (!searching) query = ""
                }) {
                    ShenIcon(ShenIcon.SEARCH, "搜索发现书源")
                }
                ExploreFiltersMenu(filters, type, group, { selectedType = it }, { selectedGroup = it })
                ShenIconButton(onClick = viewModel::refresh) {
                    ShenIcon(ShenIcon.REFRESH, "刷新发现分类")
                }
                ExploreHomeMenu(
                    viewModel,
                    onOpenSource,
                    onSubscriptions,
                    biometricAvailable,
                    onBiometricRequest,
                )
            }
        },
    ) { padding ->
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).testTag("explore-pages"),
            beyondViewportPageCount = 1,
        ) { page ->
            if (page == 0) {
                ExploreDiscoveryContent(
                    state,
                    visibleSources,
                    viewModel,
                    onOpenCategory,
                    onManageSource,
                    privateSources,
                    onOpenSource,
                    query = query.takeIf { searching },
                    onQueryChange = { query = it },
                )
            } else {
                searchContent?.invoke(pager.currentPage == page)
            }
        }
    }
}

@Composable
private fun ExploreHomeMenu(
    viewModel: ExploreViewModel,
    onOpenSource: () -> Unit,
    onSubscriptions: () -> Unit,
    biometricAvailable: Boolean,
    onBiometricRequest: (Boolean, () -> Unit) -> Unit,
) {
    val settings by viewModel.privacySettings.collectAsStateWithLifecycle()
    val unlocked by viewModel.privacyUnlocked.collectAsStateWithLifecycle()
    var unlockDialog by remember { mutableStateOf(false) }
    ExploreMoreMenu(
        buildList {
            add("书源管理" to onOpenSource)
            add("订阅与追更" to onSubscriptions)
            if (settings?.passwordConfigured == true) {
                add(
                    if (unlocked) {
                        "锁定私密内容" to { viewModel.lockPrivateContent() }
                    } else {
                        "解锁私密内容" to { unlockDialog = true }
                    },
                )
            }
        },
    )
    if (unlockDialog) {
        PrivacyUnlockDialog(
            biometricAvailable = biometricAvailable,
            biometricEnabled = settings?.biometricEnabled == true,
            onPassword = viewModel::unlockPrivateContent,
            onBiometric = {
                onBiometricRequest(true) {
                    viewModel.unlockPrivateContentWithBiometric()
                    unlockDialog = false
                }
            },
            onDismiss = { unlockDialog = false },
        )
    }
}

@Composable
private fun ExploreDiscoveryContent(
    state: ExploreUiState,
    sources: List<BookSource>,
    viewModel: ExploreViewModel,
    onOpenCategory: (String, String, String) -> Unit,
    onManageSource: (String, Boolean) -> Unit,
    privateSources: Set<String>,
    onOpenSource: () -> Unit,
    query: String?,
    onQueryChange: (String) -> Unit,
) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (query != null) {
            val keyboard = LocalSoftwareKeyboardController.current
            ShenSearchField(
                value = query,
                onValueChange = onQueryChange,
                hint = "搜索书源",
                modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
            )
        }
        when (state) {
            ExploreUiState.Loading -> LoadingContent()

            ExploreUiState.NoSource -> EmptyContent(
                "没有可用的发现书源\n导入带发现规则的书源，或在书源管理中启用发现",
                actionLabel = "书源管理",
                onAction = onOpenSource,
            )

            is ExploreUiState.Failed -> ErrorContent(state.message, onRetry = viewModel::load)

            is ExploreUiState.Ready -> ExploreSourceList(
                sources,
                state,
                viewModel,
                onOpenCategory,
                onManageSource,
                privateSources,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExploreTopBar(onBack: () -> Unit, pager: PagerState, hasSearch: Boolean, actions: @Composable () -> Unit) =
    BoxWithConstraints {
        val scope = rememberCoroutineScope()
        val keyboard = LocalSoftwareKeyboardController.current
        LaunchedEffect(pager, keyboard) {
            snapshotFlow { pager.currentPage }.drop(1).collect { keyboard?.hide() }
        }
        val tabWidth = shenPageHeaderTabWidth(maxWidth)
        ShenTopAppBar(
            title = {
                if (hasSearch) {
                    ShenPageTabs(
                        listOf(ShenTab("发现", tabWidth), ShenTab("搜索", tabWidth)),
                        pager.currentPage + pager.currentPageOffsetFraction,
                        { page -> scope.launch { pager.animateScrollToPage(page) } },
                        Modifier.height(64.dp),
                    )
                } else {
                    Text("发现", fontSize = 16.sp)
                }
            },
            containerColor = MaterialTheme.colorScheme.background,
            navigationIcon = {
                if (LocalRootNavigation.current == null) {
                    ShenIconButton(onClick = onBack) { ShenIcon(ShenIcon.BACK, "返回") }
                }
            },
            actions = { if (pager.currentPage == 0) actions() },
        )
    }

@Composable
private fun ExploreSourceList(
    sources: List<BookSource>,
    state: ExploreUiState.Ready,
    viewModel: ExploreViewModel,
    onOpenCategory: (String, String, String) -> Unit,
    onManageSource: (String, Boolean) -> Unit,
    privateSources: Set<String>,
) {
    val scroll = rememberLazyListState()
    val favorites by viewModel.favorites.collectAsStateWithLifecycle()
    val sourcesByUrl = remember(sources) { sources.associateBy { it.url } }
    val visibleFavorites = remember(favorites, sourcesByUrl) { favorites.filter { it.sourceUrl in sourcesByUrl } }
    if (sources.isEmpty()) {
        EmptyContent("没有匹配的书源")
    } else {
        ShenLazyColumn(
            modifier = Modifier.widthIn(max = 720.dp).fillMaxSize(),
            state = scroll,
            contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (visibleFavorites.isNotEmpty()) {
                item(key = "favorites-heading") { DiscoverySectionTitle("常用分类") }
                items(
                    visibleFavorites,
                    key = { "favorite:${it.sourceUrl.length}:${it.sourceUrl}${it.groupUrl}" },
                    contentType = { "favorite" },
                ) { favorite ->
                    FavoriteCategoryRow(
                        favorite,
                        sourcesByUrl.getValue(favorite.sourceUrl).name,
                        onOpen = { onOpenCategory(favorite.sourceUrl, favorite.title, favorite.groupUrl) },
                        onRemove = { viewModel.removeFavorite(favorite) },
                    )
                }
            }
            items(sources, key = { "source:${it.url}" }, contentType = { "source" }) { source ->
                SourceDiscoveryRow(
                    source,
                    state,
                    viewModel,
                    source.url in privateSources,
                    onManageSource,
                ) { selected, kind ->
                    onOpenCategory(selected.url, kind.displayTitle, kind.url.orEmpty())
                }
            }
        }
    }
}

@Composable
private fun DiscoverySectionTitle(title: String) {
    Text(
        title,
        Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun FavoriteCategoryRow(
    favorite: ExploreFavorite,
    sourceName: String,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).heightIn(min = 56.dp).clickable(onClick = onOpen)
                .padding(start = 20.dp, top = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShenIcon(ShenIcon.BOOKMARK, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text(favorite.title, style = MaterialTheme.typography.titleSmall, maxLines = 2)
                Text(
                    sourceName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        ExploreMoreMenu(listOf("移出常用分类" to onRemove), "管理常用分类 ${favorite.title}")
    }
    HorizontalDivider(Modifier.padding(horizontal = 20.dp))
}

@Composable
private fun ExploreFiltersMenu(
    filters: ExploreSourceFilters?,
    type: BookType?,
    group: String?,
    onType: (BookType?) -> Unit,
    onGroup: (String?) -> Unit,
) {
    val groups = buildList {
        val sourceTypes = filters?.types.orEmpty()
        if (sourceTypes.isNotEmpty()) {
            val types = listOf(null) + sourceTypes
            add(FilterGroup("内容类型", types.map { it?.label ?: "全部类型" }, types.indexOf(type)) { onType(types[it]) })
        }
        val sourceGroups = filters?.groups.orEmpty()
        if (sourceGroups.isNotEmpty()) {
            val options = listOf(null) + sourceGroups
            val labels = options.map { it?.ifBlank { "未分组" } ?: "全部分组" }
            add(FilterGroup("书源分组", labels, options.indexOf(group)) { onGroup(options[it]) })
        }
    }
    if (groups.isEmpty()) {
        ShenIconButton(
            onClick = {},
            modifier = Modifier.semantics { stateDescription = "暂无可筛选项" },
            enabled = false,
        ) {
            ShenIcon(ShenIcon.FILTER, "筛选", Modifier.size(20.dp))
        }
    } else {
        FilterMenu(
            groups = groups,
            onClear = {
                onType(null)
                onGroup(null)
            },
        )
    }
}

@Composable
private fun SourceDiscoveryRow(
    source: BookSource,
    state: ExploreUiState.Ready,
    viewModel: ExploreViewModel,
    privateSource: Boolean,
    onManageSource: (String, Boolean) -> Unit,
    onOpen: (BookSource, ExploreKind) -> Unit,
) {
    val expanded = state.expandedSource == source.url
    val expandLabel = if (expanded) "收起分类" else "展开分类"
    val expansionState = if (expanded) "已展开" else "已收起"
    val colors = MaterialTheme.colorScheme
    val containerColor = if (expanded) colors.primaryContainer else colors.surfaceContainerHigh
    val titleColor = if (expanded) colors.onPrimaryContainer else colors.onSurface
    val detailColor = if (expanded) colors.onPrimaryContainer else colors.onSurfaceVariant
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Card(
            Modifier.fillMaxWidth().testTag("explore-source:${source.url}"),
            containerColor = containerColor,
        ) {
            Row(
                Modifier.fillMaxWidth().padding(end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f).heightIn(min = 56.dp)
                        .semantics { stateDescription = expansionState }
                        .clickable(onClickLabel = expandLabel) {
                            viewModel.selectSource(source)
                        }.padding(start = 14.dp, top = 8.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SourceDisclosureIcon(expanded)
                    DiscoverySourceTitle(source, privateSource, titleColor, detailColor, Modifier.weight(1f))
                }
                ExploreMoreMenu(
                    listOf(
                        "管理书源" to { onManageSource(source.url, false) },
                        "诊断书源" to { onManageSource(source.url, true) },
                        (if (privateSource) "取消私密" else "设为私密") to {
                            viewModel.setSourcePrivate(source, !privateSource)
                        },
                        "停用发现" to { viewModel.disableSource(source, discoveryOnly = true) },
                        "停用书源" to { viewModel.disableSource(source, discoveryOnly = false) },
                    ),
                    "管理 ${source.name}",
                )
            }
        }
        if (expanded) {
            SourceCategories(state, viewModel, { onManageSource(source.url, true) }, onOpen)
        }
    }
}

@Composable
private fun SourceDisclosureIcon(expanded: Boolean) {
    val rotation = if (expanded) 0f else COLLAPSED_CHEVRON_ROTATION
    val colors = MaterialTheme.colorScheme
    val tint = if (expanded) colors.onPrimaryContainer else colors.onSurfaceVariant
    ShenIcon(
        ShenIcon.DOWN,
        null,
        Modifier.size(14.dp).rotate(rotation),
        tint = tint,
    )
}

@Composable
private fun DiscoverySourceTitle(
    source: BookSource,
    privateSource: Boolean,
    titleColor: Color,
    detailColor: Color,
    modifier: Modifier,
) {
    Column(modifier) {
        Text(
            source.name,
            color = titleColor,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (privateSource) {
            Text(
                "私密",
                style = MaterialTheme.typography.labelSmall,
                color = detailColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SourceCategories(
    state: ExploreUiState.Ready,
    viewModel: ExploreViewModel,
    onDiagnose: () -> Unit,
    onOpen: (BookSource, ExploreKind) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(top = 4.dp),
    ) {
        io.shenread.core.designsystem.component.StableLinearProgress(state.isLoading || state.actionRunning)
        if (state.error != null) {
            ExploreInlineError(state.error, viewModel::refresh, title = "分类加载失败", onDiagnose = onDiagnose)
        }
        if (!state.isLoading && state.kinds.items.isEmpty() && state.error == null) {
            Text("该书源暂未提供分类", Modifier.padding(12.dp))
        }
        ExploreKindsLayout(
            kinds = state.kinds,
            onOpen = { viewModel.openKind(it, onOpen) },
            onAction = viewModel::runAction,
            onValueChange = viewModel::changeValue,
        )
    }
}

@Composable
internal fun ExploreMoreMenu(actions: List<Pair<String, () -> Unit>>, label: String = "更多操作") {
    var expanded by remember { mutableStateOf(false) }
    MoreMenu(
        expanded = expanded,
        onDismiss = { expanded = false },
        trigger = { ShenIconButton(onClick = { expanded = !expanded }) { ShenIcon(ShenIcon.MORE, label) } },
    ) {
        actions.forEach { (name, action) ->
            ShenDropdownMenuItem(text = { Text(name) }, onClick = {
                expanded = false
                action()
            })
        }
    }
}

@Composable
internal fun ExploreInlineError(message: String, retry: () -> Unit, title: String, onDiagnose: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(title, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleSmall)
        Text(
            message,
            Modifier.padding(top = 4.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = retry) { Text("重试") }
            TextButton(onClick = onDiagnose) { Text("诊断书源") }
        }
    }
}
