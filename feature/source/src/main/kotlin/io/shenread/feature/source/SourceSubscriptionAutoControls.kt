package io.shenread.feature.source

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import io.shenread.core.designsystem.component.Switch
import io.shenread.core.model.source.SourceSubscriptionAutoSettings

@Composable
internal fun SourceSubscriptionAutoControls(
    settings: SourceSubscriptionAutoSettings,
    busy: Boolean,
    save: (SourceSubscriptionAutoSettings) -> Unit,
) {
    Column {
        Row(Modifier.fillMaxWidth()) {
            Text("自动更新书源", Modifier.weight(1f))
            Switch(
                settings.enabled,
                { save(settings.copy(enabled = it)) },
                enabled = !busy,
                modifier = Modifier.testTag("source-subscription-auto"),
            )
        }
        if (settings.enabled) {
            SourceActionMenu(
                "更新周期：${settings.intervalHours} 小时",
                SourceSubscriptionAutoSettings.intervals.map { hours ->
                    "$hours 小时" to { save(settings.copy(intervalHours = hours)) }
                },
                !busy,
            )
            Row(Modifier.fillMaxWidth()) {
                Text("仅 Wi-Fi／非计费网络", Modifier.weight(1f))
                Switch(
                    settings.wifiOnly,
                    { save(settings.copy(wifiOnly = it)) },
                    enabled = !busy,
                    modifier = Modifier.testTag("source-subscription-wifi"),
                )
            }
            Text(
                "由系统在后台按周期执行；省电、网络和电量条件可能使实际执行稍晚。关闭会取消后台任务，已下载的冲突更新仍可查看。",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
