package io.shenread.feature.settings

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenPageTabs
import io.shenread.core.designsystem.component.ShenPageTabsStyle
import io.shenread.core.designsystem.component.ShenTab
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.lan.LanHostService
import io.shenread.core.lan.LanHostState
import io.shenread.core.lan.LanPairing
import io.shenread.core.ui.component.SettingsFormSwitch
import kotlinx.coroutines.delay

private const val SHORT_DEVICE_ID = 8
private val LAN_TAB_MIN_HEIGHT = 48.dp
private val LAN_TAB_SPACING = 20.dp
private val LAN_TAB_CONTENT_TOP = 0.dp
private val LAN_CONTENT_INSET = 4.dp
private val LAN_ROW_HEIGHT = 48.dp

internal enum class LanTab(val title: String, val hint: String) {
    SERVICE("服务与配对", "局域网服务、网页地址与新设备配对"),
    DEVICES("设备与接续", "已配对设备、设备互传与阅读接续"),
    TASKS("传输任务", "进行中与已完成的传输"),
}

@Composable
internal fun LanSettingsSection(vm: LanSettingsViewModel = hiltViewModel()) {
    val state by vm.status.collectAsStateWithLifecycle()
    val pairTarget by vm.pairTarget.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    var tab by rememberSaveable { mutableStateOf(LanTab.SERVICE) }
    LaunchedEffect(vm, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                vm.refresh().join()
                delay(1000)
            }
        }
    }
    ShenPageTabs(
        tabs = LanTab.entries.map { ShenTab(it.title) },
        position = tab.ordinal.toFloat(),
        onPageSelected = { index -> tab = LanTab.entries[index] },
        modifier = Modifier.fillMaxWidth(),
        style = ShenPageTabsStyle(
            titleStyle = MaterialTheme.typography.titleSmall,
            tabSpacing = LAN_TAB_SPACING,
            minTabHeight = LAN_TAB_MIN_HEIGHT,
            tabPadding = PaddingValues(horizontal = 4.dp),
            underlineBelowTitle = true,
            underlineSpacing = 4.dp,
        ),
    )
    when (tab) {
        LanTab.SERVICE -> LanServiceTab(state, vm)
        LanTab.DEVICES -> LanDevicesTab(state, vm)
        LanTab.TASKS -> LanTransferTab(state, vm)
    }
    LanPairingPrompt(state, vm)
    pairTarget?.let { LanPairConfirmDialog(it, vm) }
}

@Composable
private fun LanTransferTab(state: LanHostState, vm: LanSettingsViewModel) {
    // The tab already names this page, so the content starts without a repeated section title.
    Column(
        Modifier.fillMaxWidth().padding(horizontal = LAN_CONTENT_INSET)
            .padding(top = LAN_TAB_CONTENT_TOP, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "发送与接收的传输任务；接收完成的项目会保留导入结果。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        LanTransferTasks(state, vm)
    }
}

@Composable
private fun LanServiceTab(state: LanHostState, vm: LanSettingsViewModel) {
    val context = LocalContext.current
    var renaming by remember { mutableStateOf(false) }
    var passwordDialog by remember { mutableStateOf<String?>(null) }
    SettingsBlock(
        "局域网服务",
        "电脑可打开网页管理与阅读；其他神羊阅读设备可配对互传图书和书源。",
        topPadding = LAN_TAB_CONTENT_TOP,
    ) {
        // A plain row keeps the name on the same left edge as the copy above it.
        Row(
            Modifier.fillMaxWidth().heightIn(min = LAN_ROW_HEIGHT).clickable { renaming = true },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("本机名称", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(
                state.name,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(state.message, style = MaterialTheme.typography.bodySmall)
        if (!state.enabled) {
            SettingsAction("开启局域网服务", {
                ContextCompat.startForegroundService(context, Intent(context, LanHostService::class.java))
            }, primary = true)
        } else {
            SettingsAction("停止局域网服务", {
                context.startService(Intent(context, LanHostService::class.java).setAction(LanHostService.STOP))
            })
        }
    }
    if (renaming) {
        var draft by remember(state.name) { mutableStateOf(state.name) }
        ShenDialog(
            onDismissRequest = { renaming = false },
            title = { Text("本机名称") },
            text = { FilledTextField(draft, { draft = it }, hint = "其他设备看到的名称", singleLine = true) },
            confirmButton = {
                TextButton(enabled = draft.isNotBlank() && draft != state.name, onClick = {
                    vm.rename(draft)
                    renaming = false
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("取消") } },
        )
    }
    if (!state.running) {
        Text(
            "开启服务并连接 Wi-Fi 或网线后，可配对电脑和其他神羊阅读设备。",
            Modifier.padding(horizontal = LAN_CONTENT_INSET).padding(top = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    SettingsBlock("网页地址", "HTTP 传输不加密，请在可信的局域网使用。电脑浏览器首次连接时在本机确认即可。") {
        SelectionContainer { Text(state.url, style = MaterialTheme.typography.titleSmall) }
        LanAddressActions(state.url, state.directUrl)
        SelectionContainer {
            Text("备用 IP 地址：${state.directUrl}", style = MaterialTheme.typography.bodySmall)
        }
    }
    SettingsBlock(
        "配对方式",
        "默认不设密码：新设备请求配对时，本机会弹出提示，点「允许」即可。设置密码后，对方必须输入密码，本机不再弹窗。",
    ) {
        SettingsFormSwitch(
            "需要配对密码",
            if (state.pairingPasswordSet) {
                "已设置 ${LanPairing.PASSWORD_DIGITS} 位密码，新设备需输入后直接配对"
            } else {
                "关闭时由本机确认新设备，不需要配对码"
            },
            state.pairingPasswordSet,
            change = { enabled ->
                if (enabled) passwordDialog = "" else vm.setPairingPassword(null)
            },
        )
        if (state.pairingPasswordSet) {
            SettingsAction("修改配对密码", { passwordDialog = "" })
        }
    }
    if (state.requests.isNotEmpty()) {
        SettingsBlock("等待确认", "允许后对方可使用互传、网页管理和阅读接续。") {
            state.requests.forEach { request -> LanApprovalCard(request, vm) }
        }
    }
    SettingsBlock("发现设备", "双方开启局域网服务后可自动发现，也可以输入对方显示的网页地址。") {
        LanNearbyPairing(state, vm)
    }
    passwordDialog?.let { initial ->
        LanPairingPasswordDialog(initial, { vm.setPairingPassword(it) }) { passwordDialog = null }
    }
}

@Composable
private fun LanDevicesTab(state: LanHostState, vm: LanSettingsViewModel) {
    var revokeAll by remember { mutableStateOf(false) }
    SettingsBlock(
        "已配对设备",
        "已授权设备，可拖动排序或用更多菜单管理。",
        topPadding = LAN_TAB_CONTENT_TOP,
    ) {
        LanPairedDevices(state, vm)
        if (state.peers.isNotEmpty() || state.remotes.isNotEmpty()) {
            SettingsAction(
                "撤销全部设备配对",
                { revokeAll = true },
                fillWidth = false,
                labelColor = MaterialTheme.colorScheme.error,
            )
        }
    }
    SettingsBlock("设备互传", "发送图书、书源；发送成功后自动关联同一原件的阅读位置。") {
        LanPairedRemotes(state, vm)
    }
    SettingsBlock("手机间接续阅读") { LanReadingProgressSettings(state, vm) }
    if (revokeAll) {
        ShenDialog(
            onDismissRequest = { revokeAll = false },
            title = { Text("撤销全部设备") },
            text = { Text("全部设备需要重新配对，正在进行的连接、传输和检查将停止。已导入图书与阅读位置保留。") },
            confirmButton = {
                TextButton(onClick = {
                    vm.deviceAction("revoke-all")
                    revokeAll = false
                }) { Text("撤销全部", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { revokeAll = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun LanPairingPrompt(state: LanHostState, vm: LanSettingsViewModel) {
    var dismissed by remember { mutableStateOf(emptySet<String>()) }
    val request = state.requests.firstOrNull { it.id !in dismissed } ?: return
    ShenDialog(
        onDismissRequest = { dismissed = dismissed + request.id },
        title = { Text("${request.name} 请求配对") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("允许后，对方可以浏览和阅读本机图书、互传文件，并接续阅读位置。")
                if (state.requests.size > 1) {
                    Text("另有 ${state.requests.size - 1} 个请求等待确认", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = { vm.decide(request.id, true) }) { Text("允许") } },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { vm.decide(request.id, false) }) {
                    Text("拒绝", color = MaterialTheme.colorScheme.error)
                }
                TextButton(onClick = { dismissed = dismissed + request.id }) { Text("稍后") }
            }
        },
    )
}

@Composable
private fun LanPairingPasswordDialog(initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var value by remember { mutableStateOf(initial) }
    ShenDialog(
        onDismissRequest = onDismiss,
        title = { Text("设置配对密码") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTextField(
                    value,
                    { value = it.filter(Char::isDigit).take(LanPairing.PASSWORD_DIGITS) },
                    hint = "配对密码（${LanPairing.PASSWORD_DIGITS} 位数字）",
                    singleLine = true,
                    errorMessage = passwordError(value),
                )
                Text(
                    "设置后，新设备必须输入此密码；本机不再弹出配对确认。清除密码后恢复为本机确认。",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = value.length == LanPairing.PASSWORD_DIGITS, onClick = {
                onSave(value)
                onDismiss()
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun LanReadingProgressSettings(host: LanHostState, vm: LanSettingsViewModel) {
    val panel by vm.readingProgress.collectAsStateWithLifecycle()
    var selectingDevice by remember { mutableStateOf(false) }
    var associating by remember { mutableStateOf<String?>(null) }
    LanReadingProgressSection(
        panel.links,
        onAssociate = { selectingDevice = true },
        onEnable = vm::enableProgress,
        onSync = vm::syncProgress,
        onCandidates = vm::progressCandidates,
        deviceName = { id -> host.remotes.find { it.id == id }?.name ?: id.take(SHORT_DEVICE_ID) },
    )
    if (selectingDevice) {
        ShenDialog(onDismissRequest = { selectingDevice = false }, title = { Text("选择关联设备") }, text = {
            Column {
                if (host.remotes.isEmpty()) Text("请先与另一台神羊阅读设备配对。")
                host.remotes.forEach { device ->
                    TextButton(enabled = host.running && device.connection == "ONLINE", onClick = {
                        associating = device.id
                        selectingDevice = false
                        vm.loadProgressBooks(device.id)
                    }) { Text(device.name) }
                }
                if (!host.running) Text("请先开启局域网服务。")
            }
        }, confirmButton = { TextButton(onClick = { selectingDevice = false }) { Text("关闭") } })
    }
    associating?.let { id ->
        if (panel.loading || panel.deviceId != id) {
            ShenDialog(
                onDismissRequest = { associating = null },
                title = { Text("正在读取两端图书") },
                text = { Text("正在核对本地 TXT 和 EPUB 的原件与正文版本。") },
                confirmButton = { TextButton(onClick = { associating = null }) { Text("取消") } },
            )
        } else if (panel.error != null) {
            ShenDialog(
                onDismissRequest = { associating = null },
                title = { Text("读取图书失败") },
                text = { Text("${panel.error}。请关闭后检查设备连接，再重试。") },
                confirmButton = { TextButton(onClick = { associating = null }) { Text("关闭") } },
            )
        } else {
            LanProgressAssociationDialog(
                host.remotes.find { it.id == id }?.name ?: id.take(SHORT_DEVICE_ID),
                panel.localBooks,
                panel.remoteBooks,
                onAssociate = { local, remote ->
                    vm.associateProgress(id, local, remote)
                    associating = null
                },
                onDismiss = { associating = null },
            )
        }
    }
    panel.snapshot?.let { snapshot ->
        LanProgressCandidatesDialog(snapshot, vm::chooseProgress, vm::dismissProgressCandidates)
    }
}
