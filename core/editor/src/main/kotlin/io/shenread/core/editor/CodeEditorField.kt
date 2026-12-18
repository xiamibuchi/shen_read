package io.shenread.core.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.shenread.core.designsystem.component.DropdownMenu
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.TextButton
import org.json.JSONObject

/** Explicit apply keeps IME composition and large documents inside a single editor session. */
@Composable
fun CodeEditorField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    language: EditorLanguage = EditorLanguage.AUTO,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    completions: List<EditorCompletion> = emptyList(),
) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        SelectionContainer {
            Text(
                remember(value) { editorPreview(value) },
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                maxLines = 4,
            )
        }
        TextButton(onClick = { open = true }, enabled = enabled) {
            Text(if (readOnly) "查看／搜索" else "编辑 · ${language.label}")
        }
    }
    if (open) {
        CodeEditorDialog(value, label, language, readOnly, completions, { open = false }) {
            onValueChange(it)
            open = false
        }
    }
}

@Composable
@Suppress("LongMethod", "CyclomaticComplexMethod", "CognitiveComplexMethod") // One editor session and its toolbar.
private fun CodeEditorDialog(
    initial: String,
    label: String,
    language: EditorLanguage,
    readOnly: Boolean,
    completions: List<EditorCompletion>,
    close: () -> Unit,
    save: (String) -> Unit,
) {
    var view by remember { mutableStateOf<EditorWebView?>(null) }
    var dirty by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("正在载入编辑器…") }
    var activeLanguage by remember { mutableStateOf(language) }
    var languageMenu by remember { mutableStateOf(false) }
    val colors = editorColors()
    val back = { if (dirty && !readOnly) discard = true else close() }
    Dialog(
        onDismissRequest = back,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        BackHandler { back() }
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
                Text(
                    label,
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.titleMedium,
                )
                FlowRow(Modifier.padding(horizontal = 8.dp)) {
                    TextButton(onClick = back, enabled = !saving) { Text(if (readOnly) "关闭" else "取消") }
                    if (!readOnly) {
                        TextButton(onClick = {
                            saving = true
                            view?.command("save")
                        }, enabled = ready && !saving) { Text(if (saving) "保存中…" else "保存修改") }
                    }
                    TextButton(onClick = { view?.command("search") }, enabled = ready && !saving) {
                        Text(if (readOnly) "搜索" else "搜索／替换")
                    }
                    Column {
                        TextButton(onClick = {
                            languageMenu = true
                        }, enabled = ready && !saving) { Text(activeLanguage.label) }
                        DropdownMenu(languageMenu, { languageMenu = false }) {
                            EditorLanguage.entries.forEach { choice ->
                                ShenDropdownMenuItem(text = { Text(choice.label) }, onClick = {
                                    view?.command("language", choice.id)
                                    languageMenu = false
                                })
                            }
                        }
                    }
                    if (!readOnly) {
                        listOf(
                            "撤销" to "undo",
                            "重做" to "redo",
                            "补全" to "complete",
                            "格式化" to "format",
                        ).filter {
                            it.second != "format" || activeLanguage == EditorLanguage.JSON
                        }.forEach { (title, action) ->
                            TextButton(onClick = { view?.command(action) }, enabled = ready && !saving) { Text(title) }
                        }
                    }
                    TextButton(onClick = { view?.command("error") }, enabled = ready && !saving) { Text("下一处错误") }
                }
                if (dirty) {
                    Text("未保存修改", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelSmall)
                }
                if (notice.isNotBlank()) {
                    Text(
                        notice,
                        Modifier.padding(horizontal = 16.dp),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                AndroidView(
                    factory = { context ->
                        EditorWebView(
                            context, initial, language, label, readOnly, completions, colors,
                            onEvent = { type, message ->
                                when (type) {
                                    "ready" -> {
                                        ready = true
                                        activeLanguage = EditorLanguage.entries.find { it.id == message } ?: language
                                        notice = if (readOnly) "只读" else "修改后点「保存修改」应用到表单。"
                                    }

                                    "language" ->
                                        activeLanguage =
                                            EditorLanguage.entries.find { it.id == message } ?: language

                                    "changed", "status" -> dirty = message == "true"

                                    "busy" -> saving = message == "true"

                                    "notice" -> {
                                        notice = message
                                        saving = false
                                    }

                                    "diagnostics" -> notice = message
                                }
                            },
                            onSnapshot = save,
                        ).also { view = it }
                    },
                    update = { it.appearance(colors) },
                    onRelease = { it.destroy() },
                    modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds(),
                )
            }
        }
    }
    if (discard) {
        ShenDialog(
            onDismissRequest = { discard = false },
            title = { Text("放弃编辑？") },
            text = { Text("尚未保存到表单的修改将丢失。") },
            confirmButton = { TextButton(onClick = close) { Text("放弃") } },
            dismissButton = { TextButton(onClick = { discard = false }) { Text("继续编辑") } },
        )
    }
}

@Composable
private fun editorColors(): JSONObject {
    val colors = MaterialTheme.colorScheme
    fun hex(color: Color) = "#%06x".format(color.toArgb() and RGB_MASK)
    return JSONObject().put("background", hex(colors.background)).put("foreground", hex(colors.onBackground))
        .put("primary", hex(colors.primary)).put("secondary", hex(colors.onSurfaceVariant))
        .put("surface", hex(colors.surfaceVariant)).put("selection", hex(colors.secondaryContainer))
        .put("dark", colors.background.luminance() < DARK_BACKGROUND_THRESHOLD)
}

private const val RGB_MASK = 0xffffff
private const val DARK_BACKGROUND_THRESHOLD = 0.5f
