package io.shenread.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.FilledTonalButton
import io.shenread.core.ui.component.SettingsFormSection

@Composable
internal fun SettingsBlock(
    title: String,
    description: String? = null,
    dividerAfter: Boolean = true,
    topPadding: Dp? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val body: @Composable ColumnScope.() -> Unit = {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            description?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            content()
        }
    }
    if (topPadding == null) {
        SettingsFormSection(title, dividerAfter, content = body)
    } else {
        SettingsFormSection(title, dividerAfter, topPadding = topPadding, content = body)
    }
}

@Composable
internal fun SettingsAction(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    primary: Boolean = false,
    modifier: Modifier = Modifier,
    fillWidth: Boolean = true,
    labelColor: Color = Color.Unspecified,
) {
    val shape = MaterialTheme.shapes.small
    val padding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
    val target = if (fillWidth) modifier.fillMaxWidth() else modifier
    if (primary) {
        Button(onClick, target, enabled = enabled, shape = shape, contentPadding = padding) {
            Text(label)
        }
    } else {
        FilledTonalButton(
            onClick,
            target,
            enabled = enabled,
            shape = shape,
            contentPadding = padding,
        ) {
            Text(label, color = labelColor)
        }
    }
}
