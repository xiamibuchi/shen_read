package io.shenread.feature.explore

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.DropdownMenu
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.model.source.ExploreKind
import io.shenread.core.model.source.ExploreKinds
import io.shenread.core.model.source.ExploreStyle
import kotlin.math.roundToInt

private const val MAXIMUM_EMOJI_LENGTH = 16

/** Percent widths include the gap, so four 25% entries also fit on a phone. */
@Composable
internal fun ExploreKindsLayout(
    kinds: ExploreKinds,
    onOpen: (ExploreKind) -> Unit,
    onAction: (ExploreKind) -> Unit,
    onValueChange: (ExploreKind, String) -> Unit,
) {
    Layout(
        content = {
            kinds.items.forEachIndexed { index, kind ->
                key(index, kind.title, kind.type) {
                    ExploreControl(
                        kind,
                        kinds.values[kind.title].orEmpty(),
                        Modifier.testTag("explore-kind:$index"),
                        onOpen,
                        onAction,
                        onValueChange,
                    )
                }
            }
        },
        modifier = Modifier.fillMaxWidth().testTag("explore-kinds"),
    ) { children, constraints ->
        val width = constraints.maxWidth
        val gap = 6.dp.roundToPx()
        val rowGap = 2.dp.roundToPx()
        val minimum = 48.dp.roundToPx().coerceAtMost(width)
        val styles = kinds.items.map { it.style }
        val desired = children.mapIndexed { index, child ->
            val kind = kinds.items[index]
            exploreItemWidth(
                kind,
                intrinsicWidth = child.maxIntrinsicWidth(Constraints.Infinity),
                minimumWidth = maxOf(minimum, child.minIntrinsicWidth(Constraints.Infinity)).coerceAtMost(width),
                width = width,
                gap = gap,
            )
        }
        val rows = exploreRows(desired, styles, width, gap)
        val positions = arrayOfNulls<Triple<Int, Int, androidx.compose.ui.layout.Placeable>>(children.size)
        var top = 0
        rows.forEach { row ->
            val widths = exploreRowWidths(row, desired, styles, width, gap)
            val predictedHeight =
                row.indices.maxOfOrNull { at -> children[row[at]].maxIntrinsicHeight(widths[at]) } ?: 0
            val measured = row.mapIndexed { at, index ->
                val style = kinds.items[index].style
                children[index].measure(
                    Constraints(
                        minWidth = widths[at],
                        maxWidth = widths[at],
                        minHeight = if (style.alignSelf == "stretch") predictedHeight else 0,
                    ),
                )
            }
            val height = measured.maxOfOrNull { it.height } ?: 0
            val baseline = measured.map { it[FirstBaseline] }.filter { it >= 0 }.maxOrNull() ?: 0
            var left = 0
            measured.forEachIndexed { at, child ->
                val offset = when (kinds.items[row[at]].style.alignSelf) {
                    "flex_end" -> height - child.height
                    "center", "auto" -> (height - child.height) / 2
                    "baseline" -> (baseline - child[FirstBaseline].coerceAtLeast(0)).coerceAtLeast(0)
                    else -> 0
                }
                positions[row[at]] = Triple(left, top + offset, child)
                left += child.width + gap
            }
            top += height + rowGap
        }
        layout(width, (top - if (rows.isEmpty()) 0 else rowGap).coerceAtLeast(0)) {
            positions.filterNotNull().forEach { (x, y, child) -> child.placeRelative(x, y) }
        }
    }
}

internal fun exploreItemWidth(kind: ExploreKind, intrinsicWidth: Int, minimumWidth: Int, width: Int, gap: Int): Int {
    val basis = kind.style.flexBasisPercent
    val desired = when {
        basis >= 0 -> ((width + gap) * basis - gap).toInt()
        kind.type == "text" || (kind.type == "url" && !kind.isLink) -> width
        else -> intrinsicWidth
    }
    return desired.coerceIn(minimumWidth, width)
}

internal fun exploreRows(widths: List<Int>, styles: List<ExploreStyle>, width: Int, gap: Int): List<List<Int>> {
    val rows = mutableListOf<MutableList<Int>>()
    var used = 0
    widths.forEachIndexed { index, childWidth ->
        if (rows.isEmpty() || styles[index].wrapBefore || (used > 0 && used + gap + childWidth > width)) {
            rows += mutableListOf<Int>()
            used = 0
        }
        rows.last() += index
        used += childWidth + if (used == 0) 0 else gap
    }
    return rows
}

internal fun exploreRowWidths(
    row: List<Int>,
    widths: List<Int>,
    styles: List<ExploreStyle>,
    width: Int,
    gap: Int,
): List<Int> {
    val available = (width - gap * (row.size - 1)).coerceAtLeast(0)
    val initial = row.sumOf { widths[it] }
    val extra = available - initial
    val weights = row.map { if (extra >= 0) styles[it].flexGrow else styles[it].flexShrink * widths[it] }
    val total = weights.sum()
    var allocated = 0
    return row.mapIndexed { at, index ->
        val adjusted = if (total <= 0f) {
            widths[index]
        } else {
            val change = (extra * weights[at] / total).roundToInt()
            widths[index] + change
        }
        adjusted.coerceIn(0, (available - allocated).coerceAtLeast(0)).also { allocated += it }
    }
}

@Composable
private fun ExploreControl(
    kind: ExploreKind,
    value: String,
    modifier: Modifier,
    onOpen: (ExploreKind) -> Unit,
    onAction: (ExploreKind) -> Unit,
    onValueChange: (ExploreKind, String) -> Unit,
) {
    when (kind.type) {
        "text" -> FilledTextField(
            value = value,
            onValueChange = { onValueChange(kind, it) },
            modifier = modifier,
            hint = kind.displayTitle,
            singleLine = true,
            leadingIcon = kind.icon?.let { icon -> { ExploreKindIcon(icon) } },
        )

        "select" -> ExploreSelector(kind, value, modifier, onValueChange)

        "toggle" -> ExploreKindButton(
            kind,
            if (kind.style.justifySelf == "right") kind.displayTitle + value else value + kind.displayTitle,
            modifier,
            onClick = {
                val index = kind.chars.indexOf(value)
                kind.chars.getOrNull((index + 1).mod(kind.chars.size.coerceAtLeast(1)))?.let { onValueChange(kind, it) }
            },
            enabled = kind.chars.isNotEmpty(),
        )

        "button" -> ExploreKindButton(kind, kind.displayTitle, modifier, onClick = { onAction(kind) })

        "url" -> if (kind.isLink) {
            ExploreKindButton(kind, kind.displayTitle, modifier, onClick = { onOpen(kind) })
        } else {
            ExploreKindLabel(kind, kind.displayTitle, modifier.padding(top = 8.dp, bottom = 4.dp), heading = true)
        }

        else -> Text("此分类暂不可用", modifier.padding(8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ExploreKindButton(
    kind: ExploreKind,
    title: String,
    modifier: Modifier,
    onClick: () -> Unit,
    enabled: Boolean = true,
    trailingIcon: ShenIcon? = null,
) {
    val colors = MaterialTheme.colorScheme
    val background = if (enabled && !kind.isLink) colors.surfaceContainerHighest else colors.surfaceContainerHigh
    val text = if (enabled) colors.onSurface else colors.onSurfaceVariant
    Box(
        modifier.heightIn(min = 48.dp).clip(MaterialTheme.shapes.medium)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides text) {
            ExploreKindLabel(
                kind,
                title,
                Modifier.fillMaxWidth().heightIn(min = 36.dp)
                    .background(background, MaterialTheme.shapes.medium).padding(horizontal = 7.dp, vertical = 4.dp),
                trailingIcon = trailingIcon,
            )
        }
    }
}

@Composable
private fun ExploreKindLabel(
    kind: ExploreKind,
    title: String,
    modifier: Modifier,
    heading: Boolean = false,
    trailingIcon: ShenIcon? = null,
) {
    val arrangement = when (kind.style.justifySelf) {
        "flex_start", "left" -> Arrangement.Start
        "flex_end", "right" -> Arrangement.End
        else -> if (heading) Arrangement.Start else Arrangement.Center
    }
    Row(modifier, horizontalArrangement = arrangement, verticalAlignment = Alignment.CenterVertically) {
        kind.icon?.let { ExploreKindIcon(it, gap = true) }
        Text(
            title,
            Modifier.weight(1f, fill = false),
            style = if (heading) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelLarge,
            maxLines = if (heading) 3 else 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = when (arrangement) {
                Arrangement.Start -> TextAlign.Start
                Arrangement.End -> TextAlign.End
                else -> TextAlign.Center
            },
        )
        trailingIcon?.let { ShenIcon(it, null, Modifier.padding(start = 4.dp).size(12.dp)) }
    }
}

@Composable
private fun ExploreKindIcon(value: String, gap: Boolean = false) {
    val icon = remember(value) { ShenIcon.entries.firstOrNull { it.name.equals(value, ignoreCase = true) } }
    val spacing = if (gap) Modifier.padding(end = 4.dp) else Modifier
    if (icon != null) {
        ShenIcon(icon, null, spacing.size(14.dp))
    } else if (value.length <= MAXIMUM_EMOJI_LENGTH && value.none { it.isLetter() || it.isWhitespace() } &&
        value.codePoints().anyMatch { Character.getType(it) == Character.OTHER_SYMBOL.toInt() }
    ) {
        Text(value, spacing.clearAndSetSemantics {}, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

@Composable
private fun ExploreSelector(
    kind: ExploreKind,
    value: String,
    modifier: Modifier,
    onValueChange: (ExploreKind, String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        ExploreKindButton(
            kind,
            "${kind.displayTitle}：$value",
            Modifier.fillMaxWidth(),
            onClick = { expanded = true },
            enabled = kind.chars.isNotEmpty(),
            trailingIcon = ShenIcon.DOWN,
        )
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            kind.chars.forEach { option ->
                ShenDropdownMenuItem(text = { Text(option) }, onClick = {
                    expanded = false
                    onValueChange(kind, option)
                })
            }
        }
    }
}
