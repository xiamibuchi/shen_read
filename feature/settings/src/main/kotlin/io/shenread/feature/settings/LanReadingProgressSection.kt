package io.shenread.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.shenread.core.contracts.repository.LanProgressBook
import io.shenread.core.contracts.repository.LanProgressLink
import io.shenread.core.contracts.repository.LanProgressSnapshot
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.MoreMenu
import io.shenread.core.designsystem.component.RadioButton
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.designsystem.component.TextButton

@Composable
internal fun LanReadingProgressSection(
    links: List<LanProgressLink>,
    onAssociate: () -> Unit,
    onEnable: (LanProgressLink, Boolean) -> Unit,
    onSync: (LanProgressLink) -> Unit,
    onCandidates: (LanProgressLink) -> Unit,
    deviceName: (String) -> String = { it.take(SHORT_DEVICE_ID) },
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "双方关联同一原件并开启后交换阅读位置。收到的位置先保留为候选，选择后接续。",
            style = MaterialTheme.typography.bodySmall,
        )
        SettingsAction("关联设备中的图书", onAssociate, primary = true)
        links.forEach { link ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = link.enabled, onCheckedChange = { onEnable(link, it) })
                    Column(Modifier.weight(1f)) {
                        Text(link.localTitle, style = MaterialTheme.typography.titleSmall)
                        Text(
                            "${deviceName(link.deviceId)} · 对方：${link.remote.title}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    var expanded by remember(link.deviceId, link.localBookId) { mutableStateOf(false) }
                    MoreMenu(expanded, { expanded = false }, trigger = {
                        ShenIconButton(onClick = { expanded = true }) {
                            ShenIcon(ShenIcon.MORE, "${link.localTitle}更多操作", Modifier.size(20.dp))
                        }
                    }) {
                        ShenDropdownMenuItem(text = { Text("同步阅读位置") }, enabled = link.enabled, onClick = {
                            expanded = false
                            onSync(link)
                        })
                        ShenDropdownMenuItem(text = { Text("选择接续位置") }, enabled = link.enabled, onClick = {
                            expanded = false
                            onCandidates(link)
                        })
                    }
                }
                if (link.message.isNotBlank()) {
                    Text(
                        link.message,
                        Modifier.padding(start = 48.dp),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
internal fun LanProgressAssociationDialog(
    deviceName: String,
    localBooks: List<LanProgressBook>,
    remoteBooks: List<LanProgressBook>,
    onAssociate: (LanProgressBook, LanProgressBook) -> Unit,
    onDismiss: () -> Unit,
) {
    var localId by remember(deviceName) { mutableStateOf<String?>(null) }
    var remoteId by remember(deviceName, localId) { mutableStateOf<String?>(null) }
    val local = localBooks.find { it.id == localId }
    val matching = if (local == null) {
        emptyList()
    } else {
        remoteBooks.filter {
            it.originalHash == local.originalHash && it.format == local.format && it.revision == local.revision
        }
    }
    // Books that cannot be linked stay visible with the reason, so a just-transferred book never disappears silently.
    val others = if (local == null) {
        emptyList()
    } else {
        remoteBooks.filterNot { it in matching }
            .sortedByDescending { it.title == local.title }
            .take(OTHER_BOOKS_LIMIT)
    }
    val remote = matching.find { it.id == remoteId }
    ShenDialog(onDismissRequest = onDismiss, title = { Text("与 $deviceName 关联图书") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("本机图书")
            if (localBooks.isEmpty()) Text("当前支持本地 TXT、流式 EPUB、PDF 和漫画归档，请先导入图书。")
            localBooks.sortedBy { it.title }.forEach { book ->
                Row(
                    Modifier.fillMaxWidth().selectable(localId == book.id, role = Role.RadioButton, onClick = {
                        localId =
                            book.id
                    }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = localId == book.id, onClick = null)
                    Text(book.title, Modifier.weight(1f))
                }
            }
            if (local != null) {
                Text("对方相同原件与正文版本")
                if (matching.isEmpty()) {
                    Text("未找到相同原件和正文版本。请先发送此书到对方设备，或确认对方已导入同一原件。")
                }
                matching.forEach { book ->
                    Row(
                        Modifier.fillMaxWidth().selectable(remoteId == book.id, role = Role.RadioButton, onClick = {
                            remoteId =
                                book.id
                        }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = remoteId == book.id, onClick = null)
                        Text(book.title, Modifier.weight(1f))
                    }
                }
                if (others.isNotEmpty()) {
                    Text("对方其他图书（不能直接关联）", style = MaterialTheme.typography.labelMedium)
                    others.forEach { book ->
                        Column {
                            Text(book.title, style = MaterialTheme.typography.bodySmall)
                            Text(
                                mismatchReason(requireNotNull(local), book),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Text("关联后默认关闭同步；双方分别开启才会交换位置。", style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = {
        Button(enabled = local != null && remote != null, onClick = {
            if (local != null && remote != null) onAssociate(local, remote)
        }) { Text("保存关联") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}

@Composable
internal fun LanProgressCandidatesDialog(
    snapshot: LanProgressSnapshot,
    onChoose: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var selected by remember(snapshot.heads) { mutableStateOf<String?>(null) }
    ShenDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择接续位置") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(snapshot.book.title)
                if (snapshot.heads.isEmpty()) Text("尚无阅读位置，请先在任一设备阅读。")
                snapshot.heads.forEach { event ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected == event.id, role = Role.RadioButton, onClick = {
                            selected =
                                event.id
                        }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected == event.id, onClick = null)
                        Column(Modifier.weight(1f)) {
                            Text(
                                "${event.deviceName} · ${event.locator.chapterTitle ?: "第 ${event.locator.chapterIndex + 1} 章"}",
                            )
                            Text(
                                event.locator.quote?.take(QUOTE_PREVIEW_LENGTH)
                                    ?: "章内位置 ${event.locator.offsetInChapter ?: event.locator.offset}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
                Text("采用后在手机重新打开此书接续，较旧阅读会话的迟到记录不会覆盖选择。", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            Button(enabled = selected != null, onClick = { selected?.let(onChoose) }) { Text("采用此位置") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private const val SHORT_DEVICE_ID = 8
private const val QUOTE_PREVIEW_LENGTH = 80
private const val OTHER_BOOKS_LIMIT = 12

private fun mismatchReason(local: LanProgressBook, remote: LanProgressBook): String = when {
    remote.format != local.format -> "格式不同（对方：${remote.format}）"
    remote.originalHash != local.originalHash -> "原件不同，需先传送同一文件"
    else -> "正文版本不同，需先传送对应版本的图书"
}
