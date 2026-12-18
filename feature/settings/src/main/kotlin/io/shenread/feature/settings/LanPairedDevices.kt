package io.shenread.feature.settings

import androidx.compose.material3.*
import androidx.compose.runtime.*
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.lan.LanHostState

@Composable
internal fun LanPairedDevices(state: LanHostState, vm: LanSettingsViewModel) {
    var rename by remember { mutableStateOf<Pair<String, String>?>(null) }
    if (state.peers.isEmpty()) {
        Text("尚无已配对设备", style = MaterialTheme.typography.bodySmall)
    } else {
        LanPeerList(
            peers = state.peers,
            onReorder = { vm.reorderPeers(it) },
            onRename = { rename = it.id to it.name },
            onDisconnect = { vm.deviceAction("disconnect", it.id) },
            onRevoke = { vm.revoke(it.id) },
        )
    }
    rename?.let { (id, oldName) ->
        var draft by remember(id) { mutableStateOf(oldName) }
        ShenDialog(
            onDismissRequest = { rename = null },
            title = { Text("设备备注名称") },
            text = { FilledTextField(draft, { draft = it }, hint = "设备备注名称", singleLine = true) },
            confirmButton = {
                Button(onClick = {
                    vm.renamePeer(id, draft)
                    rename = null
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { rename = null }) { Text("取消") } },
        )
    }
}
