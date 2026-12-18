@file:Suppress("MagicNumber")

package io.shenread.feature.reader.aloud

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.settings.ReadAloudSettings
import io.shenread.core.ui.component.SpeechSelectionCard
import java.util.Locale

@Composable
internal fun SpeechMenu(
    state: ReadAloudState,
    active: Boolean,
    rate: Float,
    open: (SpeechDrawer) -> Unit,
    original: () -> Unit,
) {
    val timer = when {
        state.stopAtChapterEnd && active -> "本章结束"
        state.sleepRemainingSeconds > 0 && active -> "${(state.sleepRemainingSeconds + 59) / 60} 分钟"
        else -> "定时关闭"
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        SpeechMenuItem(ShenIcon.CLOCK, timer, "read-aloud-timer", Modifier.weight(1f), active) {
            open(SpeechDrawer.TIMER)
        }
        SpeechMenuItem(
            ShenIcon.SPEED,
            "语速 ${String.format(Locale.ROOT, "%.1f", rate)}×",
            "read-aloud-rate",
            Modifier.weight(1f),
        ) { open(SpeechDrawer.RATE) }
        SpeechMenuItem(ShenIcon.BOOKMARK, "书签", "read-aloud-bookmarks", Modifier.weight(1f)) {
            open(SpeechDrawer.BOOKMARKS)
        }
        SpeechMenuItem(ShenIcon.READ, "查看原文", "read-aloud-original", Modifier.weight(1f), onClick = original)
    }
}

@Composable
internal fun SpeechMenuItem(
    icon: ShenIcon,
    label: String,
    tag: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else .38f)
    CompositionLocalProvider(LocalContentColor provides color) {
        Column(
            modifier.heightIn(
                min = 64.dp,
            ).testTag(tag).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(vertical = 8.dp, horizontal = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        ) {
            ShenIcon(icon, null, Modifier.size(26.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun SpeechVoiceSettings(
    settings: ReadAloudSettings,
    options: ReadAloudOptions,
    open: (SpeechDrawer) -> Unit,
    refresh: () -> Unit,
) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().testTag("read-aloud-settings"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("听书设置", style = MaterialTheme.typography.titleSmall)
        options.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (!options.loading && options.engines.isEmpty()) Text("系统未安装语音引擎，请打开系统语音设置检查")
        SpeechSelectionCard(
            engine =
                if (options.loading) {
                    "正在检查语音引擎…"
                } else if (settings.engine.isBlank()) {
                    "跟随系统"
                } else {
                    options.engines.firstOrNull { it.id == settings.engine }?.label ?: "所选引擎不可用"
                },
            voice =
                if (options.loading) {
                    "正在读取音色…"
                } else if (settings.voice.isBlank()) {
                    "默认中文音色"
                } else {
                    options.voices.firstOrNull { it.id == settings.voice }?.label ?: "所选音色不可用"
                },
            onEngine = { open(SpeechDrawer.ENGINE) },
            onVoice = { open(SpeechDrawer.VOICE) },
            voiceEnabled = !options.loading,
            footer = {
                Row(Modifier.fillMaxWidth()) {
                    TextButton(
                        onClick = refresh,
                        modifier = Modifier.weight(1f).testTag("read-aloud-refresh"),
                        enabled = !options.loading,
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

private fun openSystemSpeechSettings(context: Context) {
    val targets = listOf(Intent("com.android.settings.TTS_SETTINGS"), Intent(Settings.ACTION_SETTINGS))
    if (!targets.any { target -> runCatching { context.startActivity(target) }.isSuccess }) {
        android.widget.Toast.makeText(context, "无法打开系统语音设置，请从系统设置中查看", android.widget.Toast.LENGTH_SHORT).show()
    }
}
