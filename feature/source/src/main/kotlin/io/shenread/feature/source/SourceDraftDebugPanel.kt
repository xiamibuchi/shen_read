package io.shenread.feature.source

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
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
import io.shenread.core.data.source.SourceDebugResult
import io.shenread.core.data.source.SourceStage
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.editor.CodeEditorField

@Composable
internal fun SourceDraftDebugPanel(json: String, defaultStage: SourceStage?, vm: SourceViewModel) {
    var stage by remember(defaultStage) { mutableStateOf(defaultStage ?: SourceStage.SEARCH) }
    var input by remember { mutableStateOf("") }
    var rule by remember { mutableStateOf("") }
    var payload by remember { mutableStateOf("") }
    var timeout by remember { mutableStateOf("20") }
    val running by vm.draftRunning.collectAsStateWithLifecycle()
    val result by vm.draftDebug.collectAsStateWithLifecycle()
    val error by vm.draftError.collectAsStateWithLifecycle()
    Column {
        Text("草稿试跑", style = MaterialTheme.typography.titleMedium)
        Text("使用当前草稿执行，不保存书源；使用此源的现有 Cookie 和变量。", style = MaterialTheme.typography.bodySmall)
        SourceActionMenu(
            "阶段：${stage.label}",
            SourceStage.entries.map { entry ->
                entry.label to { stage = entry }
            },
            !running,
        )
        SourceFieldInput(
            if (stage ==
                SourceStage.SEARCH
            ) {
                "搜索关键词"
            } else {
                "${stage.label}页面地址"
            },
            input,
            !running,
        ) { input = it }
        SourceFieldInput("超时（1–120 秒）", timeout, !running) { timeout = it }
        if (stage == SourceStage.RULE) {
            SourceFieldInput("待试跑规则", rule, !running, SourceSyntax.RULE) { rule = it }
            SourceFieldInput("测试 HTML / JSON（留空则请求页面）", payload, !running, SourceSyntax.AUTO) { payload = it }
        }
        FlowRow {
            if (running) {
                TextButton(onClick = vm::stopDraftDebug) { Text("停止试跑") }
            } else {
                TextButton(onClick = {
                    vm.debugDraft(json, DebugRequest(stage, input, rule, payload, timeout.toLongOrNull() ?: 0))
                }) { Text("开始试跑") }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        result?.let { SourceDraftDebugResult(it) }
    }
}

@Composable
private fun SourceDraftDebugResult(result: SourceDebugResult) {
    var section by remember { mutableStateOf("规则输出") }
    Text("上次试跑结果（修改后需重新试跑）", style = MaterialTheme.typography.labelSmall)
    SourceActionMenu(section, listOf("规则输出", "请求与脚本日志", "响应原文").map { label -> label to { section = label } })
    CodeEditorField(
        value =
            when (section) {
                "请求与脚本日志" -> result.logs.joinToString("\n").ifBlank { "没有日志" }
                "响应原文" -> result.response.ifBlank { "没有响应原文" }
                else -> result.output
            },
        onValueChange = {},
        label = section,
        readOnly = true,
    )
}
