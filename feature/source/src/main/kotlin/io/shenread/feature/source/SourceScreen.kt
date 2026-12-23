package io.shenread.feature.source

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.common.share.PendingShare
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.MoreMenu
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.designsystem.component.ShenPageTopBar
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.ui.component.ErrorContent
import io.shenread.core.ui.component.LoadingContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 书源管理与订阅入口。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceScreen(
    onBack: () -> Unit,
    onLogin: (String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SourceViewModel = hiltViewModel(),
    qrViewModel: SourceQrViewModel = hiltViewModel(),
    sourceUrl: String? = null,
    openCheck: Boolean = false,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val qr = qrViewModel
    val tools: SourceToolsViewModel = hiltViewModel()
    val scanQr = rememberSourceQrImportAction(qr)
    var showImport by remember { mutableStateOf(false) }

    SourceSideEffects(
        viewModel = viewModel,
        snackbarHostState = snackbarHostState,
    )
    SourceImportPreview(viewModel)
    SourceQrHost(qr, viewModel)
    LaunchedEffect(qr) {
        qr.scanned.collect(viewModel::importSharedText)
    }
    LaunchedEffect(qr, snackbarHostState) {
        qr.events.collect { snackbarHostState.showSnackbar(it) }
    }

    // 读整份文件交给 ViewModel：解析与落库逻辑与「粘贴」完全共用
    val pickFile = rememberFilePicker(viewModel::import, viewModel::reportError)
    val pickCheckedAddresses = rememberFilePicker(viewModel::importCheckedAddresses, viewModel::reportError)

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            SourceTopBar(
                onBack = onBack,
                onShareImport = { viewModel.importSharedText(readClipboard(context).orEmpty()) },
                onPaste = { showImport = true },
                onFile = pickFile,
                onExport = viewModel::exportAll,
                onExportValid = { viewModel.exportValid() },
                onImportCheckedAddresses = pickCheckedAddresses,
                onNew = viewModel::newSource,
                onScan = scanQr,
                onDns = tools::showDnsManager,
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            when (val state = uiState) {
                SourceUiState.Loading -> LoadingContent()

                is SourceUiState.Failed -> ErrorContent(state.message, onRetry = viewModel.reloadSources)

                is SourceUiState.Ready -> {
                    SourceManagementContent(state.sources, viewModel, onLogin)
                }
            }
        }
    }

    if (showImport) {
        ImportDialog(
            onDismiss = { showImport = false },
            onConfirm = { text ->
                // 粘贴框同样交给关联解析：用户可能贴的是链接而不是 JSON
                viewModel.importSharedText(text)
                showImport = false
            },
        )
    }
}

/** 失败原因只取前若干字符，避免 Snackbar 被撑爆。 */
private const val FAILURE_SAMPLE_LENGTH = 40

private fun buildImportMessage(event: SourceEvent.Imported): String = buildString {
    append("导入 ${event.imported} 个")
    if (event.skipped > 0) append("，跳过 ${event.skipped} 个")
    if (event.failures.isNotEmpty()) {
        append("，失败 ${event.failures.size} 个（")
        append(event.failures.first().take(FAILURE_SAMPLE_LENGTH))
        append("）")
    }
}

/**
 * 页面副作用：导出回执、一键导入链接、事件提示。
 *
 * 抽出来是为了让 [SourceScreen] 只表达「布局」——
 * 文件保存、一键导入和事件提示分别处理各自的生命周期。
 */
@Composable
private fun SourceSideEffects(viewModel: SourceViewModel, snackbarHostState: SnackbarHostState) {
    SourceExportEffect(viewModel)

    // 一键导入链接：Activity 把 Intent 投进信箱，这里消费一次
    LaunchedEffect(Unit) {
        PendingShare.text.collect { pending ->
            if (pending != null) {
                viewModel.importSharedText(pending)
                PendingShare.consume()
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            val text = when (event) {
                is SourceEvent.Imported -> buildImportMessage(event)
                is SourceEvent.Message -> event.text
            }
            snackbarHostState.showSnackbar(text)
        }
    }
}

/** 顶栏通过更多菜单提供导入、备用域名解析和全部导出。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SourceTopBar(
    onBack: () -> Unit,
    onShareImport: () -> Unit,
    onPaste: () -> Unit,
    onFile: () -> Unit,
    onExport: () -> Unit,
    onNew: () -> Unit,
    onScan: () -> Unit,
    onDns: () -> Unit = {},
    onExportValid: (() -> Unit)? = null,
    onImportCheckedAddresses: (() -> Unit)? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    val groups = listOf(
        listOf("新建书源" to onNew),
        listOf(
            "扫码导入" to onScan,
            "关联导入" to onShareImport,
            "粘贴导入" to onPaste,
            "文件导入" to onFile,
        ) + listOfNotNull(onImportCheckedAddresses?.let { "导入已校验地址清单" to it }),
        listOf("备用域名解析" to onDns) +
            listOfNotNull(onExportValid?.let { "导出有效书源" to it }, "导出全部" to onExport),
    )
    ShenPageTopBar(
        title = "书源管理",
        onBack = onBack,
        actions = {
            MoreMenu(
                expanded = expanded,
                onDismiss = { expanded = false },
                sheetOnCompact = true,
                trigger = {
                    ShenIconButton(onClick = { expanded = !expanded }) {
                        ShenIcon(ShenIcon.MORE, "更多操作")
                    }
                },
            ) {
                SourceMoreActions(groups) { expanded = false }
            }
        },
    )
}

@Composable
private fun SourceMoreActions(groups: List<List<Pair<String, () -> Unit>>>, onDismiss: () -> Unit) {
    groups.forEachIndexed { index, actions ->
        if (index > 0) androidx.compose.material3.HorizontalDivider(Modifier.padding(top = 12.dp, bottom = 8.dp))
        actions.forEach { (label, action) ->
            ShenDropdownMenuItem(
                text = { Text(label) },
                onClick = {
                    onDismiss()
                    action()
                },
                contentPadding = PaddingValues(horizontal = 12.dp),
            )
        }
    }
}

/** 读剪贴板文本；没有内容返回 null。 */
private fun readClipboard(context: Context): String? = runCatching {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    val clip = manager.primaryClip ?: return null
    if (clip.itemCount == 0) return null
    clip.getItemAt(0).coerceToText(context)?.toString()?.takeIf { it.isNotBlank() }
}.getOrNull()

/**
 * 返回一个「打开文件并导入」的触发器。
 *
 * 抽成独立函数有两个原因：SourceScreen 已经接近 detekt 的方法长度上限，
 * 而且这段逻辑与「粘贴导入」共用同一条 ViewModel 通道，单独测试也更容易。
 */
@Composable
private fun rememberFilePicker(onText: (String) -> Unit, onError: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                withContext(Dispatchers.IO) { runCatching { readTextFile(context, uri) } }
                    .onSuccess(onText)
                    .onFailure { onError("读取文件失败：${it.message}") }
            }
        }
    }
    return { launcher.launch(arrayOf("application/json", "text/plain", "*/*")) }
}

/**
 * 读取书源文件全文。
 *
 * 编码判断沿用「严格 UTF-8 → GBK 兜底」：书源导出文件几乎都是 UTF-8，
 * 但用户手改过的文件可能是 GBK，直接按 UTF-8 读会整份乱码且解析必然失败。
 */
private fun readTextFile(context: Context, uri: android.net.Uri): String {
    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        ?: error("无法读取文件")
    if (bytes.isEmpty()) error("文件为空")
    return decodeSourceImportText(bytes)
}

internal fun decodeSourceImportText(bytes: ByteArray): String {
    val strict = runCatching {
        Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    }.getOrNull()
    return strict ?: String(bytes, runCatching { charset("GBK") }.getOrDefault(Charsets.UTF_8))
}

@Composable
private fun ImportDialog(onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember { mutableStateOf("") }

    ShenDialog(
        onDismissRequest = onDismiss,
        title = { Text("导入书源") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "可粘贴：书源 JSON、分享链接（yuedu://…）、或 json 文件地址",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                io.shenread.core.editor.CodeEditorField(
                    value = text,
                    onValueChange = { text = it },
                    label = "粘贴书源 JSON 或分享地址",
                )
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(text) }, enabled = text.isNotBlank()) {
                Text("导入")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
