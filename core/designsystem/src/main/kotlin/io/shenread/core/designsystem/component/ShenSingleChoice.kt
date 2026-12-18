package io.shenread.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.shenread.core.designsystem.theme.ShenTheme

private val SelectedChoiceWeight = FontWeight(650)

/** An option in a segmented control. The filled surface and label indicate selection. */
@Composable
fun ShenSegmentOption(label: String, selected: Boolean, onSelect: () -> Unit, modifier: Modifier = Modifier) {
    SingleChoiceSurface(selected, onSelect, modifier, enabled = true, card = false) {
        Box(Modifier.fillMaxWidth().padding(4.dp), contentAlignment = Alignment.Center) {
            ChoiceLabel(label, selected)
        }
    }
}

@Composable
fun ShenCompactChoice(label: String, selected: Boolean, onSelect: () -> Unit, modifier: Modifier = Modifier) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val pressed by source.collectIsPressedAsState()
    val colors = ShenTheme.colors
    Box(
        modifier.widthIn(min = 48.dp).heightIn(min = 48.dp).selectable(
            selected = selected,
            interactionSource = source,
            indication = null,
            role = Role.RadioButton,
            onClick = onSelect,
        ),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = when {
                selected -> colors.primarySoft
                pressed -> colors.surfacePressed
                else -> androidx.compose.ui.graphics.Color.Transparent
            },
            contentColor = if (selected) colors.onPrimarySoft else colors.text,
            border = if (focused) BorderStroke(2.dp, colors.focusRing) else null,
        ) {
            Box(
                Modifier.widthIn(min = 48.dp).heightIn(min = 32.dp).padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) { ChoiceLabel(label, selected) }
        }
    }
}

/** A single choice whose preview and label share one touch target. */
@Composable
fun ShenChoiceCard(
    label: String,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    horizontal: Boolean = false,
    preview: @Composable () -> Unit,
) {
    SingleChoiceSurface(selected, onSelect, modifier.heightIn(min = 54.dp), enabled, card = true) {
        if (horizontal) {
            Row(
                Modifier.padding(6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                preview()
                ChoiceLabel(label, selected, TextAlign.Start, Modifier.weight(1f), card = true)
            }
        } else {
            Column(
                Modifier.padding(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                preview()
                ChoiceLabel(
                    label,
                    selected,
                    modifier = Modifier.padding(start = 2.dp, end = 2.dp, top = 4.dp, bottom = 1.dp),
                    card = true,
                )
            }
        }
    }
}

@Composable
private fun SingleChoiceSurface(
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    card: Boolean,
    content: @Composable () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val pressed by source.collectIsPressedAsState()
    val colors = ShenTheme.colors
    val border = when {
        focused -> BorderStroke(2.dp, colors.focusRing)
        card && selected -> BorderStroke(2.dp, colors.primary)
        card -> BorderStroke(1.dp, colors.divider)
        else -> null
    }
    val background = when {
        !enabled -> colors.disabledBg
        !card && selected -> colors.primarySoft
        pressed -> colors.surfacePressed
        else -> colors.surface
    }
    val foreground = when {
        !enabled -> colors.disabledText
        !card && selected -> colors.onPrimarySoft
        else -> colors.text
    }
    Surface(
        modifier.heightIn(min = 48.dp).selectable(
            selected = selected,
            interactionSource = source,
            indication = null,
            enabled = enabled,
            role = Role.RadioButton,
            onClick = onSelect,
        ),
        shape = if (card) MaterialTheme.shapes.small else RoundedCornerShape(5.dp),
        border = border,
        color = background,
        contentColor = foreground,
        content = content,
    )
}

@Composable
private fun ChoiceLabel(
    label: String,
    selected: Boolean,
    align: TextAlign = TextAlign.Center,
    modifier: Modifier = Modifier,
    card: Boolean = false,
) {
    Text(
        label,
        modifier,
        style = if (card) {
            MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp)
        } else {
            MaterialTheme.typography.bodyMedium
        },
        fontWeight = if (selected) SelectedChoiceWeight else FontWeight.Normal,
        textAlign = align,
    )
}
