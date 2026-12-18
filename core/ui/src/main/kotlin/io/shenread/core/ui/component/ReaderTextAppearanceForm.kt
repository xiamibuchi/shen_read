@file:Suppress("MagicNumber")

package io.shenread.core.ui.component

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.ShenStepSelector
import io.shenread.core.model.settings.*
import kotlin.math.abs

@Composable
internal fun ReaderFontFamilyRow(settings: ReaderSettings, update: (ReaderSettings) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    val fonts = listOf("system" to "系统字体", "serif" to "衬线字体", "sans" to "无衬线字体", "mono" to "等宽字体")
    val current = fonts.firstOrNull { it.first == settings.fontId }?.second ?: "系统字体"
    SettingsFormRow("字体", value = current, onClick = { choosing = true })
    if (choosing) {
        ReaderSettingChoiceSheet(
            "字体",
            fonts.map { it.second },
            current,
            { label -> update(settings.copy(fontId = fonts.first { it.second == label }.first)) },
        ) { choosing = false }
    }
}

@Composable
fun ReaderFontSizeControl(
    settings: ReaderSettings,
    update: (ReaderSettings) -> Unit,
    enabled: Boolean = true,
    quick: Boolean = false,
) {
    val size = settings.forReaderWindow(LocalConfiguration.current.smallestScreenWidthDp).textSizeSp
    val displayed = FONT_SIZE_OPTIONS.minByOrNull { abs(it - size) } ?: size
    ShenStepSelector(
        options = FONT_SIZE_OPTIONS,
        selected = displayed,
        onSelect = { update(settings.copy(textSizeSp = it, useDefaultTextSize = false)) },
        label = { it.toInt().toString() },
        startLabel = "A−",
        endLabel = "A+",
        modifier = Modifier.padding(horizontal = if (quick) 0.dp else 4.dp),
        enabled = enabled,
        description = "字号",
        startModifier = Modifier.testTag("reader-font-smaller"),
        endModifier = Modifier.testTag("reader-font-larger"),
        valueModifier = Modifier.testTag("reader-font-size"),
        heading = { ReaderControlLabel("字号") },
    )
}

private val FONT_SIZE_OPTIONS =
    (ReaderSettings.MIN_TEXT_SIZE.toInt()..ReaderSettings.MAX_TEXT_SIZE.toInt()).map { it.toFloat() }
