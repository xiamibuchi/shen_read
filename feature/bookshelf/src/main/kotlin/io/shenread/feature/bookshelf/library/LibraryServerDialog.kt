package io.shenread.feature.bookshelf.library

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.DropdownMenu
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.LibraryServer
import java.util.UUID

@Suppress("CognitiveComplexMethod") // Conditional account fields and explicit per-server transport choices.
@Composable
internal fun LibraryServerDialog(server: LibraryServer?, viewModel: LibraryViewModel, close: () -> Unit) {
    var draft by remember(server) { mutableStateOf(server ?: LibraryServer(UUID.randomUUID().toString(), "")) }
    // Password is deliberately excluded from saved state and survives only while this dialog is open.
    var password by remember(server) { mutableStateOf("") }
    var clearPassword by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    val error by viewModel.message.collectAsStateWithLifecycle()
    ShenDialog(
        onDismissRequest = close,
        title = { Text(if (server == null) "添加书库服务器" else "编辑书库服务器") },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTextField(draft.name, {
                    draft = draft.copy(name = it)
                }, "书库名称", Modifier.fillMaxWidth(), singleLine = true)
                LibraryCheck("复用阅读同步的 WebDAV 账号", draft.reuseSync) { draft = draft.copy(reuseSync = it) }
                if (draft.reuseSync) {
                    FilledTextField(
                        draft.rootPath,
                        { draft = draft.copy(rootPath = it) },
                        "相对同步目录，例如 books",
                        Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    Text("阅读同步暂停后仍可使用；切换账号或地址后需重新保存确认关联。", style = MaterialTheme.typography.bodySmall)
                } else {
                    FilledTextField(
                        draft.endpoint,
                        { draft = draft.copy(endpoint = it) },
                        "完整 WebDAV 目录地址（可含端口与子路径）",
                        Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    FilledTextField(
                        draft.username,
                        { draft = draft.copy(username = it) },
                        "用户名（匿名访问可留空）",
                        Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    FilledTextField(
                        password,
                        {
                            password = it
                        },
                        if (draft.hasPassword) "密码（留空保留已保存密码）" else "密码 / 应用专用密码",
                        Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    if (draft.hasPassword) LibraryCheck("清除已保存密码", clearPassword) { clearPassword = it }
                }
                LibraryCheck("允许 HTTP（账号和文件明文传输）", draft.allowHttp) { draft = draft.copy(allowHttp = it) }
                LibraryCheck("允许此书库的自签名或无效证书", draft.allowInvalidCertificate) {
                    draft = draft.copy(allowInvalidCertificate = it)
                }
                if (draft.allowInvalidCertificate) {
                    Text(
                        "仅对这个书库放宽证书与域名校验，请确认服务器地址。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text(
                    "支持 NAS 的 WebDAV 服务及 Basic / Digest 认证。浏览只需读取权限，不自动创建目录。",
                    style = MaterialTheme.typography.bodySmall,
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (server != null) TextButton(onClick = { removing = true }) { Text("移除服务器") }
            }
        },
        confirmButton = {
            Button(onClick = {
                viewModel.saveServer(draft, if (clearPassword) "" else password.takeIf { it.isNotEmpty() }, close)
            }, enabled = draft.name.isNotBlank() && (draft.reuseSync || draft.endpoint.isNotBlank())) { Text("保存并连接") }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
    if (removing) {
        ShenDialog(
            onDismissRequest = { removing = false },
            title = { Text("移除此服务器？") },
            text = { Text("本地图书和阅读记录保留。移除后该服务器的远程关联不可访问，重新添加会创建新的服务器身份。") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteServer(draft.id)
                    close()
                }) { Text("移除") }
            },
            dismissButton = { TextButton(onClick = { removing = false }) { Text("返回") } },
        )
    }
}

@Composable
internal fun LibraryCheck(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, change)
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

@Composable
internal fun LibraryUploadDialog(viewModel: LibraryViewModel, close: () -> Unit) {
    var choices by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var book by remember { mutableStateOf<String?>(null) }
    var filename by remember { mutableStateOf("") }
    var overwrite by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }
    val error by viewModel.message.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        runCatching { viewModel.uploadChoices() }.onSuccess { choices = it }.onFailure { localError = it.message }
    }
    LaunchedEffect(book) {
        book?.let { id ->
            runCatching { viewModel.originalName(id) }.onSuccess { filename = it }.onFailure {
                localError =
                    it.message
            }
        }
    }
    ShenDialog(
        onDismissRequest = close,
        title = { Text("上传到当前书库目录") },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box {
                    TextButton(onClick = { expanded = true }, enabled = choices.isNotEmpty()) {
                        Text(choices.find { it.first == book }?.second ?: "选择本地图书")
                    }
                    DropdownMenu(expanded, { expanded = false }) {
                        choices.forEach { (id, name) ->
                            ShenDropdownMenuItem(
                                text = { Text(name) },
                                onClick = {
                                    book = id
                                    expanded = false
                                },
                            )
                        }
                    }
                }
                if (choices.isEmpty()) Text("暂无可上传的本地图书")
                FilledTextField(filename, { filename = it }, "远端文件名（保留扩展名）", Modifier.fillMaxWidth(), singleLine = true)
                LibraryCheck("允许覆盖远端同名文件", overwrite) { overwrite = it }
                Text(
                    "未勾选时同名文件会报告冲突；覆盖需要远端支持强 ETag 校验。上传原件不包含阅读记录。",
                    style = MaterialTheme.typography.bodySmall,
                )
                (localError ?: error)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(
                onClick = { book?.let { viewModel.upload(it, filename, overwrite, close) } },
                enabled = book != null && filename.isNotBlank(),
            ) { Text("上传原件") }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}
