package io.shenread.feature.bookshelf.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton

@Composable
internal fun LibraryArchiveDialog(viewModel: LibraryViewModel) {
    val archive by viewModel.archive.collectAsStateWithLifecycle()
    val value = archive ?: return
    var selected by remember(value.first) { mutableStateOf(emptySet<String>()) }
    ShenDialog(onDismissRequest = viewModel::dismissArchive, title = { Text("选择压缩包内图书") }, text = {
        Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
            TextButton(onClick = {
                selected =
                    if (selected.size == value.second.size) emptySet() else value.second.toSet()
            }) {
                Text("全选 / 取消全选")
            }
            value.second.forEach { name ->
                LibraryCheck(name, name in selected) {
                    selected = if (it) selected + name else selected - name
                }
            }
        }
    }, confirmButton = {
        Button(onClick = { viewModel.selectArchive(selected) }, enabled = selected.isNotEmpty()) {
            Text("导入 ${selected.size} 本")
        }
    }, dismissButton = { TextButton(onClick = viewModel::dismissArchive) { Text("稍后处理") } })
}
