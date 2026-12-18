package io.shenread.core.designsystem.component

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.theme.ShenTheme
import androidx.compose.material3.Card as MaterialCard
import androidx.compose.material3.FilterChip as MaterialFilterChip

/** Borderless panels share a single surface, shape and zero elevation. */
@Composable
fun Card(
    modifier: Modifier = Modifier,
    containerColor: Color = ShenTheme.colors.surface,
    content: @Composable ColumnScope.() -> Unit,
) {
    MaterialCard(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = containerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        content = content,
    )
}

@Composable
fun FilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    compact: Boolean = false,
) {
    val c = ShenTheme.colors
    MaterialFilterChip(
        selected = selected,
        onClick = onClick,
        label = label,
        modifier = if (compact) modifier else modifier.heightIn(min = 48.dp),
        enabled = enabled,
        shape = MaterialTheme.shapes.small,
        border = null,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = c.surface,
            labelColor = c.textSecondary,
            selectedContainerColor = c.primarySoft,
            selectedLabelColor = c.onPrimarySoft,
            disabledContainerColor = c.disabledBg,
            disabledLabelColor = c.disabledText,
            disabledSelectedContainerColor = c.disabledBg,
        ),
        leadingIcon = if (selected) ({ Text("✓", Modifier.clearAndSetSemantics {}) }) else null,
    )
}
