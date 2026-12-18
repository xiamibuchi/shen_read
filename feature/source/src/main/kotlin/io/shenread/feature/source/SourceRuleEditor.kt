package io.shenread.feature.source

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import kotlinx.serialization.json.JsonObject

private data class SourceDraftValidation(val node: JsonObject?, val error: String?) {
    val canSave: Boolean get() = node != null && error == null
}

private fun validateSourceDraft(json: String): SourceDraftValidation {
    val parsed = runCatching { SourceEditorDraft.parse(json) }
    val node = parsed.getOrNull()
    val failure = parsed.exceptionOrNull() ?: node?.let {
        runCatching { SourceEditorDraft.validateSections(it) }.exceptionOrNull()
    }
    return SourceDraftValidation(node, failure?.let { SourceEditorDraft.errorLocation(json, it) })
}

@Composable
internal fun SourceRuleEditor(editor: SourceEditor, vm: SourceViewModel) {
    var json by remember(editor) { mutableStateOf(editor.json) }
    var section by remember(editor) {
        mutableStateOf(if (editor.json.isBlank()) SourceEditorSection.JSON else SourceEditorSection.BASIC)
    }
    var showHelp by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }
    val busy by vm.busy.collectAsStateWithLifecycle()
    val running by vm.draftRunning.collectAsStateWithLifecycle()
    val error by vm.operationError.collectAsStateWithLifecycle()
    val validation = remember(json) { validateSourceDraft(json) }
    fun change(action: () -> String) {
        runCatching(action).onSuccess {
            json = it
            localError = null
        }
            .onFailure { localError = SourceEditorDraft.errorLocation(json, it) }
    }
    ShenDialog(
        onDismissRequest = vm::closeEditor,
        title = { Text(if (editor.creating) "新建书源" else "编辑／替换书源规则") },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!editor.creating) Text("书源标识：${editor.url}", style = MaterialTheme.typography.labelSmall)
                SourceActionMenu(
                    section.label,
                    SourceEditorSection.entries.map { entry ->
                        entry.label to
                            { section = entry }
                    },
                )
                SourceEditorSectionContent(
                    json,
                    validation.node,
                    section,
                    editor.creating,
                    !busy && !running,
                    {
                        json = it
                        localError = null
                    },
                    { target, key, value -> change { SourceEditorDraft.update(json, target, key, value) } },
                )
                SourceEditorActions(
                    section,
                    !busy && !running,
                    showHelp,
                    { showHelp = !showHelp },
                    { change { SourceEditorDraft.format(json) } },
                    { jsonPath -> change { SourceEditorDraft.template(json, section, jsonPath) } },
                )
                SourceEditorExtras(json, section, vm, showHelp)
                Text(
                    if (editor.creating) {
                        "填写新的唯一标识后保存；不会覆盖已有书源。"
                    } else {
                        "保存会更新规则并保留启停状态。未编辑的字段会保留。"
                    },
                    style = MaterialTheme.typography.labelSmall,
                )
                (validation.error ?: localError)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy && !running && validation.canSave && localError == null,
                onClick = { vm.saveEditor(json) },
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = vm::closeEditor) { Text("取消") } },
    )
}

@Composable
private fun SourceEditorExtras(json: String, section: SourceEditorSection, vm: SourceViewModel, showHelp: Boolean) {
    var showDebug by remember { mutableStateOf(false) }
    if (showHelp) SourceRuleHelp()
    TextButton(onClick = { showDebug = !showDebug }) {
        Text(if (showDebug) "收起草稿试跑" else "试跑草稿")
    }
    if (showDebug) SourceDraftDebugPanel(json, section.stage, vm)
}
