package io.shenread.core.ui.component

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.ShenCompactChoice
import io.shenread.core.designsystem.component.ShenStepSelector
import io.shenread.core.model.settings.*

private enum class ReaderLineSpacing(val multiplier: Float, val label: String) {
    COMPACT(1.2f, "紧凑"),
    STANDARD(1.6f, "标准"),
    LOOSE(2f, "宽松"),
}

private enum class ReaderFontWeight(val weight: FontWeight, val label: String) {
    LIGHT(FontWeight.Light, "细"),
    NORMAL(FontWeight.Normal, "标准"),
    BOLD(FontWeight.Bold, "粗"),
}

@Composable
fun ReaderTypographySettings(settings: ReaderSettings, update: (ReaderSettings) -> Unit) {
    var spacing by remember { mutableStateOf(false) }
    val lineSpacing = ReaderLineSpacing.entries.firstOrNull { it.multiplier == settings.lineSpacingMultiplier }
    ReaderFontSizeControl(settings, update)
    ReaderShortChoices(
        "行距",
        ReaderLineSpacing.entries,
        lineSpacing,
        { it.label },
        summary = if (lineSpacing == null) "${settings.lineSpacingMultiplier} 倍" else null,
    ) { update(settings.copy(lineSpacingMultiplier = it.multiplier)) }
    ReaderFontFamilyRow(settings, update)
    val weight = when {
        settings.fontWeight < FontWeight.Normal.weight -> ReaderFontWeight.LIGHT
        settings.fontWeight > FontWeight.Normal.weight -> ReaderFontWeight.BOLD
        else -> ReaderFontWeight.NORMAL
    }
    ReaderShortChoices("字重", ReaderFontWeight.entries, weight, { it.label }) {
        update(settings.copy(fontWeight = it.weight.weight))
    }
    SettingsFormRow("间距与边距", onClick = { spacing = true })
    SettingsFormSwitch("首行缩进", value = settings.paragraphIndent.isNotEmpty()) {
        update(settings.copy(paragraphIndent = if (it) ReaderSettings.DEFAULT_INDENT else ""))
    }
    if (spacing) ReaderSpacingSheet(settings, update) { spacing = false }
}

@Composable
fun ReaderPageTurnSettings(
    settings: ReaderSettings,
    update: (ReaderSettings) -> Unit,
    effects: List<ReaderPageTurnEffect> = ReaderPageTurnEffect.entries,
    showColumns: Boolean = true,
    showAutoTurn: Boolean = true,
) {
    if (effects.isNotEmpty()) {
        ReaderChoiceRow("翻页方式", effects, settings.pageTurnEffect, ::readerTurnLabel) {
            update(settings.copy(pageTurnEffect = it))
        }
    }
    if (showColumns) {
        ReaderShortChoices("分栏", ReaderColumnMode.entries, settings.columnMode, ::columnLabel) {
            update(settings.copy(columnMode = it))
        }
    }
    if (showAutoTurn) {
        ReaderAutoTurnIntervalSelector(
            settings.autoTurnIntervalSeconds,
            { update(settings.copy(autoTurnIntervalSeconds = it)) },
            Modifier.padding(horizontal = 4.dp),
        ) { ReaderControlLabel("自动翻页间隔") }
        SettingsFormSwitch("音量键翻页", value = settings.volumeKeyPageTurn) {
            update(settings.copy(volumeKeyPageTurn = it))
        }
    }
}

private val AutoTurnIntervals = ReaderSettings.AUTO_TURN_INTERVAL_OPTIONS.asReversed()

@Composable
fun ReaderAutoTurnIntervalSelector(
    seconds: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    heading: (@Composable () -> Unit)? = null,
) {
    val selected = ReaderSettings.autoTurnIntervalOption(seconds)
    ShenStepSelector(
        options = AutoTurnIntervals,
        selected = selected,
        onSelect = onSelect,
        label = ::readerAutoTurnIntervalLabel,
        modifier = modifier,
        startLabel = "慢",
        endLabel = "快",
        description = "翻页间隔",
        startModifier = Modifier.testTag("reader-auto-turn-slower"),
        endModifier = Modifier.testTag("reader-auto-turn-faster"),
        heading = heading,
    )
}

@Composable
fun ReaderDisplaySettings(
    settings: ReaderSettings,
    update: (ReaderSettings) -> Unit,
    onBackground: (() -> Unit)?,
    showTextProcessing: Boolean = false,
) {
    var screenTimeout by remember { mutableStateOf(false) }
    Text(
        "应用于所有图书",
        Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (onBackground != null) {
        SettingsFormRow("阅读背景", value = settings.resolvedBackground().name, onClick = onBackground)
    }
    ReaderBrightnessControl(settings, update = update)
    SettingsFormSwitch("夜间模式", value = settings.isNightReading()) { update(settings.toggleDayNight()) }
    SettingsFormSwitch("护眼模式", value = settings.eyeComfort) { update(settings.copy(eyeComfort = it)) }
    SettingsFormRow(
        "屏幕关闭时间",
        value = readerScreenTimeoutLabel(settings.screenTimeout),
        onClick = { screenTimeout = true },
    )
    SettingsFormSwitch("显示章节名", value = settings.showChapterName) { update(settings.copy(showChapterName = it)) }
    SettingsFormSwitch("显示时间电量", value = settings.showTimeBattery) {
        update(settings.copy(showTimeBattery = it))
    }
    if (showTextProcessing) {
        SettingsFormSwitch("HTML 实体解码", "把编码后的标点和符号显示为正常文字", settings.decodeHtmlEntities) {
            update(settings.copy(decodeHtmlEntities = it))
        }
    }
    if (screenTimeout) ReaderScreenTimeoutSheet(settings, update) { screenTimeout = false }
}

@Composable
internal fun <T> ReaderChoiceRow(
    title: String,
    options: List<T>,
    selected: T,
    label: (T) -> String,
    summary: String? = null,
    select: (T) -> Unit,
) {
    var choosing by remember { mutableStateOf(false) }
    SettingsFormRow(title, summary, value = label(selected), onClick = { choosing = true })
    if (choosing) {
        val labels = options.associateBy(label)
        ReaderSettingChoiceSheet(title, labels.keys.toList(), label(selected), { select(labels.getValue(it)) }) {
            choosing = false
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> ReaderShortChoices(
    title: String,
    options: List<T>,
    selected: T?,
    label: (T) -> String,
    summary: String? = null,
    modifier: Modifier = Modifier,
    select: (T) -> Unit,
) {
    if (options.isEmpty()) return
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val optionStyle = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
    val labels = options.map(label)
    val optionWidth = with(density) {
        (labels.maxOf { textMeasurer.measure(it, optionStyle).size.width }.toDp() + 20.dp).coerceAtLeast(48.dp)
    }
    val gap = 4.dp
    val choicesWidth = optionWidth * options.size + gap * (options.size - 1)
    ReaderInlineControlRow(title, summary, choicesWidth, modifier) {
        FlowRow(
            Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(gap, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            options.forEachIndexed { index, option ->
                ShenCompactChoice(labels[index], selected == option, { select(option) })
            }
        }
    }
}

private val ReaderControlLabelWidth = 104.dp

@Composable
internal fun ReaderInlineControlRow(
    title: String,
    summary: String?,
    minControlWidth: Dp,
    modifier: Modifier = Modifier,
    control: @Composable () -> Unit,
) {
    val labelWidth = ReaderControlLabelWidth * LocalDensity.current.fontScale.coerceAtLeast(1f)
    val gap = 8.dp
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp)) {
        if (maxWidth >= labelWidth + gap + minControlWidth) {
            Row(horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(labelWidth)) { ReaderControlLabel(title, summary) }
                Box(Modifier.weight(1f)) { control() }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ReaderControlLabel(title, summary)
                control()
            }
        }
    }
}

@Composable
internal fun ReaderControlLabel(title: String, summary: String? = null) {
    Column {
        Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
        if (summary != null) {
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun columnLabel(value: ReaderColumnMode): String = when (value) {
    ReaderColumnMode.AUTO -> "自动"
    ReaderColumnMode.SINGLE -> "单栏"
    ReaderColumnMode.DOUBLE -> "双栏"
}
