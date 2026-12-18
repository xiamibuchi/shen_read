package io.shenread.core.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.Switch
import io.shenread.core.designsystem.component.TextButton

data class SendToDeviceDialogState(
    val title: String,
    val enabled: Boolean,
    val running: Boolean,
    val serviceMessage: String,
    val targets: List<Pair<String, String>>,
    val available: Set<String>,
    val busy: Boolean,
    val attempted: Boolean,
    val message: String?,
)
data class SendToDeviceActions(
    val service: (Boolean) -> Unit,
    val refresh: () -> Unit,
    val send: (String) -> Unit,
    val stop: () -> Unit,
    val dismiss: () -> Unit,
)

/** Presentation only: pairing credentials and actual work stay in the host-backed controller. */
@Composable
fun SendToDeviceDialog(
    state: SendToDeviceDialogState,
    actions: SendToDeviceActions,
    options: @Composable () -> Unit = {},
) {
    ShenDialog(
        onDismissRequest = actions.dismiss,
        modifier = Modifier.testTag("send-to-device-dialog"),
        title = { Text(state.title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(
                Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("局域网服务", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    Switch(
                        checked = state.enabled,
                        onCheckedChange = actions.service,
                        enabled = !state.busy,
                        modifier = Modifier.testTag("send-service-switch").semantics {
                            contentDescription = "局域网服务"
                        },
                    )
                }
                if (!state.enabled) {
                    Text("开启服务后，可向已配对设备发送；首次配对请前往局域网设置。")
                } else if (!state.running) {
                    Text(state.serviceMessage)
                } else if (state.targets.isEmpty()) {
                    Text("还没有可发送的已配对设备。请在设置的局域网页面连接另一台神羊阅读。")
                } else {
                    Text("选择已配对的接收设备。", style = MaterialTheme.typography.bodySmall)
                    options()
                    state.targets.forEach { (id, label) ->
                        HorizontalDivider()
                        TextButton(
                            onClick = { actions.send(id) },
                            enabled = state.running && id in state.available && !state.busy && !state.attempted,
                            modifier = Modifier.fillMaxWidth().testTag("send-device-$id"),
                        ) { Text(label, Modifier.fillMaxWidth()) }
                    }
                    if (state.available.isEmpty()) Text("设备暂不可用；请确认对方服务已开启并连接同一网络。")
                }
                io.shenread.core.designsystem.component.StableLinearProgress(state.busy)
                state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClick = actions.dismiss) { Text("关闭") } },
        dismissButton = {
            if (state.busy) {
                TextButton(onClick = actions.stop) { Text("暂停发送") }
            } else {
                TextButton(onClick = actions.refresh, enabled = state.running) { Text("刷新设备") }
            }
        },
    )
}
