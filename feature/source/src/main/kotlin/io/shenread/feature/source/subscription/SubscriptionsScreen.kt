package io.shenread.feature.source.subscription

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.MoreMenu
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.ShenLinearProgress
import io.shenread.core.designsystem.component.ShenPageTopBar
import io.shenread.core.designsystem.component.ShenSearchField
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.designsystem.window.*
import io.shenread.core.model.source.*
import io.shenread.core.ui.component.NextPageLoad
import io.shenread.core.ui.component.ShenLazyColumn

private const val ARTICLE_LIST_WEIGHT = 0.42f
private const val ARTICLE_BODY_WEIGHT = 0.58f

@Composable
@Suppress("LongMethod", "CyclomaticComplexMethod", "CognitiveComplexMethod") // Compose page and conditional actions.
fun SubscriptionsScreen(
    onBack: () -> Unit,
    onRuleSubscriptions: () -> Unit,
    vm: SubscriptionsViewModel = hiltViewModel(),
    onLogin: (String) -> Unit = {},
    readerTools: @Composable (SubscriptionArticle) -> Unit = {},
    onSyncSettings: () -> Unit = {},
) {
    val sources by vm.sources.collectAsStateWithLifecycle()
    val source by vm.source.collectAsStateWithLifecycle()
    val article by vm.article.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val message by vm.error.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf("articles") }
    var editorUrl by rememberSaveable { mutableStateOf<String?>(null) }
    val editor = sources.find { it.sourceUrl == editorUrl }
    val pageStates = rememberSaveableStateHolder()
    var editing by rememberSaveable { mutableStateOf(false) }
    var appearance by rememberSaveable { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var workspace by rememberSaveable { mutableStateOf<String?>(null) }
    var updates by remember { mutableStateOf<ContentSource?>(null) }
    var filter by rememberSaveable { mutableStateOf("全部") }
    val back = {
        when {
            article != null -> vm.closeArticle()
            source != null -> vm.select(null)
            tab == "follows" -> tab = "articles"
            else -> onBack()
        }
    }
    BackHandler { back() }
    SubscriptionExport(vm)
    when {
        workspace != null -> SubscriptionWorkspacePage(vm, requireNotNull(workspace), {
            workspace = null
        }, onSyncSettings)

        appearance -> SubscriptionPreferencesPage(vm) { appearance = false }

        editing -> SubscriptionRuleEditor(editor, vm, { editing = false })

        adding -> SubscriptionImport(vm) { adding = false }

        updates != null -> SubscriptionUpdateSettings(requireNotNull(updates), vm) { updates = null }

        else -> {
            val wide = currentShenWindowSize().width == ShenWindowWidth.Expanded
            Scaffold(Modifier.testTag("subscriptions"), topBar = {
                ShenPageTopBar(article?.title ?: sources.find { it.sourceUrl == source }?.sourceName ?: "订阅", back) {
                    SubMenu(
                        listOf(
                            "刷新" to { article?.let { vm.open(it, refresh = true) } ?: vm.refresh() },
                            "追更下载" to {
                                tab = "follows"
                                vm.select(null)
                            },
                            "书源规则" to onRuleSubscriptions,
                            "订阅设置" to { appearance = true },
                            "离线任务" to { workspace = "离线任务" },
                            "收藏分组管理" to { workspace = "收藏分组管理" },
                            "文章清理" to { workspace = "文章清理" },
                            "备份与同步" to { workspace = "备份与同步" },
                            "取消当前任务" to vm::cancel,
                            "阅读记录" to {
                                vm.select(null)
                                filter = "历史"
                                tab = "articles"
                            },
                        ),
                    )
                }
            }) { padding ->
                Column(Modifier.fillMaxSize().padding(padding)) {
                    message?.let { notice ->
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(notice, Modifier.weight(1f), maxLines = 3, style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = vm::clearMessage) { Text("关闭") }
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(4.dp)) {
                        if (busy) ShenLinearProgress(Modifier.fillMaxWidth())
                    }
                    if (article != null && !wide) {
                        SubscriptionReader(
                            requireNotNull(article),
                            sources,
                            vm,
                            onLogin,
                            Modifier.weight(1f),
                            readerTools,
                        ) {
                            appearance =
                                true
                        }
                    } else {
                        if (source == null) {
                            FlowRow(Modifier.padding(horizontal = 16.dp)) {
                                TextButton(onClick = { tab = "articles" }) {
                                    Text(
                                        if (tab ==
                                            "articles"
                                        ) {
                                            "✓ 文章"
                                        } else {
                                            "文章"
                                        },
                                    )
                                }
                                TextButton(onClick = { tab = "sources" }) {
                                    Text(
                                        if (tab ==
                                            "sources"
                                        ) {
                                            "✓ 订阅源"
                                        } else {
                                            "订阅源"
                                        },
                                    )
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth().weight(1f)) {
                            val listModifier = if (article != null &&
                                wide
                            ) {
                                Modifier.weight(ARTICLE_LIST_WEIGHT)
                            } else {
                                Modifier.weight(1f)
                            }
                            Box(listModifier.fillMaxHeight()) {
                                when (if (source != null) "articles" else tab) {
                                    "follows" -> SubscriptionFollows(vm)

                                    "sources" -> SubscriptionSourcesManager(
                                        vm,
                                        {
                                            editorUrl = it.sourceUrl
                                            editing = true
                                        },
                                        {
                                            adding = true
                                        },
                                        {
                                            updates = it
                                        },
                                        onLogin,
                                    )

                                    else -> pageStates.SaveableStateProvider("articles") {
                                        SubscriptionArticles(vm, filter, {
                                            filter =
                                                it
                                        })
                                    }
                                }
                            }
                            if (article != null && wide) {
                                VerticalDivider()
                                SubscriptionReader(
                                    requireNotNull(article),
                                    sources,
                                    vm,
                                    onLogin,
                                    Modifier.weight(ARTICLE_BODY_WEIGHT),
                                    readerTools = readerTools,
                                    onAppearance = { appearance = true },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SubMenu(actions: List<Pair<String, () -> Unit>>, label: String = "更多") {
    var expanded by remember { mutableStateOf(false) }
    MoreMenu(expanded, { expanded = false }, sheetOnCompact = true, trigger = {
        TextButton(onClick = { expanded = true }) { Text(label) }
    }) {
        actions.forEach { (text, action) ->
            if (text.isEmpty()) {
                HorizontalDivider()
            } else {
                ShenDropdownMenuItem(
                    text = { Text(text) },
                    onClick = {
                        expanded = false
                        action()
                    },
                )
            }
        }
    }
}

internal fun offlineLabel(article: SubscriptionArticle): String = when (article.offlineState) {
    "IMAGES" -> "正文和图片"
    "FULL" -> "全部静态资源已保存"
    "PARTIAL" -> "部分资源未保存"
    "BODY" -> "仅正文"
    else -> if (article.content != null) "仅正文" else "未离线"
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongMethod", "CyclomaticComplexMethod", "CognitiveComplexMethod") // Compose page and conditional actions.
private fun SubscriptionArticles(vm: SubscriptionsViewModel, filter: String, setFilter: (String) -> Unit) {
    val articles by vm.articles.collectAsStateWithLifecycle()
    val sources by vm.sources.collectAsStateWithLifecycle()
    val source by vm.source.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val categories by vm.categories.collectAsStateWithLifecycle()
    val more by vm.more.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    var search by rememberSaveable { mutableStateOf("") }
    var images by rememberSaveable { mutableStateOf(true) }
    var selected by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var newest by rememberSaveable { mutableStateOf(false) }
    var sourceGroup by rememberSaveable { mutableStateOf<String?>(null) }
    var favoriteGroup by rememberSaveable { mutableStateOf<String?>(null) }
    var groupEditor by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(emptyList<SubscriptionArticle>()) }
    val selectedValues = articles.filter { it.id in selected }
    val groupArticles = if (source != null ||
        sourceGroup == null
    ) {
        articles
    } else {
        articles.filter { article ->
            sources.any {
                it.sourceUrl == article.sourceUrl &&
                    (if (sourceGroup.isNullOrBlank()) it.groups().isEmpty() else sourceGroup in it.groups())
            }
        }
    }
    val visible by produceState<List<SubscriptionArticle>>(
        emptyList(),
        groupArticles,
        filter,
        search,
        favoriteGroup,
        newest,
    ) {
        if (search.isNotBlank()) kotlinx.coroutines.delay(150)
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            filterSubscriptionArticles(groupArticles, filter, search, favoriteGroup, newest)
        }
    }
    val queryStates = rememberSaveableStateHolder()
    val sourceModel = sources.find { it.sourceUrl == source }
    val canSearch = sourceModel?.rawJson?.let {
        com.google.gson.JsonParser.parseString(it).asJsonObject.get("searchUrl")?.takeIf {
            it.isJsonPrimitive
        }?.asString?.isNotBlank()
    } == true
    Column(Modifier.fillMaxSize().testTag("subscription-article-list")) {
        ShenSearchField(search, { search = it }, "搜索已保存文章", Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        FlowRow(Modifier.padding(horizontal = 8.dp)) {
            SubMenu(
                listOf(
                    "全部来源" to {
                        sourceGroup = null
                        vm.select(null)
                    },
                ) + sources.flatMap { it.groups().ifEmpty { listOf("") } }.distinct().map { group ->
                    ("分组：" + group.ifBlank { "未分组" }) to {
                        sourceGroup = group
                        vm.select(null)
                    }
                } + sources.map {
                    it.sourceName to {
                        sourceGroup = null
                        vm.select(it.sourceUrl)
                    }
                },
                sourceModel?.sourceName ?: sourceGroup?.let { "分组：$it" } ?: "全部来源",
            )
            SubMenu(
                listOf(
                    "全部",
                    "未读",
                    "收藏",
                    "离线",
                    "历史",
                ).map {
                    it to {
                        selected = emptyList()
                        setFilter(it)
                    }
                },
                filter,
            )
            val displayActions = listOf(
                (if (images) "纯文字列表" else "图文列表") to { images = !images },
                (if (newest) "按来源顺序" else "按发布时间") to { newest = !newest },
                "全部标为已读" to { vm.batchArticles(visible, "read") },
            )
            val favoriteActions = if (filter == "收藏") {
                listOf(
                    "全部收藏分组" to {
                        favoriteGroup = null
                    },
                ) + articles.filter {
                    it.starred
                }.map {
                    it.favoriteGroup
                }.distinct().map { name ->
                    (name.ifBlank { "未分组" }) to { favoriteGroup = name }
                }
            } else {
                emptyList()
            }
            SubMenu(
                displayActions + favoriteActions +
                    (
                        sourceModel?.let { model ->
                            articleStyles.mapIndexed { index, name ->
                                name to { vm.save(model.copy(articleStyle = index)) }
                            }
                        } ?: emptyList()
                        ),
                "显示",
            )
        }
        if (sourceModel != null && (categories.isNotEmpty() || canSearch)) {
            FlowRow(Modifier.padding(horizontal = 8.dp)) {
                if (categories.isNotEmpty()) {
                    SubMenu(
                        listOf("默认分类" to { vm.chooseCategory(null) }) + categories.map {
                            it.name to { vm.chooseCategory(it.url) }
                        },
                        categories.find { it.url == query.categoryUrl }?.name ?: "分类",
                    )
                }
                if (canSearch) {
                    TextButton(onClick = {
                        vm.search(search)
                        search = ""
                    }, enabled = !busy) { Text("搜索此来源") }
                }
            }
        }
        queryStates.SaveableStateProvider(listOf(source, query.categoryUrl, query.keyword, filter).joinToString("|")) {
            PullToRefreshBox(isRefreshing = busy, onRefresh = { vm.refresh() }, modifier = Modifier.weight(1f)) {
                SubscriptionArticleLayouts(
                    visible, sources, selected, sourceModel?.articleStyle ?: 0, images,
                    more, busy, error != null,
                    open = { vm.open(it, filter == "离线") },
                    select = { selected = toggle(selected, it) }, next = { vm.refresh(true) },
                )
            }
        }
        if (selected.isNotEmpty()) {
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                TextButton(onClick = { selected = emptyList() }) { Text("取消 ${selected.size}") }
                TextButton(onClick = { selected = visible.map { it.id } }) { Text("全选") }
                SubMenu(
                    listOf(
                        "标为已读" to { vm.batchArticles(selectedValues, "read") },
                        "标为未读" to { vm.batchArticles(selectedValues, "unread") },
                        "收藏" to { vm.batchArticles(selectedValues, "star") },
                        "取消收藏" to { vm.batchArticles(selectedValues, "unstar") },
                        "收藏分组" to { groupEditor = true },
                        "离线正文" to { vm.batchArticles(selectedValues, "body") },
                        "离线正文和图片" to { vm.batchArticles(selectedValues, "images") },
                        "保存全部静态资源" to { vm.batchArticles(selectedValues, "full") },
                        "彻底删除文章" to { deleting = selectedValues },
                        "移除离线内容" to { vm.batchArticles(selectedValues, "clear") },
                        "清除阅读记录" to { vm.batchArticles(selectedValues, "history") },
                    ),
                    "操作",
                )
            }
        }
    }
    if (deleting.isNotEmpty()) {
        ShenDialog(
            onDismissRequest = { deleting = emptyList() },
            title = { Text("彻底删除 ${deleting.size} 篇文章？") },
            text = { Text("正文、离线资源、收藏和阅读状态将删除。删除记录会参与同步，刷新不会重新加入这些文章。") },
            confirmButton = {
                TextButton(onClick = {
                    vm.batchArticles(deleting, "delete")
                    deleting = emptyList()
                    selected =
                        emptyList()
                }) { Text("彻底删除") }
            },
            dismissButton = { TextButton(onClick = { deleting = emptyList() }) { Text("取消") } },
        )
    }
    if (groupEditor) {
        SubscriptionTextDialog("收藏分组", "分组名称", "", { groupEditor = false }) {
            vm.batchArticles(selectedValues, "group", it)
            groupEditor = false
        }
    }
}

internal fun toggle(values: List<String>, id: String): List<String> = if (id in values) values - id else values + id

@Composable
private fun SubscriptionReader(
    article: SubscriptionArticle,
    sources: List<ContentSource>,
    vm: SubscriptionsViewModel,
    onLogin: (String) -> Unit,
    modifier: Modifier,
    readerTools: @Composable (SubscriptionArticle) -> Unit,
    onAppearance: () -> Unit,
) {
    val context = LocalContext.current
    Column(modifier.fillMaxHeight()) {
        FlowRow(Modifier.padding(horizontal = 8.dp)) {
            TextButton(onClick = { vm.star(article) }) { Text(if (article.starred) "取消收藏" else "收藏") }
            readerTools(article)
            SubMenu(
                listOf(
                    "刷新正文" to { vm.open(article, refresh = true) },
                    "显示设置" to onAppearance,
                    "离线正文和图片" to { vm.batchArticles(listOf(article), "images") },
                    "保存全部静态资源" to { vm.batchArticles(listOf(article), "full") },
                    "分享" to {
                        context.startActivity(
                            android.content.Intent.createChooser(
                                android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(
                                        android.content.Intent.EXTRA_TEXT,
                                        "${article.title}\n${article.url}",
                                    )
                                },
                                "分享文章",
                            ),
                        )
                    },
                    "浏览器打开" to {
                        context.startActivity(
                            android.content.Intent(
                                android.content.Intent.ACTION_VIEW,
                                android.net.Uri.parse(article.url),
                            ),
                        )
                    },

                    "登录" to { onLogin(article.sourceUrl) },
                    "返回列表" to vm::closeArticle,
                ),
            )
        }
        Text(offlineLabel(article), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelSmall)
        SubscriptionArticleView(article, sources.find { it.sourceUrl == article.sourceUrl }, Modifier.weight(1f))
    }
}

@Composable
private fun SubscriptionFollows(vm: SubscriptionsViewModel) {
    val follows by vm.follows.collectAsStateWithLifecycle()
    val shelf by vm.shelf.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf(false) }
    var existing by rememberSaveable { mutableStateOf(false) }
    Column {
        FlowRow {
            TextButton(onClick = { adding = true }) { Text("添加追更") }
            TextButton(onClick = vm::checkNow) { Text("立即检查") }
        }
        ShenLazyColumn {
            items(follows, key = { it.bookId }) { value ->
                Column(Modifier.padding(16.dp)) {
                    Text(value.name)
                    value.error?.let { Text(it) }
                    SubMenu(
                        listOf(
                            (if (value.enabled) "暂停追更" else "恢复追更") to {
                                vm.save(value.copy(enabled = !value.enabled))
                            },
                            (if (value.wifiOnly) "允许计费网络" else "仅非计费网络") to {
                                vm.save(value.copy(wifiOnly = !value.wifiOnly))
                            },

                            "取消追更" to { vm.remove(value) },
                        ),
                    )
                }
            }
        }
    }
    if (adding) {
        ShenDialog(onDismissRequest = { adding = false }, title = { Text("选择追更图书") }, text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        existing,
                        {
                            existing = it
                        },
                    )
                    Text("同时下载已有章节")
                }
                ShenLazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(
                        shelf,
                        key = {
                            it.id.value
                        },
                    ) { book ->
                        TextButton(onClick = {
                            vm.follow(
                                book.id.value,
                                existing,
                            )
                            adding = false
                        }) {
                            Text(book.name)
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { adding = false }) { Text("关闭") } })
    }
}

@Composable
internal fun SubscriptionArticleRow(
    value: SubscriptionArticle,
    sourceName: String?,
    selected: Boolean?,
    images: Boolean,
    onClick: () -> Unit,
    onSelect: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onSelect)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selected != null) Checkbox(selected, { onSelect() })
        Column(Modifier.weight(1f)) {
            Text(
                (if (value.starred) "★ " else "") + value.title,
                style = if (value.read) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.titleMedium,
            )
            if (value.description.isNotBlank()) {
                Text(
                    value.description,
                    maxLines = 2,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(
                listOfNotNull(sourceName, value.pubDate, offlineLabel(value).takeUnless { it == "未离线" })
                    .filter(String::isNotBlank)
                    .joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
            )
        }
        if (images && !value.image.isNullOrBlank()) {
            coil3.compose.AsyncImage(
                model = BookImageRequest(requireNotNull(value.image), value.sourceUrl),
                contentDescription = null,
                modifier = Modifier.padding(start = 12.dp).size(64.dp),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            )
        }
    }
}

internal fun filterSubscriptionArticles(
    articles: List<SubscriptionArticle>,
    filter: String,
    search: String,
    group: String?,
    newest: Boolean,
): List<SubscriptionArticle> {
    val matching = articles.filter { article ->
        val matchesSearch =
            search.isBlank() || article.title.contains(search, true) || article.description.contains(search, true) ||
                article.content?.contains(search, true) == true
        val matchesGroup = group == null || filter != "收藏" || article.favoriteGroup == group
        val matchesState = when (filter) {
            "未读" -> !article.read
            "收藏" -> article.starred
            "离线" -> !article.content.isNullOrBlank()
            "历史" -> article.lastReadAt > 0
            else -> true
        }
        matchesSearch && matchesGroup && matchesState
    }
    return when {
        filter == "历史" -> matching.sortedByDescending { it.lastReadAt }
        newest -> matching.sortedByDescending(::publicationTime)
        else -> matching
    }
}

private fun publicationTime(article: SubscriptionArticle): Long {
    val value = article.pubDate ?: return article.discoveredAt
    return runCatching { java.time.OffsetDateTime.parse(value).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching {
            java.time.ZonedDateTime.parse(
                value,
                java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME,
            ).toInstant().toEpochMilli()
        }.getOrDefault(article.discoveredAt)
}
