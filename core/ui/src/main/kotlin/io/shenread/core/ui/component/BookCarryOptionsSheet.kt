package io.shenread.core.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.EdgeToEdgeSheet
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.BookCarryOptions

/** The full carry selection is shared by import conflicts and source migration flows. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookCarryOptionsSheet(
    show: Boolean,
    initial: BookCarryOptions = BookCarryOptions(),
    onDismiss: () -> Unit,
    onConfirm: (BookCarryOptions) -> Unit,
) {
    if (!show) return
    var options by remember(show) { mutableStateOf(initial) }
    EdgeToEdgeSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text("要携带的数据")
            Text("共存只复制勾选的整理信息，不复制阅读时长或书签位置。")
            Option("分组", options.group) { options = options.copy(group = it) }
            Option("自定义封面", options.customCover) { options = options.copy(customCover = it) }
            Option("书名", options.name) { options = options.copy(name = it) }
            Option("作者", options.author) { options = options.copy(author = it) }
            Option("简介／备注", options.intro) { options = options.copy(intro = it) }
            Option("分类／标签", options.tags) { options = options.copy(tags = it) }
            Button(onClick = { onConfirm(options) }, modifier = Modifier.fillMaxWidth()) { Text("确认携带") }
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("取消") }
        }
    }
}

@Composable
private fun Option(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    androidx.compose.foundation.layout.Row(
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Checkbox(checked, onChange)
        Text(label)
    }
}
