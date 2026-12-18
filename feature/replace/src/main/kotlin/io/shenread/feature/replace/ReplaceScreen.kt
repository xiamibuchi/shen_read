package io.shenread.feature.replace

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenPageTopBar
import io.shenread.core.designsystem.component.Switch
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.editor.CodeEditorField
import io.shenread.core.editor.EditorLanguage
import io.shenread.core.model.settings.ReplaceRule
import io.shenread.core.ui.component.EmptyContent

/**
 * 替换规则管理。
 *
 * 规则按 id 顺序依次作用，所以列表顺序就是生效顺序。
 * 不提供拖拽排序：需要换序时删掉重建即可，不值得为此引入一套排序交互。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReplaceScreen(onBack: () -> Unit, modifier: Modifier = Modifier, viewModel: ReplaceViewModel = hiltViewModel()) {
    val rules by viewModel.rules.collectAsStateWithLifecycle()
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<ReplaceRule?>(null) }
    var creating by remember { mutableStateOf(false) }
    var showGroups by remember { mutableStateOf(false) }
    var showImport by remember { mutableStateOf(false) }
    var filterGroup by remember { mutableStateOf<String?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    ReplaceSideEffects(viewModel = viewModel, context = context, snackbarHostState = snackbarHostState)

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            ShenPageTopBar(
                title = "替换规则",
                onBack = onBack,
                actions = {
                    TextButton(onClick = { showGroups = true }) { Text("分组") }
                    TextButton(onClick = { showImport = true }) { Text("导入") }
                    TextButton(onClick = viewModel::export) { Text("导出") }
                    TextButton(onClick = { creating = true }) { Text("新增") }
                },
            )
        },
    ) { padding ->
        ReplaceContent(
            rules = rules,
            groups = groups,
            filterGroup = filterGroup,
            onFilterChange = { filterGroup = it },
            onToggle = viewModel::setEnabled,
            onEdit = { editing = it },
            onDelete = { viewModel.delete(it) },
            onCreate = { creating = true },
            modifier = Modifier.padding(padding),
        )
    }

    if (showGroups) {
        GroupManageDialog(
            groups = groups,
            onDismiss = { showGroups = false },
            onCreate = viewModel::createGroup,
            onRename = viewModel::renameGroup,
            onDelete = viewModel::deleteGroup,
        )
    }

    if (showImport) {
        ImportDialog(
            onDismiss = { showImport = false },
            onConfirm = {
                viewModel.import(it)
                showImport = false
            },
        )
    }

    if (creating || editing != null) {
        RuleDialog(
            initial = editing,
            onDismiss = {
                creating = false
                editing = null
            },
            onConfirm = { rule ->
                viewModel.save(rule)
                creating = false
                editing = null
            },
        )
    }
}

/**
 * 分组管理。
 *
 * 分组不是独立表，而是从规则的 `group` 字段派生的：
 * - 新建分组 = 把未分组的规则纳入（空分组存不下来，与旧版阅读器 一致）
 * - 重命名 = 批量改字段
 * - 删除 = 字段置空，**规则本身保留**
 */
@Composable
private fun GroupManageDialog(
    groups: List<Pair<String?, Int>>,
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
) {
    var newName by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<String?>(null) }
    var renameTo by remember { mutableStateOf("") }

    ShenDialog(
        onDismissRequest = onDismiss,
        title = { Text("分组管理") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                groups.forEach { (name, count) ->
                    if (name == null) return@forEach
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("$name（$count）", modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            renaming = name
                            renameTo = name
                        }) { Text("改名") }
                        TextButton(onClick = { onDelete(name) }) { Text("移除") }
                    }
                }
                FilledTextField(
                    value = if (renaming != null) renameTo else newName,
                    onValueChange = { if (renaming != null) renameTo = it else newName = it },
                    hint = if (renaming != null) "重命名为" else "新建分组（收拢未分组规则）",
                    singleLine = true,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (renaming != null) {
                        TextButton(onClick = {
                            renaming?.let { onRename(it, renameTo) }
                            renaming = null
                        }) { Text("确认改名") }
                        TextButton(onClick = { renaming = null }) { Text("取消") }
                    } else {
                        TextButton(onClick = {
                            onCreate(newName)
                            newName = ""
                        }) { Text("新建") }
                    }
                }
                Text(
                    text = "移除分组只把规则移出，不会删除规则；未分组计为「未分组」。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}

/** 导入：粘贴 JSON（兼容旧版导出的字段名）。 */
@Composable
private fun ImportDialog(onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    ShenDialog(
        onDismissRequest = onDismiss,
        title = { Text("导入替换规则") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "粘贴规则 JSON（数组或单条对象都行，兼容旧版阅读导出的文件）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                CodeEditorField(
                    value = text,
                    onValueChange = { text = it },
                    label = "规则 JSON",
                    language = EditorLanguage.JSON,
                )
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(text) }, enabled = text.isNotBlank()) { Text("导入") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/**
 * 实时预览：边写规则边看效果。
 *
 * 用 [LaunchedEffect] 而不是直接算：正则可能灾难性回溯，
 * 在组合期同步执行会把整帧卡住。`ReplacePreview` 内部还有 1 秒硬超时。
 */
@Composable
private fun RulePreview(pattern: String, replacement: String, isRegex: Boolean) {
    var sample by remember { mutableStateOf(ReplacePreview.DEFAULT_SAMPLE) }
    var result by remember { mutableStateOf<ReplacePreview.Result?>(null) }

    LaunchedEffect(pattern, replacement, isRegex, sample) {
        result = if (pattern.isEmpty()) {
            null
        } else {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                ReplacePreview.apply(
                    ReplaceRule(name = "", pattern = pattern, replacement = replacement, isRegex = isRegex),
                    sample,
                )
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("预览（可改示例文本）", style = MaterialTheme.typography.labelMedium)
        CodeEditorField(
            value = sample,
            label = "预览示例文本",
            onValueChange = { sample = it },
            language = EditorLanguage.TEXT,
        )
        when (val r = result) {
            null -> Unit

            is ReplacePreview.Result.InvalidRegex -> Text(
                text = "正则不合法：${r.message}",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.labelSmall,
            )

            ReplacePreview.Result.Timeout -> Text(
                text = "替换超时（1 秒），规则可能有灾难性回溯",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.labelSmall,
            )

            is ReplacePreview.Result.Ok -> Column {
                Text("替换后：", style = MaterialTheme.typography.labelSmall)
                Text(
                    text = r.output.ifEmpty { "（结果为空）" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (r.truncated) {
                    Text(
                        text = "…已截断（预览上限 ${ReplacePreview.MAX_PREVIEW_LENGTH} 字）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** 分组筛选胶囊。 */
@Composable
private fun GroupChip(label: String, selected: Boolean, onClick: () -> Unit) {
    io.shenread.core.designsystem.component.FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
    )
}

/** 编辑态：把散落的输入合并成一个对象，避免漏字段。 */
private data class RuleDraft(
    val name: String = "",
    val pattern: String = "",
    val replacement: String = "",
    val isRegex: Boolean = false,
    val group: String = "",
    val scopeTitle: Boolean = false,
    val scopeSource: Boolean = false,
    // 新规则默认作用正文：绝大多数人写规则就是为了去正文广告
    val scopeContent: Boolean = true,
    val scope: String = "",
    val excludeScope: String = "",
    val timeout: String = "3000",
) {
    companion object {
        fun from(rule: ReplaceRule?): RuleDraft = if (rule == null) {
            RuleDraft()
        } else {
            RuleDraft(
                name = rule.name,
                pattern = rule.pattern,
                replacement = rule.replacement,
                isRegex = rule.isRegex,
                group = rule.group.orEmpty(),
                scopeTitle = rule.scopeTitle,
                scopeSource = rule.scopeSource,
                scopeContent = rule.scopeContent,
                scope = rule.scope.orEmpty(),
                excludeScope = rule.excludeScope.orEmpty(),
                timeout = rule.effectiveTimeoutMs.toString(),
            )
        }
    }
}

/** 规则的文本字段与正则开关；抽出来让对话框本体只负责组装与校验。 */
@Composable
private fun RuleFields(draft: RuleDraft, onDraftChange: (RuleDraft) -> Unit, onPatternChange: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FilledTextField(
            value = draft.name,
            onValueChange = { onDraftChange(draft.copy(name = it)) },
            hint = "名称",
            singleLine = true,
        )
        CodeEditorField(
            value = draft.pattern,
            onValueChange = {
                onPatternChange()
                onDraftChange(draft.copy(pattern = it))
            },
            label = "匹配内容",
            language = if (draft.isRegex) EditorLanguage.REGEX else EditorLanguage.TEXT,
        )
        CodeEditorField(
            value = draft.replacement,
            onValueChange = { onDraftChange(draft.copy(replacement = it)) },
            label = "替换为（留空表示删除）",
            language = EditorLanguage.TEXT,
        )
        FilledTextField(
            value = draft.group,
            onValueChange = { onDraftChange(draft.copy(group = it)) },
            hint = "分组（可留空）",
            singleLine = true,
        )
        FilledTextField(
            value = draft.scope,
            onValueChange = { onDraftChange(draft.copy(scope = it)) },
            hint = "仅适用于（书名／书源地址，留空为全部）",
        )
        FilledTextField(
            value = draft.excludeScope,
            onValueChange = { onDraftChange(draft.copy(excludeScope = it)) },
            hint = "排除（书名／书源地址）",
        )
        FilledTextField(
            value = draft.timeout,
            onValueChange = { onDraftChange(draft.copy(timeout = it)) },
            hint = "单条规则超时（毫秒）",
            singleLine = true,
        )
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("作为正则表达式", Modifier.weight(1f))
            Switch(
                checked = draft.isRegex,
                onCheckedChange = { onDraftChange(draft.copy(isRegex = it)) },
            )
        }
    }
}

/**
 * 作用范围选择。
 *
 * 至少选一个，否则规则永远不生效 —— 保存时会拦住这种情况。
 */
@Composable
private fun ScopeSelector(draft: RuleDraft, onDraftChange: (RuleDraft) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("作用范围", style = MaterialTheme.typography.labelMedium)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ScopeChip("标题", draft.scopeTitle) { onDraftChange(draft.copy(scopeTitle = it)) }
            ScopeChip("书源", draft.scopeSource) { onDraftChange(draft.copy(scopeSource = it)) }
            ScopeChip("正文", draft.scopeContent) { onDraftChange(draft.copy(scopeContent = it)) }
        }
    }
}

/** 作用域开关：用 FilterChip 而不是 Switch，一行放得下三个。 */
@Composable
private fun ScopeChip(label: String, selected: Boolean, onChange: (Boolean) -> Unit) {
    io.shenread.core.designsystem.component.FilterChip(
        selected = selected,
        onClick = { onChange(!selected) },
        label = { Text(label) },
    )
}

@Composable
private fun RuleRow(rule: ReplaceRule, onToggle: (Boolean) -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = rule.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = (if (rule.isRegex) "正则: " else "文本: ") + rule.pattern,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(onClick = onEdit) { Text("编辑") }
        TextButton(onClick = onDelete) { Text("删除", color = MaterialTheme.colorScheme.error) }
        Switch(checked = rule.enabled, onCheckedChange = onToggle)
    }
}

@Composable
private fun RuleDialog(initial: ReplaceRule?, onDismiss: () -> Unit, onConfirm: (ReplaceRule) -> Unit) {
    // 编辑态用一个对象承载：散落的 9 个 var 既难读，也容易漏字段
    var draft by remember { mutableStateOf(RuleDraft.from(initial)) }
    var regexError by remember { mutableStateOf<String?>(null) }

    ShenDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "新增规则" else "编辑规则") },
        text = {
            Column(
                Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RuleFields(
                    draft = draft,
                    onDraftChange = { draft = it },
                    onPatternChange = { regexError = null },
                )
                ScopeSelector(
                    draft = draft,
                    onDraftChange = { draft = it },
                )
                RulePreview(
                    pattern = draft.pattern,
                    replacement = draft.replacement,
                    isRegex = draft.isRegex,
                )
                regexError?.let {
                    Text(
                        text = it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    // 保存前先验证正则，避免坏规则等到读正文时才静默失效
                    if (!draft.scopeTitle && !draft.scopeSource && !draft.scopeContent) {
                        regexError = "至少选择一个作用范围"
                        return@Button
                    }
                    if (draft.timeout.toLongOrNull()?.let { it > 0 } != true) {
                        regexError = "超时时间必须是正整数"
                        return@Button
                    }
                    if (draft.isRegex) {
                        val error = runCatching { Regex(draft.pattern) }.exceptionOrNull()
                        if (error != null) {
                            regexError = "正则不合法：${error.message}"
                            return@Button
                        }
                    }
                    onConfirm(
                        ReplaceRule(
                            id = initial?.id ?: 0,
                            name = draft.name.ifBlank { draft.pattern.take(NAME_FALLBACK_LENGTH) },
                            pattern = draft.pattern,
                            replacement = draft.replacement,
                            isRegex = draft.isRegex,
                            enabled = initial?.enabled ?: true,
                            group = draft.group.trim().ifBlank { null },
                            sortOrder = initial?.sortOrder ?: 0,
                            scopeTitle = draft.scopeTitle,
                            scopeSource = draft.scopeSource,
                            scopeContent = draft.scopeContent,
                            scopeSourceUrl = initial?.scopeSourceUrl,
                            scope = draft.scope.trim().ifBlank { null },
                            excludeScope = draft.excludeScope.trim().ifBlank { null },
                            timeoutMillisecond = draft.timeout.toLong(),
                        ),
                    )
                },
                enabled = draft.pattern.isNotBlank(),
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 用户不填名称时，用规则内容前若干个字符兜底。 */
private const val NAME_FALLBACK_LENGTH = 20

/** 导出后复制到剪贴板，方便贴到别处或存文件。 */
private fun copyToClipboard(context: Context, text: String) {
    runCatching {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText("shenread-replace-rules", text))
    }
}

/** 列表主体：分组筛选 + 规则列表 + 空态。 */
@Composable
private fun ReplaceContent(
    rules: List<ReplaceRule>,
    groups: List<Pair<String?, Int>>,
    filterGroup: String?,
    onFilterChange: (String?) -> Unit,
    onToggle: (ReplaceRule, Boolean) -> Unit,
    onEdit: (ReplaceRule) -> Unit,
    onDelete: (Long) -> Unit,
    onCreate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        if (groups.size > 1) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                GroupChip("全部", filterGroup == null) { onFilterChange(null) }
                groups.forEach { (name, _) ->
                    GroupChip(name ?: "未分组", filterGroup == name) { onFilterChange(name) }
                }
            }
        }

        if (rules.isEmpty()) {
            EmptyContent(
                message = "还没有替换规则" + "\n" + "用来去掉站点插入的广告与水印",
                actionLabel = "新增",
                onAction = onCreate,
            )
        } else {
            val visible = if (filterGroup == null) rules else rules.filter { it.group == filterGroup }
            LazyColumn {
                items(visible, key = { it.id }) { rule ->
                    RuleRow(
                        rule = rule,
                        onToggle = { onToggle(rule, it) },
                        onEdit = { onEdit(rule) },
                        onDelete = { onDelete(rule.id) },
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

/** 导入结果提示与导出回执。抽出来让主界面只负责布局。 */
@Composable
private fun ReplaceSideEffects(viewModel: ReplaceViewModel, context: Context, snackbarHostState: SnackbarHostState) {
    LaunchedEffect(Unit) {
        viewModel.errors.collect { snackbarHostState.showSnackbar(it) }
    }
    LaunchedEffect(Unit) {
        viewModel.exported.collect { json ->
            copyToClipboard(context, json)
            snackbarHostState.showSnackbar("已复制 ${json.length} 字符到剪贴板")
        }
    }
}
