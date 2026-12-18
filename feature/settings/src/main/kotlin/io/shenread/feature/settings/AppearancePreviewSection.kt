package io.shenread.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.ShenChoiceCard
import io.shenread.core.designsystem.component.ShenSegmentOption
import io.shenread.core.designsystem.theme.ShenSemanticColors
import io.shenread.core.designsystem.theme.ShenTheme
import io.shenread.core.designsystem.theme.resolveShenColors
import io.shenread.core.model.settings.AppAppearance
import io.shenread.core.model.settings.AppDarkMode
import io.shenread.core.model.settings.AppTheme
import io.shenread.core.ui.component.SettingsFormSection

private const val PRIMARY_SWATCH_WEIGHT = 0.36f
private const val SECONDARY_SWATCH_WEIGHT = 0.32f

@Composable
internal fun AppearanceSettingsSection(
    appearance: AppAppearance,
    onMode: (AppDarkMode) -> Unit,
    onTheme: (AppTheme) -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val dark = appearance.isDark(systemDark)
    SettingsFormSection("明暗模式") {
        AppearanceModeOptions(appearance.darkMode, onMode)
    }
    SettingsFormSection("主题配色") {
        AppearanceThemeOptions(appearance.theme, dark, onTheme)
    }
    SettingsFormSection("外观预览", dividerAfter = false) {
        AppearanceExample()
        Text(
            "阅读背景可在阅读设置中调整。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppearanceModeOptions(selected: AppDarkMode, onMode: (AppDarkMode) -> Unit) {
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        val options = AppDarkMode.entries
        val optionWidth = 84.dp * fontScale
        val trackPadding = 3.dp
        val gap = 2.dp
        val singleRowWidth = optionWidth * options.size + gap * (options.size - 1) + trackPadding * 2
        FlowRow(
            Modifier.fillMaxWidth().selectableGroup()
                .background(ShenTheme.colors.divider, MaterialTheme.shapes.small)
                .padding(trackPadding),
            maxItemsInEachRow = if (maxWidth >= singleRowWidth) options.size else 1,
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            options.forEach { mode ->
                ShenSegmentOption(mode.label, selected == mode, { onMode(mode) }, Modifier.weight(1f))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppearanceThemeOptions(selected: AppTheme, dark: Boolean, onTheme: (AppTheme) -> Unit) {
    val context = LocalContext.current
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val gap = 8.dp
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        val columns = ((maxWidth + gap) / (86.dp * fontScale + gap)).toInt().coerceIn(1, 3)
        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(gap)) {
            val system = AppTheme.SYSTEM
            ShenChoiceCard(
                system.label,
                selected == system,
                { onTheme(system) },
                Modifier.fillMaxWidth(),
                horizontal = true,
            ) {
                PaletteStrip(resolveShenColors(context, dark, system), Modifier.width(82.dp))
            }
            FlowRow(
                Modifier.fillMaxWidth(),
                maxItemsInEachRow = columns,
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                AppTheme.entries.filterNot { it == system }.forEach { theme ->
                    ShenChoiceCard(theme.label, selected == theme, { onTheme(theme) }, Modifier.weight(1f)) {
                        PaletteStrip(resolveShenColors(context, dark, theme), Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

@Composable
private fun PaletteStrip(colors: ShenSemanticColors, modifier: Modifier) {
    val shape = RoundedCornerShape(4.dp)
    Row(modifier.height(29.dp).clip(shape).border(1.dp, ShenTheme.colors.divider, shape)) {
        Box(Modifier.weight(PRIMARY_SWATCH_WEIGHT).fillMaxHeight().background(colors.primary))
        Box(Modifier.weight(SECONDARY_SWATCH_WEIGHT).fillMaxHeight().background(colors.primarySoft))
        Box(Modifier.weight(SECONDARY_SWATCH_WEIGHT).fillMaxHeight().background(colors.bg))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppearanceExample() {
    val colors = ShenTheme.colors
    val shape = MaterialTheme.shapes.small
    val sampleShape = RoundedCornerShape(5.dp)
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp).testTag("appearance-preview")
            .background(colors.surface, shape).border(1.dp, colors.divider, shape)
            .clearAndSetSemantics { contentDescription = "应用外观示例：选中图书和按钮" }
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "✓ 一本示例图书",
            Modifier.weight(1f).background(colors.primarySoft, sampleShape).padding(8.dp),
            color = colors.onPrimarySoft,
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            "继续阅读",
            Modifier.background(colors.primary, sampleShape).padding(8.dp),
            color = colors.onPrimary,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
