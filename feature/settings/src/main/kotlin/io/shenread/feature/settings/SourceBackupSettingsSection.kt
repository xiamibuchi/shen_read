package io.shenread.feature.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.ui.component.SourceBackupRestoreDialog
import java.text.DateFormat
import java.util.Date

@Composable
internal fun SourceBackupSettingsSection(vm: SourceBackupViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    var exporting by rememberSaveable { mutableStateOf<String?>(null) }
    var localLimit by remember { mutableIntStateOf(PAGE_SIZE) }
    var remoteLimit by remember { mutableIntStateOf(PAGE_SIZE) }
    val output = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val id = exporting
        exporting = null
        if (id != null && uri != null) vm.export(id, uri.toString())
    }
    val input = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.prepare(uri.toString())
    }
    LaunchedEffect(vm) {
        vm.exportRequests.collect { id ->
            exporting = id
            output.launch("书源备份-$id.lgsb")
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }
    SettingsBlock("书源备份与恢复", "独立保存全部书源的规则、分组和启停状态，包含停用书源。") {
        Text(
            "不包含登录状态与 Cookie。自定义书源可能含凭据，请留意备份存放位置。",
            style = MaterialTheme.typography.bodySmall,
        )
        SettingsAction(
            "备份书源到本地文件",
            vm::createLocal,
            !state.busy,
            true,
            Modifier.testTag("source-backup-local"),
        )
        SettingsAction(
            "从书源备份文件恢复",
            { input.launch(arrayOf("*/*")) },
            !state.busy,
            modifier = Modifier.testTag("source-backup-restore"),
        )
        io.shenread.core.designsystem.component.StableLinearProgress(state.busy)
        if (state.message.isNotBlank()) Text(state.message)
    }
    SourceBackupRemoteSection(state, vm, remoteLimit) { remoteLimit += PAGE_SIZE }
    SourceBackupLocalSection(state, vm, localLimit) { localLimit += PAGE_SIZE }
    state.preview?.let { preview ->
        SourceBackupRestoreDialog(preview, state.busy, state.message, vm::restore, vm::dismiss)
    }
}

@Composable
private fun SourceBackupRemoteSection(
    state: SourceBackupUiState,
    vm: SourceBackupViewModel,
    limit: Int,
    more: () -> Unit,
) {
    val destination = state.destination
    SettingsBlock("云盘书源备份", "共用云盘连接：${destination?.label ?: "正在读取…"}") {
        Text(
            when {
                destination == null -> "正在读取云盘连接…"
                !destination.available -> "请先在阅读同步中保存 WebDAV 配置或连接云盘。"
                else -> "已连接云盘，可备份书源。"
            },
        )
        SettingsAction(
            "备份书源到云盘",
            { destination?.let { vm.createRemote(it.space) } },
            !state.busy && destination?.available == true,
            true,
        )
        SettingsAction(
            "刷新云端书源备份",
            { destination?.let { vm.refreshRemote(it.space) } },
            !state.busy && destination?.available == true,
        )
        state.remote.take(limit).forEach { file ->
            HorizontalDivider()
            Text(date(file.createdAt) + " · " + file.name.substringAfterLast('_').take(HASH_LABEL_LENGTH))
            SettingsAction("下载预览并恢复", { vm.prepareRemote(file) }, !state.busy)
        }
        if (state.remote.size > limit) SettingsAction("更多云端备份", more)
    }
}

@Composable
private fun SourceBackupLocalSection(
    state: SourceBackupUiState,
    vm: SourceBackupViewModel,
    limit: Int,
    more: () -> Unit,
) {
    SettingsBlock("本机书源副本", "副本保留在应用内。另存到文件或云盘后可跨设备使用；卸载会清除应用内副本。", dividerAfter = false) {
        if (state.history.isEmpty()) Text("暂无本机副本")
        state.history.take(limit).forEach { file ->
            HorizontalDivider()
            Text(
                date(file.createdAt) + " · ${file.count} 个书源" + if (file.safety) " · 恢复前安全副本" else "",
                style = MaterialTheme.typography.titleSmall,
            )
            SettingsAction("预览并恢复", { vm.prepareLocal(file.id) }, !state.busy)
            SettingsAction("另存到文件", { vm.requestExport(file.id) }, !state.busy)
            state.destination?.takeIf { it.available }?.let { destination ->
                SettingsAction("上传到云盘", { vm.uploadExisting(file.id, destination.space) }, !state.busy)
            }
        }
        if (state.history.size > limit) SettingsAction("更多本机副本", more)
    }
}
private fun date(time: Long): String = DateFormat.getDateTimeInstance().format(Date(time))
private const val PAGE_SIZE = 10
private const val HASH_LABEL_LENGTH = 8
