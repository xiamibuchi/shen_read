package io.shenread.core.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.DropdownMenu
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.TextEncodings
import io.shenread.core.model.book.TxtPreview

@Composable
fun TextEncodingDialog(
    preview: TxtPreview?,
    encoding: String?,
    busy: Boolean,
    status: String?,
    error: String?,
    onEncoding: (String?) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ShenDialog(
        onDismissRequest = onCancel,
        title = { Text(if (preview == null) "导入 TXT" else "文本编码与预览") },
        text = {
            Column {
                io.shenread.core.designsystem.component.StableLinearProgress(busy)
                if (preview != null) {
                    Text(preview.fileName)
                    TextButton(onClick = { expanded = true }, enabled = !busy && !preview.isBackup) {
                        Text(if (encoding == null) "自动识别：${preview.charset}" else "编码：$encoding")
                    }
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        TextEncodings.choices.forEach { name ->
                            ShenDropdownMenuItem(text = { Text(name) }, onClick = {
                                expanded = false
                                onEncoding(name.takeUnless { it == "自动" })
                            })
                        }
                    }
                    Text(preview.warning.orEmpty())
                    Text(
                        preview.text,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
                    )
                }
                if (busy) Text(status ?: "正在处理")
                error?.let { Text(it) }
            }
        },
        confirmButton = {
            Button(onClick = onConfirm, enabled = preview != null && preview.text.isNotBlank() && !busy) {
                Text("确认")
            }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("取消") } },
    )
}
