package io.shenread.core.ui.component

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.settings.ReadAloudSettings

/** Shared by the player and Settings > Read aloud. */
@Composable
fun SpeechSettingsSection(
    settings: ReadAloudSettings,
    engines: List<Pair<String, String>>,
    voices: List<Pair<String, String>>,
    loading: Boolean,
    error: String?,
    onEngine: () -> Unit,
    onVoice: () -> Unit,
    refresh: () -> Unit,
) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).testTag("read-aloud-settings"),
    ) {
        SettingsFormSection("听书设置", dividerAfter = false) {
            error?.let {
                Text(it, Modifier.padding(horizontal = 4.dp), color = MaterialTheme.colorScheme.error)
            }
            if (!loading && engines.isEmpty()) {
                Text("系统未安装语音引擎，请打开系统语音设置检查", Modifier.padding(horizontal = 4.dp))
            }
            Spacer(Modifier.height(12.dp))
            SpeechSelectionCard(
                engine = when {
                    loading -> "正在检查语音引擎…"
                    settings.engine.isBlank() -> "跟随系统"
                    else -> engines.firstOrNull { it.first == settings.engine }?.second ?: "所选引擎不可用"
                },
                voice = when {
                    loading -> "正在读取音色…"
                    settings.voice.isBlank() -> "默认中文音色"
                    else -> voices.firstOrNull { it.first == settings.voice }?.second ?: "所选音色不可用"
                },
                onEngine = onEngine,
                onVoice = onVoice,
                voiceEnabled = !loading,
                footer = {
                    Row(Modifier.fillMaxWidth()) {
                        TextButton(
                            onClick = refresh,
                            modifier = Modifier.weight(1f).testTag("read-aloud-refresh"),
                            enabled = !loading,
                        ) {
                            ShenIcon(ShenIcon.REFRESH, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("刷新")
                        }
                        TextButton(
                            onClick = { openSystemSpeechSettings(context) },
                            modifier = Modifier.weight(1f).testTag("read-aloud-system-settings"),
                        ) {
                            ShenIcon(ShenIcon.SETTINGS, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("系统语音设置")
                        }
                    }
                },
            )
        }
    }
}

private fun openSystemSpeechSettings(context: Context) {
    val targets = listOf(Intent("com.android.settings.TTS_SETTINGS"), Intent(Settings.ACTION_SETTINGS))
    if (!targets.any { target -> runCatching { context.startActivity(target) }.isSuccess }) {
        android.widget.Toast.makeText(context, "无法打开系统语音设置，请从系统设置中查看", android.widget.Toast.LENGTH_SHORT).show()
    }
}
