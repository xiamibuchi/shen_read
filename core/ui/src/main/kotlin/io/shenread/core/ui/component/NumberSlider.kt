package io.shenread.core.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.Slider
import kotlin.math.roundToInt

/** A discrete numeric control shared by reading and download settings. */
@Composable
fun NumberSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    range: ClosedFloatingPointRange<Float>,
    step: Float,
    valueLabel: (Float) -> String,
    lowerLabel: String,
    upperLabel: String,
    modifier: Modifier = Modifier,
    tag: String? = null,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val count = ((range.endInclusive - range.start) / step).roundToInt()
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(valueLabel(value), style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(lowerLabel, style = MaterialTheme.typography.bodySmall)
            Text(upperLabel, style = MaterialTheme.typography.bodySmall)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = { raw ->
                val rounded = ((raw - range.start) / step).roundToInt() * step + range.start
                onValueChange(rounded.coerceIn(range.start, range.endInclusive))
            },
            modifier = if (tag == null) Modifier else Modifier.testTag(tag),
            onValueChangeFinished = onValueChangeFinished,
            valueRange = range,
            steps = (count - 1).coerceAtLeast(0),
        )
    }
}
