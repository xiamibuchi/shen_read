package io.shenread.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.shenread.core.designsystem.theme.ShenStyle
import kotlin.math.abs
import kotlin.math.roundToInt

/** Leading tab width based on the full page header, before navigation and actions take space. */
fun shenPageHeaderTabWidth(headerWidth: Dp): Dp = if (headerWidth >= 360.dp) 58.dp else 38.dp

/** One page tab. A null [width] makes the tab share the available width with its siblings. */
@Immutable
data class ShenTab(val title: String, val width: Dp? = null)

/** Equal-width tabs for switching sections within a page or sheet. */
@Composable
fun ShenTabs(titles: List<String>, selectedIndex: Int, onTabSelected: (Int) -> Unit, modifier: Modifier = Modifier) {
    ShenPageTabs(
        tabs = titles.map { ShenTab(it) },
        position = selectedIndex.toFloat(),
        onPageSelected = onTabSelected,
        modifier = modifier,
        style = ShenPageTabsStyle(
            titleStyle = MaterialTheme.typography.titleSmall,
            fillWidth = true,
            minTabHeight = ShenStyle.TouchTarget.dp,
            tabPadding = PaddingValues(horizontal = ShenStyle.SpaceXs.dp, vertical = ShenStyle.SpaceSm.dp),
            underlineBelowTitle = true,
            selectedColor = MaterialTheme.colorScheme.primary,
        ),
    )
}

/**
 * Optional page-tab overrides. Unset values keep the shared look, so a page only changes what it must:
 * the bookshelf keeps start-aligned titles with a sliding underline, while settings pages use
 * equal-width centered tabs whose underline sits below the selected title.
 */
@Immutable
data class ShenPageTabsStyle(
    val titleStyle: TextStyle? = null,
    val centered: Boolean = false,
    val fillWidth: Boolean = false,
    /** Compact tabs keep their natural width and are spaced by [tabSpacing] instead of filling the row. */
    val tabSpacing: Dp = 0.dp,
    val minTabHeight: Dp = 0.dp,
    val tabPadding: PaddingValues = PaddingValues(0.dp),
    /** Draw the underline inside the selected tab below its title instead of one sliding indicator. */
    val underlineBelowTitle: Boolean = false,
    val underlineWidth: Dp = 32.dp,
    val underlineHeight: Dp = 3.dp,
    val underlineOffsetY: Dp = 19.dp,
    val underlineSpacing: Dp = 6.dp,
    val selectedFontWeight: FontWeight = FontWeight.SemiBold,
    val selectedColor: Color? = null,
    val unselectedColor: Color? = null,
    val underlineColor: Color? = null,
)

/**
 * Page tabs shared by the bookshelf, explore and settings pages.
 *
 * [position] follows a pager (fractional values interpolate the title emphasis and the sliding underline);
 * a page without a pager passes the selected index. Clicks never show a press ripple.
 */
@Composable
fun ShenPageTabs(
    tabs: List<ShenTab>,
    position: Float,
    onPageSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    style: ShenPageTabsStyle = ShenPageTabsStyle(),
) {
    if (tabs.isEmpty()) return
    val progress = position.coerceIn(0f, (tabs.size - 1).toFloat())
    if (style.fillWidth) {
        BoxWithConstraints(modifier.fillMaxWidth()) {
            TabsRow(
                tabs.map { it.title },
                List(tabs.size) { maxWidth / tabs.size },
                progress,
                onPageSelected,
                style,
                Modifier.height(IntrinsicSize.Min),
            )
        }
    } else if (tabs.all { it.width == null }) {
        CompactTabsRow(tabs.map { it.title }, progress, onPageSelected, style, modifier)
    } else {
        val widths = tabs.map { requireNotNull(it.width) }
        TabsRow(
            titles = tabs.map { it.title },
            widths = widths,
            progress = progress,
            onPageSelected = onPageSelected,
            style = style,
            modifier = modifier.width(widths.fold(0.dp) { sum, width -> sum + width }),
        )
    }
}

@Composable
private fun CompactTabsRow(
    titles: List<String>,
    progress: Float,
    onPageSelected: (Int) -> Unit,
    style: ShenPageTabsStyle,
    modifier: Modifier = Modifier,
) {
    val selectedIndex = progress.roundToInt()
    Row(
        modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(style.tabSpacing),
    ) {
        titles.forEachIndexed { index, title ->
            val emphasis = (1f - abs(progress - index)).coerceIn(0f, 1f)
            Box(
                Modifier
                    .heightIn(min = style.minTabHeight)
                    .selectable(
                        selected = index == selectedIndex,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Tab,
                        onClick = { onPageSelected(index) },
                    )
                    .padding(style.tabPadding),
                contentAlignment = if (style.centered) Alignment.Center else Alignment.CenterStart,
            ) {
                TabTitle(title, emphasis, index == selectedIndex, style.copy(underlineBelowTitle = true))
            }
        }
    }
}

@Composable
private fun TabsRow(
    titles: List<String>,
    widths: List<Dp>,
    progress: Float,
    onPageSelected: (Int) -> Unit,
    style: ShenPageTabsStyle,
    modifier: Modifier = Modifier,
) {
    val selectedIndex = progress.roundToInt()
    // Settings tabs put the underline below the title, which needs a top-aligned column; pager tabs
    // keep the original centered title with the indicator just below it.
    val alignment = when {
        style.underlineBelowTitle -> Alignment.TopCenter
        style.centered -> Alignment.Center
        else -> Alignment.CenterStart
    }
    Box(modifier) {
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            titles.forEachIndexed { index, title ->
                val emphasis = (1f - abs(progress - index)).coerceIn(0f, 1f)
                Box(
                    modifier = Modifier
                        .width(widths[index])
                        .fillMaxHeight()
                        .heightIn(min = style.minTabHeight)
                        .selectable(
                            selected = index == selectedIndex,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Tab,
                            onClick = { onPageSelected(index) },
                        )
                        .padding(style.tabPadding),
                    contentAlignment = alignment,
                ) {
                    TabTitle(title, emphasis, index == selectedIndex, style)
                }
            }
        }
        if (!style.underlineBelowTitle) {
            val leading = widths.take(progress.toInt()).fold(0.dp) { sum, width -> sum + width }
            val current = widths[progress.toInt().coerceIn(0, widths.lastIndex)]
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = leading + current * (progress - progress.toInt()), y = style.underlineOffsetY)
                    .width(style.underlineWidth)
                    .height(style.underlineHeight)
                    .background(
                        style.underlineColor ?: MaterialTheme.colorScheme.primary,
                        RoundedCornerShape(2.dp),
                    ),
            )
        }
    }
}

@Composable
private fun TabTitle(title: String, emphasis: Float, selected: Boolean, style: ShenPageTabsStyle) {
    val base = style.titleStyle ?: MaterialTheme.typography.titleLarge
    val label = @Composable {
        Text(
            title,
            style = base,
            fontSize = if (style.titleStyle == null) 16.sp else base.fontSize,
            fontWeight = if (emphasis >= 0.5f) style.selectedFontWeight else FontWeight.Normal,
            color = lerp(
                style.unselectedColor ?: MaterialTheme.colorScheme.onSurfaceVariant,
                style.selectedColor ?: MaterialTheme.colorScheme.onBackground,
                emphasis,
            ),
        )
    }
    if (!style.underlineBelowTitle) {
        label()
        return
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        label()
        Spacer(Modifier.height(style.underlineSpacing))
        Box(
            Modifier
                .width(style.underlineWidth)
                .height(style.underlineHeight)
                .background(
                    if (selected) {
                        style.underlineColor ?: MaterialTheme.colorScheme.primary
                    } else {
                        Color.Transparent
                    },
                    RoundedCornerShape(2.dp),
                ),
        )
    }
}
