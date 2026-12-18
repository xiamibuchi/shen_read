package io.shenread.feature.source

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.Switch
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.editor.CodeEditorField
import io.shenread.core.editor.EditorLanguage
import io.shenread.core.model.book.BookType
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@Composable
internal fun SourceEditorSectionContent(
    json: String,
    node: JsonObject?,
    section: SourceEditorSection,
    creating: Boolean,
    enabled: Boolean,
    onJson: (String) -> Unit,
    onChange: (SourceEditorSection, String, String) -> Unit,
) {
    if (section == SourceEditorSection.JSON) {
        CodeEditorField(
            json,
            onJson,
            enabled = enabled,
            label = "单个书源 JSON 对象",
            language = EditorLanguage.JSON,
            completions = sourceEditorCompletions(SourceSyntax.JSON),
            modifier = Modifier.fillMaxWidth(),
        )
        return
    }
    if (node == null) {
        Text("请切换到完整 JSON 修正格式，修正后可继续使用字段表单。")
        return
    }
    val parsed = runCatching { SourceEditorDraft.fields(node, section) }
    val fields = parsed.getOrNull()
    if (fields == null) {
        Text(parsed.exceptionOrNull()?.message.orEmpty(), color = MaterialTheme.colorScheme.error)
        return
    }
    if (section == SourceEditorSection.BASIC) {
        if (creating) {
            SourceFieldInput("bookSourceUrl · 唯一书源标识", fieldText(node["bookSourceUrl"]), enabled) {
                onChange(section, "bookSourceUrl", it)
            }
        }
        SourceActionMenu(
            "类型：${BookType.fromSource(fieldText(node["bookSourceType"]).toIntOrNull() ?: 0).label}",
            BookType.entries.map { type ->
                type.label to
                    { onChange(section, "bookSourceType", type.sourceValue.toString()) }
            },
            enabled,
        )
        SourceBooleanField("启用发现", fieldText(node["enabledExplore"]) != "false", enabled) {
            onChange(section, "enabledExplore", it.toString())
        }
    }
    if (section == SourceEditorSection.NETWORK) {
        SourceBooleanField("自动保存 Cookie", fieldText(node["enabledCookieJar"]) != "false", enabled) {
            onChange(section, "enabledCookieJar", it.toString())
        }
    }
    val address = when (section) {
        SourceEditorSection.SEARCH -> "searchUrl" to "搜索地址（支持 {{key}} / {{page}}）"
        SourceEditorSection.EXPLORE -> "exploreUrl" to "发现分类声明／脚本"
        else -> null
    }
    address?.let { (key, label) ->
        SourceFieldInput("$key · $label", fieldText(node[key]), enabled, sourceFieldSyntax(section, key)) {
            onChange(SourceEditorSection.BASIC, key, it)
        }
    }
    sourceEditorFields(section).forEach { field ->
        SourceFieldInput(
            "${field.key} · ${field.label}",
            fieldText(fields[field.key]),
            enabled,
            sourceFieldSyntax(section, field.key),
        ) {
            onChange(section, field.key, it)
        }
    }
}

@Composable
private fun SourceBooleanField(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked, onChange, enabled = enabled)
    }
}

@Composable
internal fun SourceFieldInput(
    label: String,
    value: String,
    enabled: Boolean,
    syntax: SourceSyntax = SourceSyntax.PLAIN,
    onChange: (String) -> Unit,
) {
    if (syntax != SourceSyntax.PLAIN) {
        CodeEditorField(
            value,
            onChange,
            label,
            language = syntax.editorLanguage(),
            enabled = enabled,
            completions = sourceEditorCompletions(syntax),
        )
        return
    }
    Text(label, Modifier.padding(top = 8.dp, bottom = 4.dp), style = MaterialTheme.typography.labelMedium)
    FilledTextField(
        value,
        onChange,
        enabled = enabled,
        hint = label,
        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        modifier = Modifier.fillMaxWidth().heightIn(max = 200.dp),
    )
}

private fun fieldText(value: JsonElement?): String = when (value) {
    null, JsonNull -> ""
    is JsonPrimitive -> value.content
    else -> value.toString()
}

@Composable
internal fun SourceEditorActions(
    section: SourceEditorSection,
    enabled: Boolean,
    showHelp: Boolean,
    onHelp: () -> Unit,
    onFormat: () -> Unit,
    onTemplate: (Boolean) -> Unit,
) {
    FlowRow {
        TextButton(onClick = onFormat, enabled = enabled) { Text("格式化 JSON") }
        if (section.path != null) {
            SourceActionMenu(
                "填入空字段示例",
                listOf(
                    "HTML / CSS 示例" to { onTemplate(false) },
                    "JSONPath 示例" to { onTemplate(true) },
                ),
                enabled,
            )
        }
        TextButton(onClick = onHelp) { Text(if (showHelp) "收起规则帮助" else "规则帮助") }
    }
}

@Composable
internal fun SourceRuleHelp() {
    Column {
        Text("规则与试跑", style = MaterialTheme.typography.titleSmall)
        Text("代码字段可展开编辑，支持搜索、撤销、语言高亮与 JSON 错误定位。脚本字段按 JavaScript 编辑。")
        Text("先选择列表节点，再为每个节点填写书名、地址等子规则。HTML 示例：class.book、a@text、a@href；JSONPath 示例：$.data[*]、$.name。")
        Text("JavaScript 使用 @js: 前缀；替换可使用 ##正则##替换。目录、正文下一页字段用于分页地址；不分页时留空。")
        Text("示例只填入空字段，已有规则及未知字段会保留。请按网站实际结构修改；示例本身不是可用书源。")
        Text("试跑搜索时填关键词；发现、详情、目录、正文填对应页面地址。自定义规则可填 HTML／JSON 测试内容，查看中间提取结果。")
    }
}
