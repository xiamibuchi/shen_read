package io.shenread.core.designsystem.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.theme.ShenTheme
import androidx.compose.material3.RadioButton as MaterialRadioButton
import androidx.compose.material3.Switch as MaterialSwitch

private const val INDETERMINATE_INSET = 0.25f
private const val INDETERMINATE_SIZE = 0.5f

enum class CheckboxVariant { Default, OnCover }

@Composable
fun Checkbox(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    variant: CheckboxVariant = CheckboxVariant.Default,
    interactionSource: MutableInteractionSource? = null,
) {
    TriStateCheckbox(
        if (checked) ToggleableState.On else ToggleableState.Off,
        onCheckedChange?.let { { it(!checked) } },
        modifier,
        enabled,
        variant,
        interactionSource,
    )
}

@Composable
fun TriStateCheckbox(
    state: ToggleableState,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    variant: CheckboxVariant = CheckboxVariant.Default,
    interactionSource: MutableInteractionSource? = null,
) {
    val checked = state == ToggleableState.On
    val c = ShenTheme.colors
    val palette = when (variant) {
        CheckboxVariant.Default -> CheckboxDefaults.colors(
            checkedColor = c.primary,
            uncheckedColor = c.border,
            checkmarkColor = if (enabled) c.onPrimary else c.disabledText,
            disabledCheckedColor = c.disabledBg,
            disabledUncheckedColor = c.disabledBorder,
            disabledIndeterminateColor = c.disabledBg,
        )

        CheckboxVariant.OnCover -> CheckboxDefaults.colors(uncheckedColor = c.onCoverImage)
    }
    val background by animateColorAsState(
        when {
            !enabled && checked -> palette.disabledCheckedBoxColor
            !enabled -> palette.disabledUncheckedBoxColor
            checked -> palette.checkedBoxColor
            else -> palette.uncheckedBoxColor
        },
        label = "checkbox background",
    )
    val border by animateColorAsState(
        when {
            !enabled && checked -> palette.disabledBorderColor
            !enabled -> palette.disabledUncheckedBorderColor
            checked -> palette.checkedBorderColor
            else -> palette.uncheckedBorderColor
        },
        label = "checkbox border",
    )
    val toggle = if (onClick != null) {
        Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).triStateToggleable(
            state = state,
            enabled = enabled,
            role = Role.Checkbox,
            interactionSource = interactionSource,
            indication = androidx.compose.foundation.LocalIndication.current,
            onClick = onClick,
        )
    } else {
        Modifier
    }
    Box(modifier.then(toggle), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(20.dp)) {
            val stroke = 1.5.dp.toPx()
            val radius = CornerRadius(5.dp.toPx())
            drawRoundRect(background, cornerRadius = radius)
            drawRoundRect(
                border,
                topLeft = Offset(stroke / 2, stroke / 2),
                size = Size(size.width - stroke, size.height - stroke),
                cornerRadius = CornerRadius((radius.x - stroke / 2).coerceAtLeast(0f)),
                style = Stroke(stroke),
            )
            if (state == ToggleableState.Indeterminate) {
                drawRoundRect(
                    if (enabled) palette.checkedBoxColor else palette.disabledCheckedBoxColor,
                    topLeft = Offset(size.width * INDETERMINATE_INSET, size.height * INDETERMINATE_INSET),
                    size = Size(size.width * INDETERMINATE_SIZE, size.height * INDETERMINATE_SIZE),
                    cornerRadius = CornerRadius(1.dp.toPx()),
                )
            } else if (checked) {
                val check = Path().apply {
                    moveTo(size.width * 0.23f, size.height * 0.51f)
                    lineTo(size.width * 0.43f, size.height * 0.70f)
                    lineTo(size.width * 0.78f, size.height * 0.32f)
                }
                drawPath(
                    check,
                    palette.checkedCheckmarkColor,
                    style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }
    }
}

@Composable
fun RadioButton(
    selected: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
) {
    val c = ShenTheme.colors
    MaterialRadioButton(
        selected,
        onClick,
        modifier,
        enabled,
        RadioButtonDefaults.colors(
            selectedColor = c.primary,
            unselectedColor = c.border,
            disabledSelectedColor = c.disabledText,
            disabledUnselectedColor = c.disabledBorder,
        ),
        interactionSource,
    )
}

@Composable
fun Switch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    thumbContent: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
) {
    val c = ShenTheme.colors
    MaterialSwitch(
        checked,
        onCheckedChange,
        modifier,
        thumbContent,
        enabled,
        SwitchDefaults.colors(
            checkedThumbColor = c.onPrimary,
            checkedTrackColor = c.primary,
            checkedBorderColor = c.primary,
            checkedIconColor = c.primary,
            uncheckedThumbColor = c.textSecondary,
            uncheckedTrackColor = c.surfaceHover,
            uncheckedBorderColor = c.border,
            uncheckedIconColor = c.surface,
            disabledCheckedThumbColor = c.disabledText,
            disabledCheckedTrackColor = c.disabledBg,
            disabledCheckedBorderColor = c.disabledBorder,
            disabledUncheckedThumbColor = c.disabledText,
            disabledUncheckedTrackColor = c.disabledBg,
            disabledUncheckedBorderColor = c.disabledBorder,
        ),
        interactionSource,
    )
}
