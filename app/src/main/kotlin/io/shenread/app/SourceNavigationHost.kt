package io.shenread.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.common.share.PendingShare
import io.shenread.core.data.source.SourceNavigationCommand
import io.shenread.core.data.source.SourceNavigationRequests
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.DropdownMenu
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.ShenLinearProgress
import io.shenread.core.designsystem.component.TextButton

@Composable
internal fun SourceNavigationHost(
    requests: SourceNavigationRequests,
    viewModel: SourceNavigationViewModel = hiltViewModel(),
) {
    val request by requests.request.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val current = request ?: return
    when (val command = current.command) {
        is SourceNavigationCommand.Import -> LaunchedEffect(current.id) {
            PendingShare.post(command.url)
            requests.finish(current.id)
        }

        is SourceNavigationCommand.External -> SourceExternalDialog(command, { requests.finish(current.id) })

        is SourceNavigationCommand.AddBook -> {
            LaunchedEffect(current.id) { viewModel.prepare(current.id, command) }
            SourceAddBookDialog(state, {
                viewModel.select(command, it)
            }, viewModel::confirm) { viewModel.cancel(current.id) }
        }
    }
}

@Composable
private fun SourceExternalDialog(command: SourceNavigationCommand.External, close: () -> Unit) {
    val context = LocalContext.current
    var error by remember(command) { mutableStateOf<String?>(null) }
    val target = remember(command) { runCatching { sourceExternalIntent(command).dataString }.getOrNull() }
    ShenDialog(
        onDismissRequest = close,
        title = { Text("打开外部应用") },
        text = {
            Column {
                Text("书源：${command.sourceKey.orEmpty()}")
                Text(target ?: "地址无法打开")
                command.mimeType?.let { Text(it) }
                error?.let { Text(it) }
            }
        },
        confirmButton = {
            Button(enabled = target != null, onClick = {
                runCatching { launchSourceExternal(context, command) }.onSuccess { close() }
                    .onFailure { error = it.message ?: "打开应用失败" }
            }) { Text("打开") }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

@Composable
private fun SourceAddBookDialog(
    state: SourceBookPreview,
    select: (io.shenread.core.model.source.BookSource) -> Unit,
    confirm: (Boolean) -> Unit,
    close: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ShenDialog(
        onDismissRequest = close,
        title = { Text("加入图书") },
        text = {
            Column {
                TextButton(onClick = { expanded = true }, enabled = state.sources.isNotEmpty() && !state.busy) {
                    Text(state.sources.find { it.url == state.selected }?.name ?: "选择书源")
                }
                DropdownMenu(expanded, { expanded = false }) {
                    state.sources.forEach { source ->
                        ShenDropdownMenuItem(
                            text = { Text(source.name) },
                            onClick = {
                                expanded = false
                                select(source)
                            },
                        )
                    }
                }
                if (state.busy) ShenLinearProgress(Modifier.fillMaxWidth())
                state.book?.let {
                    Text(it.name)
                    Text(it.author)
                }
                state.error?.let { Text(it) }
            }
        },
        confirmButton = {
            Column {
                Button(onClick = { confirm(false) }, enabled = state.book != null && !state.busy) { Text("加入书架") }
                TextButton(onClick = { confirm(true) }, enabled = state.book != null && !state.busy) { Text("加入并阅读") }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}
