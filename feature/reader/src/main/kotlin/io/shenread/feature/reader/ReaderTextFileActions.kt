package io.shenread.feature.reader

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.*
import androidx.compose.runtime.*
import io.shenread.core.designsystem.component.DropdownMenu
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.TextButton

/** Book-specific file tools are separate from global appearance. */
@Composable
internal fun ColumnScope.ReaderTextFileActions(
    reader: ReaderViewModel,
    local: Boolean,
    dismiss: () -> Unit,
    replaceRules: () -> Unit,
) {
    val original = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { reader.replaceOriginal(it.toString()) }
    }
    val backup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        uri?.let { reader.exportBackup(it.toString()) }
    }
    HorizontalDivider()
    if (!local) {
        TextButton(onClick = {
            dismiss()
            replaceRules()
        }) { Text("替换规则") }
    }
    if (local) {
        TextButton(onClick = {
            dismiss()
            reader.openEncoding()
        }) { Text("文本编码") }
        TextButton(onClick = {
            dismiss()
            original.launch(arrayOf("text/plain", "*/*"))
        }) { Text("更新原文件") }
        TextButton(onClick = {
            dismiss()
            backup.launch("本地书籍.shenreadtxt")
        }) { Text("备份本地书（含正文和标注）") }
        ReaderRebuildToc(reader, dismiss)
    }
}

@Composable
private fun ReaderRebuildToc(reader: ReaderViewModel, dismiss: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick = { expanded = true }) { Text("重建目录") }
    DropdownMenu(expanded, { expanded = false }) {
        listOf(
            "自动" to "AUTO",
            "全文（不分章）" to "WHOLE",
            "第几章/回/卷" to "CHINESE",
            "Chapter" to "ENGLISH",
            "数字标题" to "NUMBERED",
        )
            .forEach { (label, rule) ->
                ShenDropdownMenuItem(text = { Text(label) }, onClick = {
                    expanded = false
                    dismiss()
                    reader.previewToc(rule)
                })
            }
    }
}
