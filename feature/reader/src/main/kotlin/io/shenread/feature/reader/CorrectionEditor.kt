package io.shenread.feature.reader

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.OutlinedTextField
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.ui.component.CorrectedBookExport

@Composable
internal fun CorrectionEditor(controller: CorrectionController) {
    val draft by controller.draft.collectAsStateWithLifecycle()
    val busy by controller.busy.collectAsStateWithLifecycle()
    val error by controller.error.collectAsStateWithLifecycle()
    val snapshot = draft ?: return
    var values by rememberSaveable(snapshot) { mutableStateOf(snapshot.parts.map { it.text }) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val changed = values != snapshot.parts.map { it.text }
    val dismiss = {
        if (!busy) {
            if (changed) confirmDiscard = true else controller.dismiss()
        }
    }
    Dialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
    ) {
        BackHandler(onBack = dismiss)
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = dismiss, enabled = !busy) { Text("取消") }
                    TextButton(
                        onClick = controller::undoInEditor,
                        enabled = !busy && !changed,
                        modifier = Modifier.testTag("correction-undo"),
                    ) { Text("撤销校订") }
                    TextButton(onClick = { controller.save(values) }, enabled = !busy && changed) { Text("保存并继续阅读") }
                }
                Text(snapshot.title, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium)
                Text(
                    "编辑原始正文，保留导入原件。EPUB 按段编辑并保留内嵌格式。",
                    Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
                io.shenread.core.designsystem.component.StableLinearProgress(busy)
                error?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
                LazyColumn(
                    Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    itemsIndexed(snapshot.parts, key = { _, part -> part.key }) { index, _ ->
                        OutlinedTextField(
                            value = values[index],
                            onValueChange = { value ->
                                values = values.toMutableList().also { it[index] = value }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy,
                            minLines = 2,
                            label = { Text(if (snapshot.parts.size == 1) "正文" else "段落 " + (index + 1)) },
                        )
                    }
                }
            }
        }
        if (confirmDiscard) {
            ShenDialog(
                onDismissRequest = { confirmDiscard = false },
                title = { Text("放弃未保存的修改？") },
                confirmButton = { TextButton(onClick = { controller.dismiss() }) { Text("放弃修改") } },
                dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("继续编辑") } },
            )
        }
    }
}

@Composable
internal fun rememberCorrectedExport(epub: Boolean, name: String, export: (String) -> Unit): CorrectedBookExport {
    val fileName = name + if (epub) "_校订版.epub" else "_校订版.txt"
    val launcher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument(if (epub) "application/epub+zip" else "text/plain"),
        ) { uri ->
            uri?.let { export(it.toString()) }
        }
    return CorrectedBookExport(fileName) { launcher.launch(fileName) }
}
