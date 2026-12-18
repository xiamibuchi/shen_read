package io.shenread.core.ui.component

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.DropdownMenu
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.TextButton

@Composable
fun ReaderTranslationServiceDialog(
    useGoogle: () -> Unit,
    openSettings: (() -> Unit)?,
    dismiss: () -> Unit,
    description: String,
) {
    ShenDialog(
        onDismissRequest = dismiss,
        title = { Text("选择翻译服务") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(description)
                if (openSettings != null) {
                    TextButton(onClick = openSettings) { Text("配置其他翻译服务") }
                }
            }
        },
        confirmButton = { TextButton(onClick = useGoogle) { Text("使用 Google 翻译") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

@Composable
fun TranslationLanguagePicker(label: String, code: String, options: Map<String, String>, select: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }, modifier = Modifier.testTag("reader-translation-language-$label")) {
            Text("$label：${options[code] ?: code}")
        }
        DropdownMenu(expanded, { expanded = false }) {
            (if (code in options) options else mapOf(code to code) + options).forEach { (value, name) ->
                ShenDropdownMenuItem(
                    text = { Text(name) },
                    onClick = {
                        expanded = false
                        select(value)
                    },
                )
            }
        }
    }
}
