package io.shenread.core.designsystem.component

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Shared sheet entry point. The implementation can change without feature API changes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShenSheet(
    onDismissRequest: () -> Unit,
    showHandle: Boolean = true,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    EdgeToEdgeSheet(
        onDismissRequest = onDismissRequest,
        showHandle = showHandle,
    ) {
        if (title != null) {
            Text(
                title,
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 12.dp),
                style = MaterialTheme.typography.titleMedium,
            )
        }
        content()
    }
}
