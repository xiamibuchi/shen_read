package io.shenread.feature.bookshelf

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.TextButton

@Composable
internal fun ShelfSelectionButtons(onInvert: () -> Unit, onRange: () -> Unit, onAll: () -> Unit) {
    Row {
        TextButton(onClick = onInvert, modifier = Modifier.width(48.dp), contentPadding = PaddingValues(2.dp)) {
            Text("反选")
        }
        TextButton(
            onClick = onRange,
            modifier = Modifier.width(48.dp),
            contentPadding = PaddingValues(2.dp),
        ) {
            Text("区间")
        }
        TextButton(onClick = onAll, modifier = Modifier.width(48.dp), contentPadding = PaddingValues(2.dp)) {
            Text("全选")
        }
    }
}
