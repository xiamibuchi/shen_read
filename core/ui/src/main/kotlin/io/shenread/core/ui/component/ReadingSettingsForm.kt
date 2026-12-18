@file:Suppress("MagicNumber")

package io.shenread.core.ui.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.shenread.core.designsystem.component.EdgeToEdgeSheet
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.RadioButton
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.Slider
import io.shenread.core.designsystem.component.Switch
import io.shenread.core.model.settings.*
import kotlin.math.roundToInt

@Composable
fun SettingsFormSection(
    title: String,
    dividerAfter: Boolean = true,
    /** Overrides the gap above the title; the first section under a page tab needs less. */
    topPadding: Dp = SECTION_TOP,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(top = topPadding, bottom = SECTION_BOTTOM)) {
        Text(
            title,
            Modifier.padding(start = 4.dp, end = 4.dp, top = TITLE_TOP, bottom = TITLE_BOTTOM),
            fontSize = 12.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        content()
        if (dividerAfter) {
            Spacer(Modifier.height(DIVIDER_GAP))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

// Settings pages keep one compact rhythm: a section never adds more air than it separates.
private val SECTION_TOP = 16.dp
private val SECTION_BOTTOM = 8.dp
private val TITLE_TOP = 4.dp
private val TITLE_BOTTOM = 8.dp
private val DIVIDER_GAP = 12.dp

@Composable
fun SettingsFormRow(
    title: String,
    summary: String? = null,
    value: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
    leading: @Composable (() -> Unit)? = null,
    chevron: Boolean = true,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth()
            .then(if (onClick != null && enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = 64.dp).padding(horizontal = 4.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)
            summary?.let {
                Text(it, fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (trailing != null) {
            trailing()
        } else if (value != null || onClick != null) {
            Row(
                Modifier.widthIn(max = 144.dp).testTag("setting-trailing-$title"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                value?.let {
                    Text(
                        it,
                        Modifier.weight(1f, fill = false).testTag("setting-value-$title"),
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (onClick != null && chevron) {
                    ShenIcon(
                        ShenIcon.BACK,
                        null,
                        Modifier.size(16.dp).testTag("setting-chevron-$title").then(Modifier.rotate(180f)),
                    )
                }
            }
        }
    }
}

@Composable
fun SettingsFormSwitch(
    title: String,
    summary: String? = null,
    value: Boolean,
    enabled: Boolean = true,
    change: (Boolean) -> Unit,
) {
    SettingsFormRow(
        title,
        summary,
        trailing = { Switch(value, null, enabled = enabled) },
        enabled = enabled,
        modifier = Modifier.toggleable(value = value, enabled = enabled, role = Role.Switch, onValueChange = change),
    )
}

/** Labeled settings input: the small label stays visible after the value is filled. */
@Composable
fun SettingsFormField(
    label: String,
    value: String,
    hint: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    errorMessage: String? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            label,
            Modifier.padding(start = 4.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FilledTextField(
            value,
            onValueChange,
            hint = hint,
            modifier = modifier.fillMaxWidth(),
            enabled = enabled,
            singleLine = singleLine,
            keyboardOptions = keyboardOptions,
            visualTransformation = visualTransformation,
            errorMessage = errorMessage,
        )
    }
}

/** The only spacing editor, shared by in-reader and independent reading settings. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderSpacingSheet(settings: ReaderSettings, update: (ReaderSettings) -> Unit, onDismiss: () -> Unit) {
    EdgeToEdgeSheet(onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)
                .testTag("reader-spacing-settings"),
        ) {
            Text("间距", style = MaterialTheme.typography.titleMedium)
            ReaderSpacingSlider(
                "字间距",
                settings.letterSpacingEm,
                0f..0.5f,
                .01f,
                spacingValue(settings.letterSpacingEm),
            ) { update(settings.copy(letterSpacingEm = it)) }
            ReaderSpacingSlider(
                "行间距",
                settings.lineSpacingMultiplier,
                1f..2.4f,
                .1f,
                spacingValue(settings.lineSpacingMultiplier),
            ) {
                update(settings.copy(lineSpacingMultiplier = it))
            }
            ReaderSpacingSlider(
                "段间距",
                settings.paragraphSpacingEm,
                0f..3f,
                .1f,
                spacingValue(settings.paragraphSpacingEm),
            ) {
                update(settings.copy(paragraphSpacingEm = it, paragraphBeforeDp = 0f))
            }
            ReaderSpacingSlider(
                "上下边距",
                settings.verticalMarginEm,
                0f..3f,
                .1f,
                spacingValue(settings.verticalMarginEm),
            ) { update(settings.copy(verticalMarginEm = it)) }
            ReaderSpacingSlider(
                "左右边距",
                settings.horizontalMarginPercent,
                0f..20f,
                .5f,
                "每侧 " + spacingValue(settings.horizontalMarginPercent) + "%",
            ) {
                update(settings.copy(horizontalMarginPercent = it))
            }
        }
    }
}

@Composable
private fun ReaderSpacingSlider(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    step: Float,
    label: String,
    update: (Float) -> Unit,
) {
    var draft by remember(value) { mutableFloatStateOf(value.coerceIn(range)) }
    Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            draft,
            { draft = (it / step).roundToInt() * step },
            Modifier.testTag("spacing-$title"),
            valueRange = range,
            onValueChangeFinished = { update(draft.coerceIn(range)) },
        )
    }
}

@Composable
fun ReadingSettingsForm(
    settings: ReaderSettings,
    update: (ReaderSettings) -> Unit,
    onBackground: (() -> Unit)? = null,
) {
    SettingsFormSection("排版") { ReaderTypographySettings(settings, update) }
    SettingsFormSection("翻页") { ReaderPageTurnSettings(settings, update) }
    ComicReadingSettingsForm(settings, update = update)
    SettingsFormSection("显示") { ReaderDisplaySettings(settings, update, onBackground, showTextProcessing = true) }
}

@Composable
fun ReaderDefaultsSection(onReset: () -> Unit) {
    SettingsFormSection("设置管理", dividerAfter = false) {
        SettingsFormRow("恢复默认设置", "恢复默认排版、背景及阅读显示", onClick = onReset)
    }
}

fun readerTurnLabel(effect: ReaderPageTurnEffect): String = when (effect) {
    ReaderPageTurnEffect.COVER -> "覆盖"
    ReaderPageTurnEffect.SLIDE -> "平移"
    ReaderPageTurnEffect.SCROLL -> "上下"
    ReaderPageTurnEffect.FADE -> "淡入"
    ReaderPageTurnEffect.NONE -> "无"
}

fun readerAutoTurnIntervalLabel(seconds: Int): String = "$seconds 秒"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderSettingChoiceSheet(
    title: String,
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    EdgeToEdgeSheet(onDismiss) {
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            options.forEach { option ->
                Row(
                    Modifier.fillMaxWidth().clickable {
                        onSelect(option)
                        onDismiss()
                    }.heightIn(min = 52.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(option == selected, null)
                    Text(option, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

private fun spacingValue(value: Float) = String.format(java.util.Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.')

fun readerScreenTimeoutLabel(value: ReaderScreenTimeout): String = when (value) {
    ReaderScreenTimeout.SYSTEM -> "跟随系统"
    ReaderScreenTimeout.ONE_MINUTE -> "1 分钟"
    ReaderScreenTimeout.TWO_MINUTES -> "2 分钟"
    ReaderScreenTimeout.FIVE_MINUTES -> "5 分钟"
    ReaderScreenTimeout.TEN_MINUTES -> "10 分钟"
    ReaderScreenTimeout.THIRTY_MINUTES -> "30 分钟"
    ReaderScreenTimeout.ALWAYS -> "保持常亮"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreenTimeoutSheet(settings: ReaderSettings, update: (ReaderSettings) -> Unit, onDismiss: () -> Unit) {
    EdgeToEdgeSheet(onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(
                rememberScrollState(),
            ).padding(20.dp).testTag("reader-screen-timeout"),
        ) {
            Text("屏幕关闭时间", style = MaterialTheme.typography.titleMedium)
            Text(
                "仅阅读时保持亮屏，闲置达到所选时长后交回系统息屏。",
                Modifier.padding(top = 8.dp, bottom = 12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ReaderScreenTimeout.entries.forEach { option ->
                Row(
                    Modifier.fillMaxWidth().clickable {
                        update(settings.copy(screenTimeout = option))
                        onDismiss()
                    }
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(settings.screenTimeout == option, null)
                    Text(readerScreenTimeoutLabel(option), Modifier.padding(start = 12.dp))
                }
            }
        }
    }
}
