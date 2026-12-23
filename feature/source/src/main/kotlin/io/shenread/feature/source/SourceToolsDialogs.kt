package io.shenread.feature.source

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.data.source.SourceCheckOptions
import io.shenread.core.data.source.SourceStage
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.editor.CodeEditorField
import io.shenread.core.editor.EditorLanguage

@Composable
internal fun SourceToolsHost(vm: SourceToolsViewModel) {
    SourceDnsDialogs(vm)
    val target by vm.target.collectAsStateWithLifecycle()
    target?.let { current ->
        when (current.tool) {
            SourceTool.CHECK -> SourceCheckDialog(vm)
            SourceTool.DEBUG -> SourceDebugDialog(vm)
            SourceTool.COOKIES, SourceTool.VARIABLES -> SourceSessionDialog(vm, current.tool)
        }
    }
}

@Composable
private fun SourceSessionDialog(vm: SourceToolsViewModel, tool: SourceTool) {
    val draft by vm.draft.collectAsStateWithLifecycle()
    val running by vm.running.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val cookie = tool == SourceTool.COOKIES
    ShenDialog(
        onDismissRequest = vm::close,
        title = { Text(if (cookie) "Cookie 管理" else "变量管理") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                Text(
                    if (cookie) COOKIE_HINT else VARIABLE_HINT,
                    style = MaterialTheme.typography.bodySmall,
                )
                CodeEditorField(
                    draft,
                    { vm.draft.value = it },
                    label = if (cookie) "Cookie 内容" else "变量 JSON",
                    language = if (cookie) EditorLanguage.TEXT else EditorLanguage.JSON,
                    enabled = !running,
                )
                TextButton(enabled = !running, onClick = {
                    vm.draft.value = if (cookie) "" else "{}"
                }) { Text("清空待保存内容") }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { Button(enabled = !running, onClick = vm::saveSession) { Text("保存") } },
        dismissButton = { TextButton(onClick = vm::close) { Text("取消") } },
    )
}

private val COOKIE_HINT = """
    每行：请求 URL | Set-Cookie。
    只修改此书源的登录态；保存空内容会清除此源全部 Cookie。
""".trimIndent()
private val VARIABLE_HINT = """
    JSON 字符串映射。键 source 供 source.getVariable() 使用。
    其他键通过 @get:{键} 或 java.getVariable(键) 读取。
    保存为每次规则执行的初值。
""".trimIndent()

@Composable
private fun SourceCheckDialog(vm: SourceToolsViewModel) {
    var keyword by rememberSaveable { mutableStateOf("斗破苍穹") }
    var bookUrl by rememberSaveable { mutableStateOf("") }
    var timeout by rememberSaveable { mutableStateOf("20") }
    var stages by rememberSaveable { mutableStateOf(listOf("SEARCH", "INFO", "TOC", "CONTENT")) }
    var onlyFailed by rememberSaveable { mutableStateOf(false) }
    var useSourceKeyword by rememberSaveable { mutableStateOf(true) }
    var cleanup by rememberSaveable { mutableStateOf(true) }
    val running by vm.running.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val checks by vm.checks.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val history by vm.history.collectAsStateWithLifecycle()
    ShenDialog(onDismissRequest = vm::close, title = { Text("书源有效性检查") }, text = {
        Column(
            modifier = Modifier.heightIn(max = 480.dp).imePadding().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ToolInput("搜索关键词", keyword, !running) { keyword = it }
            PreviewOption("优先使用书源自带校验关键词", useSourceKeyword) {
                if (!running) useSourceKeyword = it
            }
            ToolInput("书籍地址（可选，跳过搜索时填写）", bookUrl, !running) { bookUrl = it }
            ToolInput("基础超时（1–120 秒）", timeout, !running) { timeout = it }
            PreviewOption("按清理规则校验", cleanup) { if (!running) cleanup = it }
            if (!cleanup) CheckStageOptions(stages, running) { stages = it }
            Text(
                "只检查选定书源，不会加入书架。正文优先检查已购或免费章节并跳过卷标题；资源型书源仅验证地址规则输出。备用解析诊断最多额外使用 12 秒。",
                style = MaterialTheme.typography.bodySmall,
            )
            if (progress.isNotBlank()) Text(progress)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            PreviewOption("仅显示失败书源", onlyFailed) { onlyFailed = it }
            FailedCheckActions(vm, checks, running) {
                SourceCheckOptions(
                    keyword,
                    bookUrl,
                    timeout.toLongOrNull() ?: 0,
                    stages.map { SourceStage.valueOf(it) }.toSet(),
                    useSourceKeyword,
                    cleanup,
                )
            }
            SourceCheckResults(checks, history, onlyFailed)
        }
    }, confirmButton = {
        if (running) {
            TextButton(onClick = vm::stop) { Text("停止") }
        } else {
            TextButton(onClick = {
                vm.check(
                    SourceCheckOptions(
                        keyword,
                        bookUrl,
                        timeout.toLongOrNull() ?: 0,
                        stages.map {
                            SourceStage.valueOf(it)
                        }.toSet(),
                        useSourceKeyword,
                        cleanup,
                    ),
                )
            }) { Text("开始检查") }
        }
    }, dismissButton = { TextButton(onClick = vm::close) { Text("关闭") } })
}

@Composable
private fun CheckStageOptions(stages: List<String>, running: Boolean, onChange: (List<String>) -> Unit) {
    FlowRow {
        SourceStage.entries.filter { it != SourceStage.RULE }.forEach { stage ->
            PreviewOption(stage.label, stage.name in stages) { selected ->
                if (!running) onChange(if (selected) stages + stage.name else stages - stage.name)
            }
        }
    }
}

@Composable
private fun FailedCheckActions(
    vm: SourceToolsViewModel,
    checks: List<io.shenread.core.data.source.SourceCheckResult>,
    running: Boolean,
    options: () -> SourceCheckOptions,
) {
    val canRetry = checks.any { check ->
        check.verdict?.let { it != io.shenread.core.data.source.SourceCleanupVerdict.USABLE }
            ?: check.results.any { it.status == "失败" }
    }
    if (!canRetry) return
    val canSelect = checks.any { check ->
        check.verdict?.let { it == io.shenread.core.data.source.SourceCleanupVerdict.UNUSABLE }
            ?: check.results.any { it.status == "失败" }
    }
    FlowRow {
        if (canSelect) {
            TextButton(enabled = !running, onClick = vm::selectFailed) { Text("选中失败项") }
        }
        TextButton(enabled = !running, onClick = { vm.check(options(), onlyFailed = true) }) { Text("重试未通过项") }
    }
}

@Composable
private fun SourceCheckResults(
    checks: List<io.shenread.core.data.source.SourceCheckResult>,
    history: String,
    onlyFailed: Boolean,
) {
    SelectionContainer {
        Column {
            checks.filter { !onlyFailed || it.results.any { result -> result.status == "失败" } }
                .forEach { result ->
                    Text(formatCheck(result), style = MaterialTheme.typography.bodySmall)
                }
            if (checks.isEmpty() &&
                history.isNotBlank()
            ) {
                Text("上次结果：\n$history", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun SourceDebugDialog(vm: SourceToolsViewModel) {
    var stageName by rememberSaveable { mutableStateOf("SEARCH") }
    var input by rememberSaveable { mutableStateOf("") }
    var rule by rememberSaveable { mutableStateOf("") }
    var payload by remember { mutableStateOf("") }
    var timeout by rememberSaveable { mutableStateOf("20") }
    val running by vm.running.collectAsStateWithLifecycle()
    val result by vm.debug.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    var section by rememberSaveable { mutableStateOf("规则输出") }
    val stage = SourceStage.valueOf(stageName)
    ShenDialog(onDismissRequest = vm::close, title = { Text("书源规则调试") }, text = {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SourceActionMenu(
                "阶段：${stage.label}",
                SourceStage.entries.map {
                    it.label to { stageName = it.name }
                },
                !running,
            )
            ToolInput(if (stage == SourceStage.SEARCH) "搜索关键词" else "请求 URL", input, !running) { input = it }
            ToolInput("超时（1–120 秒）", timeout, !running) { timeout = it }
            if (stage == SourceStage.RULE) {
                SourceFieldInput("待调试规则（支持 @js:）", rule, !running, SourceSyntax.RULE) { rule = it }
                CodeEditorField(
                    payload,
                    { payload = it },
                    label = "测试 HTML／JSON（可选，留空请求网址）",
                    enabled = !running,
                )
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (progress.isNotBlank()) Text(progress)
            result?.let { output ->
                SourceActionMenu(section, listOf("规则输出", "请求与脚本日志", "响应原文").map { it to { section = it } })
                CodeEditorField(
                    value =
                        when (section) {
                            "响应原文" -> output.response.ifBlank { "没有网络响应（可能使用了本地测试内容）" }
                            "请求与脚本日志" -> output.logs.joinToString("\n").ifBlank { "没有日志" }
                            else -> output.output
                        },
                    onValueChange = {},
                    label = section,
                    readOnly = true,
                )
                Text("显示上限 32000 字符；请求日志不记录请求头。脚本自行输出的信息会显示在日志中。", style = MaterialTheme.typography.labelSmall)
            }
        }
    }, confirmButton = {
        if (running) {
            TextButton(onClick = vm::stop) { Text("停止") }
        } else {
            TextButton(onClick = {
                vm.debug(DebugRequest(stage, input, rule, payload, timeout.toLongOrNull() ?: 0))
            }) { Text("运行调试") }
        }
    }, dismissButton = { TextButton(onClick = vm::close) { Text("关闭") } })
}

@Composable
private fun ToolInput(label: String, value: String, enabled: Boolean, onChange: (String) -> Unit) {
    FilledTextField(value, onChange, hint = label, enabled = enabled, modifier = Modifier.fillMaxWidth())
}

