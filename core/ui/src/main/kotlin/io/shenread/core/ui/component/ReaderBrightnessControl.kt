@file:Suppress("MagicNumber")

package io.shenread.core.ui.component

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.LocalReadingBrightnessPreview
import io.shenread.core.designsystem.component.Slider
import io.shenread.core.designsystem.component.SliderVariant
import io.shenread.core.model.settings.ReaderSettings

/** Drag previews are window-only; the completed gesture persists a single settings update. */
@Composable
fun ReaderBrightnessControl(settings: ReaderSettings, quick: Boolean = false, update: (ReaderSettings) -> Unit) {
    val system = rememberSystemBrightness()
    val preview = LocalReadingBrightnessPreview.current
    var draft by remember(settings.brightness, settings.followSystemBrightness, system) {
        mutableFloatStateOf(if (settings.followSystemBrightness) system else settings.brightness)
    }
    var dragging by remember { mutableStateOf(false) }
    val following = settings.followSystemBrightness && !dragging
    val currentPreview by rememberUpdatedState(preview)
    DisposableEffect(Unit) { onDispose { currentPreview?.invoke(null) } }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = if (quick) 0.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "亮度",
            Modifier.width(44.dp),
            style = if (quick) {
                MaterialTheme.typography.bodyMedium
            } else {
                MaterialTheme.typography.bodyLarge.copy(
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.Medium,
                )
            },
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Start,
        )
        Slider(
            draft,
            {
                dragging = true
                draft = it
                preview?.invoke(it)
            },
            Modifier.weight(1f).testTag("reader-brightness"),
            valueRange = .01f..1f,
            variant = if (following) SliderVariant.Muted else SliderVariant.Emphasized,
            onValueChangeFinished = {
                dragging = false
                update(settings.copy(brightness = draft, followSystemBrightness = false))
            },
        )
        Row(
            Modifier.padding(start = 8.dp).heightIn(min = 48.dp)
                .testTag("reader-brightness-system")
                .toggleable(following, role = Role.Checkbox) { follow ->
                    preview?.invoke(if (follow) -1f else draft)
                    update(
                        settings.copy(
                            followSystemBrightness = follow,
                            brightness = if (follow) settings.brightness else draft,
                        ),
                    )
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("跟随系统", style = MaterialTheme.typography.bodySmall)
            Checkbox(following, null, Modifier.padding(start = 4.dp).size(24.dp))
        }
    }
}

@Composable
private fun rememberSystemBrightness(): Float {
    val resolver = LocalContext.current.contentResolver
    fun read() = (Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f).coerceIn(.01f, 1f)
    var value by remember(resolver) { mutableFloatStateOf(read()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                value = read()
            }
        }
        resolver.registerContentObserver(Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS), false, observer)
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return value
}
