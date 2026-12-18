package io.shenread.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.FilledTonalButton
import io.shenread.core.designsystem.component.MoreMenu
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.lan.LanHostState
import io.shenread.core.lan.LanPairing
import io.shenread.core.lan.LanPairingRequest
import io.shenread.core.ui.component.SettingsFormField
import kotlinx.coroutines.launch

@Composable
internal fun LanApprovalCard(request: LanPairingRequest, vm: LanSettingsViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("${request.name} 请求配对")
        Text(
            "配对后可使用全部局域网功能。",
            style = MaterialTheme.typography.bodySmall,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(onClick = { vm.decide(request.id, true) }) { Text("允许配对") }
            FilledTonalButton(onClick = { vm.decide(request.id, false) }) { Text("拒绝") }
        }
    }
}

/** Discovered but unpaired devices, plus a manual address for networks that block DNS-SD. */
@Composable
internal fun LanNearbyPairing(state: LanHostState, vm: LanSettingsViewModel) {
    var address by remember { mutableStateOf("") }
    var addressError by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val candidates = state.nearby.filter { device -> state.remotes.none { it.id == device.id } }
    if (candidates.isEmpty()) {
        Text(
            "尚未发现其他设备。双方开启局域网服务后可自动发现，也可输入对方显示的网页地址。",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    candidates.forEach { device ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(device.name, Modifier.weight(1f))
            FilledTonalButton(
                enabled = !busy,
                onClick = {
                    busy = true
                    scope.launch {
                        vm.inspect(device.endpoint)
                        busy = false
                    }
                },
            ) { Text("配对") }
        }
    }
    SettingsFormField(
        label = "对方地址",
        value = address,
        hint = "http://192.168.1.8:8080",
        onValueChange = {
            address = it.take(MAX_ADDRESS)
            addressError = null
        },
        errorMessage = addressError,
    )
    SettingsAction(
        "连接此地址",
        {
            busy = true
            scope.launch {
                if (vm.inspect(address) == null) addressError = "无法连接此地址，请核对对方显示的地址"
                busy = false
            }
        },
        enabled = address.isNotBlank() && !busy,
    )
}

@Composable
internal fun LanPairConfirmDialog(target: LanPairTarget, vm: LanSettingsViewModel) {
    var password by remember(target.endpoint) { mutableStateOf("") }
    ShenDialog(
        onDismissRequest = vm::cancelPair,
        title = { Text("与 ${target.name} 配对") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (target.requiresPassword) {
                    Text("对方已设置配对密码，输入后即可完成配对。")
                    FilledTextField(
                        password,
                        { password = it.filter(Char::isDigit).take(LanPairing.PASSWORD_DIGITS) },
                        hint = "配对密码（${LanPairing.PASSWORD_DIGITS} 位数字）",
                        singleLine = true,
                        errorMessage = passwordError(password),
                    )
                } else {
                    Text("对方会弹出配对提示，允许后即可互传图书并接续阅读。")
                }
                Text("HTTP 传输不加密，请在可信局域网使用。", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            Button(
                enabled = !target.requiresPassword || password.length == LanPairing.PASSWORD_DIGITS,
                onClick = { vm.confirmPair(password) },
            ) { Text("发起配对") }
        },
        dismissButton = { TextButton(onClick = vm::cancelPair) { Text("取消") } },
    )
}

/** Devices this phone paired with; each row keeps one primary send action and a management menu. */
@Composable
internal fun LanPairedRemotes(state: LanHostState, vm: LanSettingsViewModel) {
    var rename by remember { mutableStateOf<Pair<String, String>?>(null) }
    var sending by remember { mutableStateOf<Pair<String, String>?>(null) }
    val scope = rememberCoroutineScope()
    if (state.remotes.isEmpty()) {
        Text("尚未配对收发设备。请在「服务与配对」中发现或输入地址配对。", style = MaterialTheme.typography.bodySmall)
    }
    if (!state.running && state.remotes.isNotEmpty()) {
        Text("局域网服务未连接，发送暂时不可用。", style = MaterialTheme.typography.bodySmall)
    }
    state.remotes.forEachIndexed { index, remote ->
        if (index > 0) HorizontalDivider()
        val online = state.running && remote.connection == "ONLINE"
        var expanded by remember(remote.id) { mutableStateOf(false) }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(remote.name, style = MaterialTheme.typography.titleSmall, maxLines = 2)
                Text(
                    connectionLabel(remote.connection),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (remote.connection == "ONLINE") {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            FilledTonalButton(
                enabled = online,
                onClick = { sending = remote.id to remote.name },
                contentPadding = ACTION_PADDING,
            ) { Text("发送图书") }
            MoreMenu(expanded, { expanded = false }, trigger = {
                ShenIconButton(onClick = { expanded = true }) {
                    ShenIcon(ShenIcon.MORE, "${remote.name}更多操作", Modifier.size(20.dp))
                }
            }) {
                ShenDropdownMenuItem(
                    text = { Text("发送书源") },
                    enabled = online,
                    onClick = {
                        expanded = false
                        vm.sendSources(remote.id)
                    },
                )
                ShenDropdownMenuItem(text = { Text("重命名") }, onClick = {
                    expanded = false
                    rename = remote.id to remote.name
                })
                ShenDropdownMenuItem(
                    text = { Text("重新配对") },
                    enabled = state.running,
                    onClick = {
                        expanded = false
                        scope.launch { vm.inspect(remote.endpoint) }
                    },
                )
                ShenDropdownMenuItem(text = { Text("撤销配对", color = MaterialTheme.colorScheme.error) }, onClick = {
                    expanded = false
                    vm.forget(remote.id)
                })
            }
        }
    }
    sending?.let { (id, name) -> LanSendBookDialog(id, name, vm) { sending = null } }
    rename?.let { (id, name) ->
        var draft by remember(id) { mutableStateOf(name) }
        ShenDialog(
            onDismissRequest = { rename = null },
            title = { Text("设备备注名称") },
            text = { FilledTextField(draft, { draft = it }, hint = "设备备注名称", singleLine = true) },
            confirmButton = {
                Button(onClick = {
                    vm.renameRemote(id, draft)
                    rename = null
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { rename = null }) { Text("取消") } },
        )
    }
}

internal fun connectionLabel(value: String): String = when (value) {
    "ONLINE" -> "最近连接正常"
    "OFFLINE" -> "暂时离线，将自动重连"
    "REVOKED" -> "对方已撤销授权"
    else -> "等待连接"
}

internal fun passwordError(value: String): String? = value.takeIf {
    it.isNotEmpty() && it.length < LanPairing.PASSWORD_DIGITS
}?.let { "配对密码需要 ${LanPairing.PASSWORD_DIGITS} 位数字" }

internal val ACTION_PADDING = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
private const val MAX_ADDRESS = 512
