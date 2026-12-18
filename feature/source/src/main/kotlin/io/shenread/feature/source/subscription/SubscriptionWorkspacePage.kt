package io.shenread.feature.source.subscription

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenLinearProgress
import io.shenread.core.designsystem.component.ShenPageTopBar
import io.shenread.core.designsystem.component.Switch
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.ui.component.ShenLazyColumn

private const val BYTES_PER_KIB = 1024
private const val BACKUP_ID_PREVIEW = 8

@Composable
internal fun SubscriptionWorkspacePage(
    vm: SubscriptionsViewModel,
    page: String,
    close: () -> Unit,
    syncSettings: () -> Unit,
) {
    BackHandler(onBack = close)
    val message by vm.error.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    Scaffold(topBar = { ShenPageTopBar(page, close) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
            Box(Modifier.fillMaxWidth().height(4.dp)) { if (busy) ShenLinearProgress(Modifier.fillMaxWidth()) }
            message?.let {
                Text(it, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = vm::clearMessage) { Text("关闭提示") }
            }
            when (page) {
                "离线任务" -> OfflineTasksPage(vm)
                "收藏分组管理" -> FavoriteGroupsPage(vm)
                "文章清理" -> ArticleCleanupPage(vm)
                "备份与同步" -> SubscriptionBackupPage(vm, syncSettings)
            }
        }
    }
}

@Composable
private fun OfflineTasksPage(vm: SubscriptionsViewModel) {
    val tasks by vm.offlineTasks.collectAsStateWithLifecycle()
    TextButton(onClick = vm::retryOffline) { Text("重试全部失败项") }
    Text("暂停会保留已完成资源及续传检查点；服务器不支持续传时重新下载当前资源。", style = MaterialTheme.typography.bodySmall)
    ShenLazyColumn {
        if (tasks.isEmpty()) item { Text("暂无离线任务", Modifier.padding(vertical = 24.dp)) }
        items(tasks, key = { it.articleId }) { task ->
            Column(
                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(task.title, style = MaterialTheme.typography.titleMedium)
                val label = when (task.state) {
                    "WAITING" -> "等待下载"
                    "RUNNING" -> "正在下载"
                    "PAUSED" -> "已暂停"
                    "FAILED" -> "失败"
                    else -> "已完成"
                }
                Text("$label · ${task.completed}/${task.total} 项 · ${task.bytes / BYTES_PER_KIB} KiB")
                if (task.total >
                    0
                ) {
                    ShenLinearProgress(progress = {
                        task.completed.toFloat() / task.total
                    }, modifier = Modifier.fillMaxWidth())
                }
                task.message?.let { Text(it, maxLines = 3, style = MaterialTheme.typography.bodySmall) }
                if (task.state in
                    listOf("WAITING", "RUNNING")
                ) {
                    TextButton(onClick = { vm.pauseOffline(task.articleId) }) { Text("暂停") }
                }
                if (task.state in
                    listOf("PAUSED", "FAILED")
                ) {
                    TextButton(onClick = { vm.resumeOffline(task.articleId) }) { Text("继续／重试") }
                }
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun FavoriteGroupsPage(vm: SubscriptionsViewModel) {
    val groups by vm.favoriteGroups.collectAsStateWithLifecycle()
    val articles by vm.allArticles.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<String?>(null) }
    var merging by remember { mutableStateOf<String?>(null) }
    TextButton(onClick = { adding = true }) { Text("新建分组") }
    ShenLazyColumn {
        items(groups, key = { it }) { group ->
            Column(Modifier.fillMaxWidth().padding(vertical = 12.dp).testTag("subscription-favorite-group:$group")) {
                Text("$group · ${articles.count { it.starred && it.favoriteGroup == group }} 篇收藏")
                FlowRow {
                    TextButton(onClick = { editing = group }) { Text("重命名") }
                    TextButton(onClick = { merging = group }) { Text("合并到") }
                    TextButton(onClick = { deleting = group }) { Text("删除分组") }
                }
            }
            HorizontalDivider()
        }
    }
    if (adding ||
        editing != null
    ) {
        SubscriptionTextDialog(
            if (adding) "新建收藏分组" else "重命名收藏分组",
            "分组名称",
            editing.orEmpty(),
            {
                adding = false
                editing = null
            },
        ) { name ->
            if (name.isNotBlank()) vm.favoriteGroup(editing, name.trim())
            adding = false
            editing = null
        }
    }
    merging?.let { from ->
        ShenDialog(onDismissRequest = { merging = null }, title = { Text("将 $from 合并到") }, text = {
            ShenLazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(groups.filter { it != from }, key = { it }) { to ->
                    TextButton(onClick = {
                        vm.favoriteGroup(from, to)
                        merging = null
                    }) { Text(to) }
                }
                if (groups.size < 2) item { Text("请先新建目标分组") }
            }
        }, confirmButton = { TextButton(onClick = { merging = null }) { Text("取消") } })
    }
    deleting?.let { group ->
        ShenDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除分组 $group？") },
            text = { Text("分组中的收藏将移入未分组，保留文章与收藏。") },
            confirmButton = {
                TextButton(onClick = {
                    vm.favoriteGroup(group, null)
                    deleting = null
                }) { Text("删除分组") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun ArticleCleanupPage(vm: SubscriptionsViewModel) {
    val sources by vm.sources.collectAsStateWithLifecycle()
    val articles by vm.allArticles.collectAsStateWithLifecycle()
    var includeStarred by rememberSaveable { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    val orphans = articles.filter { article -> sources.none { it.sourceUrl == article.sourceUrl } }
    val count = orphans.count { includeStarred || !it.starred }
    Text("已删除订阅源遗留 ${orphans.size} 篇文章，其中 ${orphans.count { it.starred }} 篇收藏。")
    Row {
        Checkbox(includeStarred, { includeStarred = it })
        Text("同时删除遗留收藏")
    }
    TextButton(onClick = { confirming = true }, enabled = count > 0) { Text("清理 $count 篇遗留文章") }
    Text("删除正文、离线资源与阅读状态。文章列表也支持多选后彻底删除。", style = MaterialTheme.typography.bodySmall)
    if (confirming) {
        ShenDialog(
            onDismissRequest = { confirming = false },
            title = { Text("彻底清理 $count 篇遗留文章？") },
            text = { Text("此操作会同步删除记录，请先保存需要的完整备份。") },
            confirmButton = {
                TextButton(onClick = {
                    vm.cleanOrphans(includeStarred)
                    confirming = false
                }) { Text("彻底清理") }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun SubscriptionBackupPage(vm: SubscriptionsViewModel, syncSettings: () -> Unit) {
    val file by vm.backupFile.collectAsStateWithLifecycle()
    val preview by vm.restorePreview.collectAsStateWithLifecycle()
    val history by vm.backupHistory.collectAsStateWithLifecycle()
    val sync by vm.syncStatus.collectAsStateWithLifecycle()
    val destination by vm.syncDestination.collectAsStateWithLifecycle()
    var replace by rememberSaveable { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) vm.selectBackup(null) else file?.let { vm.exportBackup(it, uri.toString()) }
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.prepareBackup(it.toString()) }
    }
    LaunchedEffect(Unit) { vm.loadBackupStatus() }
    LaunchedEffect(file) { file?.let { save.launch("ShenRead-subscriptions-$it.srsb") } }
    ShenLazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("完整备份", style = MaterialTheme.typography.titleMedium) }
        item { Text("包含规则、收藏分组、已读、历史、阅读位置和已保存离线资源。不会下载缺少的资源。") }
        item {
            FlowRow {
                TextButton(onClick = vm::createBackup) { Text("创建并导出完整备份") }
                TextButton(onClick = {
                    restore.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                }) { Text("恢复备份") }
            }
        }
        items(history, key = {
            it
        }) { id -> TextButton(onClick = { vm.selectBackup(id) }) { Text("导出本地副本 ${id.take(BACKUP_ID_PREVIEW)}") } }
        item { HorizontalDivider() }
        item { Text("跨设备同步", style = MaterialTheme.typography.titleMedium) }
        item { Text(destination) }
        item { TextButton(onClick = syncSettings) { Text("配置同步账号") } }
        item {
            Row {
                Switch(sync.enabled, { vm.configureSync(it) })
                Text("自动同步订阅与文章状态")
            }
        }
        item {
            Text(
                "同步规则、收藏、已读、历史、阅读位置及删除记录；离线资源通过完整备份传递。并发编辑按字段逻辑版本合并，接收进度不跳动当前文章。",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        item { TextButton(onClick = vm::syncNow) { Text("立即同步") } }
        sync.message?.let { message -> item { Text(message, style = MaterialTheme.typography.bodySmall) } }
    }
    preview?.let { value ->
        ShenDialog(
            onDismissRequest = vm::dismissRestore,
            title = { Text("恢复订阅备份") },
            text = {
                Column {
                    Text("${value.sources} 个源、${value.articles} 篇文章、${value.resources} 项资源。")
                    Text("默认补齐缺少的数据，保留本机已有文章状态。恢复前自动保存完整安全副本。")
                    Row {
                        Checkbox(replace, { replace = it })
                        Text("覆盖同名源与已有文章状态")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { vm.restoreBackup(replace) }) { Text("恢复") } },
            dismissButton = { TextButton(onClick = vm::dismissRestore) { Text("取消") } },
        )
    }
}
