package io.shenread.feature.source.subscription

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.shenread.core.data.source.ContentSourceCodec
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenLinearProgress
import io.shenread.core.designsystem.component.ShenPageTopBar
import io.shenread.core.designsystem.component.Switch
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.editor.CodeEditorField
import io.shenread.core.editor.EditorLanguage
import io.shenread.core.model.source.ContentSource
import io.shenread.core.ui.component.ShenLazyColumn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val cacheLimits = listOf(0, 128, 256, 512)
private val updateIntervals = listOf(0, 1, 3, 6, 12, 24)

@Composable
@Suppress("LongMethod", "CyclomaticComplexMethod", "CognitiveComplexMethod") // Compose page and conditional actions.
internal fun SubscriptionRuleEditor(original: ContentSource?, vm: SubscriptionsViewModel, close: () -> Unit) {
    val pretty = remember { GsonBuilder().setPrettyPrinting().create() }
    var draft by rememberSaveable(original?.sourceUrl) {
        mutableStateOf(
            pretty.toJson(
                original?.let { ContentSourceCodec.encode(it) } ?: JsonObject().apply {
                    addProperty("sourceName", "")
                    addProperty("sourceUrl", "")
                    addProperty("cacheFirst", false)
                },
            ),
        )
    }
    var jsonMode by rememberSaveable { mutableStateOf(false) }
    var debugging by rememberSaveable { mutableStateOf(false) }
    var keyword by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("") }
    var articleUrl by rememberSaveable { mutableStateOf("") }
    var showPreview by rememberSaveable { mutableStateOf(false) }
    val debugPreview by vm.debugPreview.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf("1") }
    var discard by remember { mutableStateOf(false) }
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val debug by vm.debug.collectAsStateWithLifecycle()
    val node = remember(draft) { runCatching { JsonParser.parseString(draft).asJsonObject }.getOrNull() }
    val back = { if (debugging) debugging = false else discard = true }
    BackHandler { back() }
    Scaffold(topBar = {
        ShenPageTopBar(if (debugging) "调试订阅源" else "编辑订阅源", back) {
            TextButton(onClick = { vm.saveDraft(draft, original, close) }, enabled = !busy) { Text("保存") }
            SubMenu(
                listOf(
                    "表单／JSON" to { jsonMode = !jsonMode },
                    "调试" to {
                        debugging = true
                        vm.clearDebug()
                    },
                    "另存为新源" to { vm.saveDraft(draft, null, close) },
                    "取消执行" to vm::cancel,
                ),
            )
        }
    }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Box(Modifier.fillMaxWidth().height(4.dp)) {
                if (busy) ShenLinearProgress(Modifier.fillMaxWidth())
            }
            if (debugging) {
                FilledTextField(keyword, { keyword = it }, hint = "搜索关键词，可留空", modifier = Modifier.fillMaxWidth())
                FilledTextField(page, {
                    page = it.filter(Char::isDigit)
                }, hint = "页码", modifier = Modifier.fillMaxWidth())
                FilledTextField(category, { category = it }, hint = "分类地址，可留空", modifier = Modifier.fillMaxWidth())
                FilledTextField(articleUrl, {
                    articleUrl = it
                }, hint = "正文测试地址，留空使用第一篇", modifier = Modifier.fillMaxWidth())
                FlowRow {
                    listOf("分类", "列表", "下一页", "正文").forEach { mode ->
                        TextButton(onClick = {
                            vm.debugDraft(draft, keyword, page.toIntOrNull() ?: 1, mode, category, articleUrl)
                        }, enabled = !busy) { Text("测试$mode") }
                    }
                }
                Text("使用当前草稿执行，不保存文章或阅读状态。请求和脚本可能更新登录会话。", style = MaterialTheme.typography.bodySmall)
                if (debugPreview?.article != null) {
                    TextButton(onClick = { showPreview = !showPreview }) { Text(if (showPreview) "查看结果" else "正文预览") }
                    if (showPreview) SubscriptionDebugPreview(requireNotNull(debugPreview), vm)
                }
                debug.lineSequence().firstOrNull { it.startsWith("保留 ") }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
                CodeEditorField(debug, {}, "调试结果", readOnly = true)
            } else if (jsonMode || node == null) {
                CodeEditorField(draft, {
                    draft = it
                }, label = "完整订阅源 JSON", language = EditorLanguage.JSON, completions = subscriptionCompletions)
                if (node == null) Text("JSON 格式无效，请修正后保存或切换表单。", color = MaterialTheme.colorScheme.error)
            } else {
                val layout = node.get("articleStyle")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0
                SubMenu(
                    articleStyles.mapIndexed { index, name ->
                        name to {
                            draft = pretty.toJson(node.deepCopy().apply { addProperty("articleStyle", index) })
                        }
                    },
                    "文章布局：" + articleStyles.getOrElse(layout) { articleStyles.first() },
                )
                val sections = listOf(
                    "基本信息" to
                        listOf(
                            "sourceName" to "名称",
                            "sourceUrl" to "源地址（唯一标识）",
                            "sourceIcon" to "图标地址",
                            "sourceGroup" to "分组（多个用逗号分隔）",
                            "sourceComment" to "说明",
                        ),
                    "列表和搜索" to
                        listOf(
                            "sortUrl" to "分类／列表地址", "searchUrl" to "搜索地址", "ruleArticles" to "文章列表规则",
                            "ruleTitle" to "标题规则", "ruleLink" to "链接规则", "ruleDescription" to "摘要规则",
                            "ruleImage" to "图片规则", "rulePubDate" to "日期规则", "ruleNextPage" to "下一页规则，支持 PAGE",
                        ),
                    "正文" to listOf("ruleContent" to "正文规则", "ruleNextContentUrl" to "正文下一页（神羊扩展）", "style" to "正文 CSS"),
                    "请求和登录" to
                        listOf(
                            "header" to "请求头",
                            "loginUrl" to "登录地址／脚本",
                            "loginUi" to "原生登录表单",
                            "loginCheckJs" to "登录检测脚本",
                            "concurrentRate" to "请求间隔",
                        ),
                    "高级脚本" to
                        listOf(
                            "jsLib" to "公共脚本库", "startHtml" to "启动 HTML", "startStyle" to "启动样式", "startJs" to "启动脚本",
                            "preloadJs" to "预加载脚本", "injectJs" to "页面注入脚本", "shouldOverrideUrlLoading" to "链接跳转脚本",
                            "contentWhitelist" to "链接白名单", "contentBlacklist" to "链接黑名单",
                        ),
                )
                sections.forEachIndexed { index, (title, fields) ->
                    if (index > 0) HorizontalDivider()
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    fields.forEach { (key, hint) ->
                        val value = node.get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                        val change = { text: String ->
                            draft =
                                pretty.toJson(node.deepCopy().apply { addProperty(key, text) })
                        }
                        if (key in
                            setOf(
                                "sourceName",
                                "sourceUrl",
                                "sourceIcon",
                                "sourceGroup",
                                "sourceComment",
                                "concurrentRate",
                            )
                        ) {
                            FilledTextField(value, change, hint = hint, modifier = Modifier.fillMaxWidth())
                        } else {
                            CodeEditorField(
                                value,
                                change,
                                hint,
                                language = subscriptionLanguage(key),
                                completions = subscriptionFieldCompletions(key),
                            )
                        }
                    }
                }
                listOf(
                    "singleUrl" to "单页网页",
                    "cacheFirst" to "优先使用缓存正文",
                    "enableJs" to "允许页面脚本",
                    "loadWithBaseUrl" to "以文章地址解析相对资源",
                    "enabledCookieJar" to "启用 Cookie",
                ).forEach { (key, label) ->
                    val checked =
                        node.get(key)?.takeIf { it.isJsonPrimitive }?.asBoolean
                            ?: (key in listOf("enableJs", "loadWithBaseUrl", "enabledCookieJar"))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, Modifier.weight(1f))
                        Switch(checked, {
                            draft =
                                pretty.toJson(node.deepCopy().apply { addProperty(key, it) })
                        })
                    }
                }
            }
        }
    }
    if (discard) {
        ShenDialog(
            onDismissRequest = { discard = false },
            title = { Text("放弃编辑？") },
            text = { Text("未保存的修改将丢失。") },
            confirmButton = { TextButton(onClick = close) { Text("放弃") } },
            dismissButton = {
                TextButton(onClick = {
                    discard =
                        false
                }) { Text("继续编辑") }
            },
        )
    }
}

@Composable
@Suppress("LongMethod", "CyclomaticComplexMethod", "CognitiveComplexMethod") // Compose page and conditional actions.
internal fun SubscriptionImport(vm: SubscriptionsViewModel, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf("") }
    var fileError by remember { mutableStateOf<String?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val preview by vm.preview.collectAsStateWithLifecycle()
    val issues by vm.importIssues.collectAsStateWithLifecycle()
    val sample by vm.importSample.collectAsStateWithLifecycle()
    val sources by vm.sources.collectAsStateWithLifecycle()
    var selected by remember(preview) { mutableStateOf(preview.map { it.sourceUrl }) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            val output = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                require(output.size() + count <= 8 * 1024 * 1024) { "文件超过 8 MiB" }
                                output.write(buffer, 0, count)
                            }
                            output.toString("UTF-8")
                        } ?: error("无法读取文件")
                    }
                }.onSuccess {
                    text = it
                    fileError = null
                }.onFailure { fileError = it.message }
            }
        }
    }
    BackHandler {
        vm.dismissPreview()
        close()
    }
    if (creating) {
        SubscriptionRuleEditor(null, vm, close)
        return
    }
    Scaffold(topBar = {
        ShenPageTopBar("添加订阅源", {
            vm.dismissPreview()
            close()
        })
    }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            (fileError ?: error)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (issues.isNotEmpty()) {
                Text(
                    "${issues.size} 项无效，未选入导入列表。\n${issues.take(3).joinToString("\n")}",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (sample.isNotEmpty()) {
                Text(
                    "文章预览\n${sample.joinToString("\n")}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (preview.isEmpty()) {
                CodeEditorField(
                    text,
                    {
                        text = it
                    },
                    label = "RSS／Atom／网页地址、规则地址或 JSON",
                )
                FlowRow {
                    TextButton(onClick = {
                        vm.prepareImport(text)
                    }, enabled = !busy && text.isNotBlank()) { Text("识别并预览") }
                    TextButton(onClick = {
                        pick.launch(arrayOf("application/json", "text/*", "application/octet-stream"))
                    }) { Text("从文件导入") }
                    TextButton(onClick = { creating = true }) { Text("新建自定义规则") }
                }
                Text("规则地址本次导入后保存在本地；文章更新按源设置执行。", style = MaterialTheme.typography.bodySmall)
            } else {
                Text("选择要导入的订阅源。已有源保留本地分组、排序和更新设置。")
                ShenLazyColumn(Modifier.weight(1f)) {
                    items(preview, key = { it.sourceUrl }) { source ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(source.sourceUrl in selected, { selected = toggle(selected, source.sourceUrl) })
                            Column {
                                Text(source.sourceName)
                                val existing = sources.any { it.sourceUrl == source.sourceUrl }
                                val single =
                                    JsonParser.parseString(source.rawJson).asJsonObject.get("singleUrl")?.takeIf {
                                        it.isJsonPrimitive
                                    }?.asBoolean ==
                                        true
                                Text(
                                    if (existing) {
                                        "已有：更新规则"
                                    } else if (single) {
                                        "新增：单页网页"
                                    } else {
                                        "新增：RSS／Atom 或规则列表"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Text(source.sourceUrl, style = MaterialTheme.typography.labelSmall, maxLines = 2)
                            }
                        }
                    }
                }
                FlowRow {
                    TextButton(
                        onClick = {
                            vm.confirmImport(preview.filter { it.sourceUrl in selected }, close)
                        },
                        enabled =
                            !busy && selected.isNotEmpty(),
                    ) { Text("导入 ${selected.size} 个") }
                    TextButton(onClick = vm::dismissPreview) { Text("返回修改") }
                }
            }
            if (busy) ShenLinearProgress(Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun SubscriptionUpdateSettings(source: ContentSource, vm: SubscriptionsViewModel, close: () -> Unit) {
    var value by remember(source.sourceUrl) { mutableStateOf(source) }
    val categories by vm.categories.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    LaunchedEffect(source.sourceUrl) { vm.loadCategories(source) }
    BackHandler(onBack = close)
    Scaffold(topBar = {
        ShenPageTopBar("更新设置", close) {
            TextButton(onClick = {
                vm.save(value)
                close()
            }, enabled = !busy) { Text("保存") }
        }
    }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(source.sourceName, style = MaterialTheme.typography.titleMedium)
            error?.let { Text(it) }
            SubscriptionToggle("启用订阅源", value.enabled) { value = value.copy(enabled = it) }
            SubscriptionToggle("自动更新", value.autoUpdate) { value = value.copy(autoUpdate = it) }
            SubscriptionToggle("仅非计费网络", value.wifiOnly) { value = value.copy(wifiOnly = it) }
            SubMenu(
                updateIntervals.map { hours ->
                    "约每 $hours 小时" to
                        { value = value.copy(intervalHours = hours) }
                },
                if (value.intervalHours == 0) "检查间隔：跟随全局" else "检查间隔：${value.intervalHours} 小时",
            )
            Text("后台检查受系统调度影响；关闭自动更新后仍可手动刷新。", style = MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            Text("更新范围", style = MaterialTheme.typography.titleMedium)
            Text(if (value.updateCategories.isEmpty()) "默认列表" else "选中的分类")
            categories.forEach { category ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(category.url in value.updateCategories, {
                        value =
                            value.copy(updateCategories = toggle(value.updateCategories, category.url))
                    })
                    Text(category.name)
                }
            }
            HorizontalDivider()
            SubMenu(
                listOf(
                    "NONE" to "不自动下载",
                    "BODY" to "仅正文",
                    "IMAGES" to "正文和图片",
                    "FULL" to "全部静态资源",
                ).map { (key, label) ->
                    label to { value = value.copy(offlinePolicy = key) }
                },
                "离线：${when (value.offlinePolicy) {
                    "BODY" -> "仅正文"
                    "IMAGES" -> "正文和图片"
                    "FULL" -> "全部静态资源"
                    else -> "不自动下载"
                }}",
            )
            FilledTextField(value.downloadLimit.toString(), { input ->
                input.toIntOrNull()?.takeIf { it in 1..100 }?.let {
                    value =
                        value.copy(downloadLimit = it)
                }
            }, hint = "每次最多下载文章数（1–100）", modifier = Modifier.fillMaxWidth())
            Text("图片离线每篇最多 100 张、单张最多 8 MiB；脚本、视频和外部样式可能仍需联网。", style = MaterialTheme.typography.bodySmall)
            SubMenu(
                cacheLimits.map { limit ->
                    (if (limit == 0) "不自动清理" else "$limit MiB") to { value = value.copy(cacheLimitMiB = limit) }
                },
                if (value.cacheLimitMiB == 0) "缓存上限：不自动清理" else "缓存上限：${value.cacheLimitMiB} MiB",
            )
            Text("设置上限后，后台更新会清理超限的最早未收藏缓存，收藏记录和正文保留。", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SubscriptionDebugPreview(
    result: io.shenread.core.data.source.ContentDebugResult,
    vm: SubscriptionsViewModel,
) {
    val article = result.article ?: return
    var console by remember { mutableStateOf(false) }
    var view by remember { mutableStateOf<android.webkit.WebView?>(null) }
    TextButton(onClick = { console = !console }) { Text(if (console) "关闭网页控制台" else "网页控制台") }
    LaunchedEffect(console, view) { view?.let { vm.webViews.console(it, console) } }
    val css = subscriptionAppearance(result.source)
    key(article.content) {
        androidx.compose.ui.viewinterop.AndroidView(
            factory = {
                vm.webViews.create(it, article, result.source, appearanceCss = css).also { created ->
                    view =
                        created
                }
            },
            modifier = Modifier.fillMaxWidth().height(360.dp),
            onRelease = {
                it.stopLoading()
                it.destroy()
            },
        )
    }
}

@Composable
internal fun SubscriptionPreferencesPage(vm: SubscriptionsViewModel, close: () -> Unit) {
    val zoom by vm.readerZoom.collectAsStateWithLifecycle()
    val interval by vm.globalInterval.collectAsStateWithLifecycle()
    BackHandler(onBack = close)
    Scaffold(topBar = { ShenPageTopBar("订阅设置", close) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("阅读显示", style = MaterialTheme.typography.titleMedium)
            Text("正文字号：" + zoom + "%")
            FlowRow {
                TextButton(onClick = { vm.updatePreferences(zoom = zoom - 10) }) { Text("减小") }
                TextButton(onClick = { vm.updatePreferences(zoom = zoom + 10) }) { Text("增大") }
                TextButton(onClick = { vm.updatePreferences(zoom = 100) }) { Text("恢复默认") }
            }
            HorizontalDivider()
            Text("后台更新", style = MaterialTheme.typography.titleMedium)
            SubMenu(
                io.shenread.core.data.repository.ContentReadingPreferences.INTERVALS.map { hours ->
                    "约每 " + hours + " 小时" to { vm.updatePreferences(interval = hours) }
                },
                "默认检查间隔：" + interval + " 小时",
            )
            Text("仅影响选择「跟随全局」的订阅源，实际执行受系统调度影响。网络和离线策略在各源更新设置中调整。")
        }
    }
}

@Composable
private fun SubscriptionToggle(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked, change)
    }
}
