package io.shenread.feature.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.EdgeToEdgeSheet
import io.shenread.core.ui.component.SettingsFormRow
import io.shenread.core.ui.component.readerAutoTurnIntervalLabel

/**
 * Merged reading-mode entry: listening and auto turn share one toolbar action, so neither
 * needs a separate switch hidden in appearance settings.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderListeningMenu(visible: Boolean, intervalSeconds: Int, onListen: () -> Unit, onDismiss: () -> Unit) {
    if (!visible) return
    val turns = LocalReaderPageTurn.current
    EdgeToEdgeSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            SettingsFormRow(
                "听书",
                summary = "朗读当前章节，可调整语速和音色",
                leading = { BubbleModeIcon(BubbleMode.SPEECH, Modifier.size(22.dp)) },
                onClick = {
                    onDismiss()
                    onListen()
                },
            )
            turns?.takeIf { it.supported }?.let { controls ->
                SettingsFormRow(
                    "自动翻页",
                    summary = if (controls.autoTurn) {
                        "已开启，可设置间隔或关闭"
                    } else {
                        "每 ${readerAutoTurnIntervalLabel(intervalSeconds)}翻一屏，可随时暂停或关闭"
                    },
                    leading = { BubbleModeIcon(BubbleMode.AUTO_TURN, Modifier.size(22.dp)) },
                    onClick = {
                        onDismiss()
                        if (controls.autoTurn) controls.openSettings() else controls.startAutoTurn()
                    },
                )
            }
        }
    }
}
