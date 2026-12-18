@file:Suppress("MagicNumber")

package io.shenread.feature.reader

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.FilterChip

@Composable
internal fun <T> ReaderAppearanceChoices(
    title: String,
    options: List<T>,
    selected: T,
    label: (T) -> String,
    select: (T) -> Unit,
) {
    Column {
        Text(title)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { option ->
                FilterChip(selected == option, { select(option) }, label = { Text(label(option)) })
            }
        }
    }
}
