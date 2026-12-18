package io.shenread.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.theme.ShenTheme
import androidx.compose.material3.Slider as MaterialSlider

/** Thin track and circular thumb; Material retains gestures, keyboard input and range semantics. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Slider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    variant: SliderVariant = SliderVariant.Default,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val c = ShenTheme.colors
    val colors = when (variant) {
        SliderVariant.Default -> SliderDefaults.colors(
            thumbColor = c.primary,
            activeTrackColor = c.primary,
            inactiveTrackColor = c.border,
            disabledThumbColor = c.disabledText,
            disabledActiveTrackColor = c.disabledText,
            disabledInactiveTrackColor = c.disabledBorder,
        )

        SliderVariant.Emphasized -> SliderDefaults.colors()

        SliderVariant.Muted -> {
            val foreground = MaterialTheme.colorScheme.onSurface
            SliderDefaults.colors(
                thumbColor = foreground.copy(alpha = .38f),
                activeTrackColor = foreground.copy(alpha = .12f),
                inactiveTrackColor = foreground.copy(alpha = .08f),
            )
        }
    }
    val state = remember(steps, valueRange) { SliderState(value, steps, valueRange) }
    state.value = value
    MaterialSlider(
        state = state,
        onValueChange = onValueChange,
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        onValueChangeFinished = onValueChangeFinished,
        colors = colors,
        interactionSource = interactionSource,
        thumb = {
            Box(
                Modifier.size(width = 20.dp, height = 48.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(20.dp).background(
                        if (enabled) colors.thumbColor else colors.disabledThumbColor,
                        CircleShape,
                    ),
                )
            }
        },
        track = {
            SliderDefaults.Track(
                sliderState = it,
                modifier = Modifier.height(4.dp),
                enabled = enabled,
                colors = colors,
                drawStopIndicator = null,
                drawTick = { _, _ -> },
                thumbTrackGapSize = 0.dp,
                trackInsideCornerSize = 0.dp,
            )
        },
    )
}
