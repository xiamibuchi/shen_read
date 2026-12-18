package io.shenread.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.DropdownMenu
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.FilledTonalButton
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.Switch
import io.shenread.core.model.book.*
import io.shenread.core.ui.component.ProgressSyncChoices
import io.shenread.core.ui.component.SettingsFormField
import io.shenread.core.ui.component.SettingsFormRow
import io.shenread.core.ui.component.SettingsFormSwitch

@Composable
internal fun ProgressSyncSettingsSection(viewModel: WebDavSyncViewModel = hiltViewModel()) {
    val saved by viewModel.settings.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val books by viewModel.books.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    var draft by remember(saved) { mutableStateOf(saved) }
    // Password stays in this screen only and is never placed in saved instance state.
    var password by remember(saved.provider) { mutableStateOf("") }
    var selected by remember { mutableStateOf<ProgressSyncBook?>(null) }
    SettingsBlock("同步服务", "同一本书可在多台设备间接续阅读；原书、书签和书源请单独备份。首次启用会上传本机已有进度。") {
        SyncProviderPicker(saved.provider, !busy, viewModel::selectProvider)
        if (saved.provider == ProgressSyncProvider.WEBDAV) {
            WebDavCredentials(draft, { draft = it }, password, { password = it })
        } else {
            CloudConnection(saved, !busy, viewModel::disconnect)
        }
    }
    SettingsBlock("本机与自动同步") {
        val deviceName = draft.deviceName
        SettingsFormField(
            label = "本机名称",
            value = deviceName,
            hint = "设备名，例如：手机、平板",
            onValueChange = { draft = draft.copy(deviceName = it) },
        )
        SettingsFormSwitch(
            "启用自动同步",
            "关闭后只保留手动同步",
            draft.enabled,
            enabled = saved.provider == ProgressSyncProvider.WEBDAV || saved.connected,
            change = { draft = draft.copy(enabled = it) },
        )
        SettingsAction("保存配置", {
            viewModel.save(draft, password.takeIf { it.isNotEmpty() })
            password = ""
        }, enabled = !busy, primary = true)
        SettingsAction("立即同步", viewModel::sync, enabled = !busy && !status.running && saved.enabled)
        Text(status.message, style = MaterialTheme.typography.bodyMedium)
        Text(
            "翻页后合并上传，联网后自动补传；后台通常每 15 分钟检查，阅读时约每 30 秒检查。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        io.shenread.core.designsystem.component.StableLinearProgress(busy || status.running)
    }
    SettingsBlock("图书进度", dividerAfter = false) {
        WebDavBookSyncStatus(books, busy) { selected = it }
    }
    selected?.let { book ->
        ProgressSyncChoices(book, busy, { event ->
            viewModel.choose(book, event)
            selected = null
        }, { selected = null })
    }
}

@Composable
private fun SyncProviderPicker(
    selected: ProgressSyncProvider,
    enabled: Boolean,
    select: (ProgressSyncProvider) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        FilledTonalButton(onClick = { expanded = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text("同步服务：" + selected.title)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            ProgressSyncProvider.entries.forEach { provider ->
                ShenDropdownMenuItem(text = { Text(provider.title) }, onClick = {
                    expanded = false
                    select(provider)
                })
            }
        }
    }
}

@Composable
private fun CloudConnection(settings: ProgressSyncSettings, enabled: Boolean, disconnect: () -> Unit) {
    val context = LocalContext.current
    Text(if (settings.connected) "已连接：" + settings.accountLabel else "尚未连接 " + settings.provider.title)
    if (!settings.authorizationConfigured) Text("当前构建尚未配置此服务的应用登记，需要更新构建后连接。")
    Text("仅访问本应用目录。不同云盘和账号分别保留待传进度，切换服务后需确认并启用。")
    Button(onClick = {
        context.startActivity(
            android.content.Intent().setClassName(context.packageName, "io.shenread.app.CloudAuthorizationActivity")
                .putExtra("provider", settings.provider.name),
        )
    }, enabled = enabled && settings.authorizationConfigured) {
        Text(if (settings.connected) "重新授权 / 切换账号" else "连接 " + settings.provider.title)
    }
    if (settings.connected) SettingsAction("断开连接", disconnect, enabled)
}

@Composable
internal fun WebDavCredentials(
    draft: ProgressSyncSettings,
    update: (ProgressSyncSettings) -> Unit,
    password: String,
    setPassword: (String) -> Unit,
) {
    SettingsFormField(
        label = "目录地址",
        value = draft.endpoint,
        hint = "https://…WebDAV 已有目录地址",
        onValueChange = { update(draft.copy(endpoint = it)) },
    )
    SettingsFormField(
        label = "用户名",
        value = draft.username,
        hint = "WebDAV 用户名",
        onValueChange = { update(draft.copy(username = it)) },
    )
    SettingsFormField(
        label = "密码",
        value = password,
        hint = if (draft.hasPassword) "留空保留已保存密码" else "密码 / 应用专用密码",
        onValueChange = setPassword,
        visualTransformation = PasswordVisualTransformation(),
    )
    SettingsFormRow(
        "允许局域网 HTTP",
        "凭据将明文传输",
        trailing = {
            Checkbox(draft.allowLocalHttp, onCheckedChange = null, modifier = Modifier.testTag("sync-local-http-check"))
        },
        modifier = Modifier.toggleable(
            value = draft.allowLocalHttp,
            role = Role.Checkbox,
            onValueChange = { update(draft.copy(allowLocalHttp = it)) },
        ),
    )
}

@Composable
private fun WebDavBookSyncStatus(books: List<ProgressSyncBook>, busy: Boolean, select: (ProgressSyncBook) -> Unit) {
    val visible = books.filter { it.pendingUpload || it.needsChoice || it.history.isNotEmpty() }
    if (visible.isEmpty()) Text("暂无待处理的图书进度", style = MaterialTheme.typography.bodySmall)
    visible.forEach { book ->
        Column {
            Text(book.title, style = MaterialTheme.typography.titleSmall)
            if (book.pendingUpload) Text("本机进度待上传，离线时会继续保留")
            SettingsAction(
                when {
                    book.conflict -> "处理进度冲突"
                    book.needsChoice -> "查看其他设备位置"
                    else -> "查看历史位置"
                },
                { select(book) },
                !busy,
            )
        }
    }
}
