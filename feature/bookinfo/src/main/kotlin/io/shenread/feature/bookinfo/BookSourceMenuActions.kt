package io.shenread.feature.bookinfo
import android.content.Intent
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.MoreMenu
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.designsystem.component.ShenPageTopBar
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookType

@Composable
internal fun BookInfoActionBar(
    title: String,
    onBack: () -> Unit,
    onDownloads: () -> Unit,
    book: Book?,
    vm: BookInfoViewModel,
    copy: (String) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    var payConfirmation by remember { mutableStateOf(false) }
    val hasPayAction by vm.hasPayAction.collectAsStateWithLifecycle()
    if (payConfirmation) {
        ShenDialog(
            onDismissRequest = { payConfirmation = false },
            title = { Text("章节购买") },
            text = { Text("执行书源配置的购买操作：${book?.lastReadChapterTitle ?: "当前章节"}？") },
            confirmButton = {
                io.shenread.core.designsystem.component.TextButton(onClick = {
                    payConfirmation = false
                    vm.sourceAction("payAction")
                }) { Text("继续") }
            },
            dismissButton = {
                io.shenread.core.designsystem.component.TextButton(onClick = { payConfirmation = false }) { Text("取消") }
            },
        )
    }
    ShenPageTopBar(title, onBack) {
        MoreMenu(expanded = expanded, onDismiss = { expanded = false }, trigger = {
            ShenIconButton(onClick = { expanded = !expanded }) {
                ShenIcon(ShenIcon.MORE, "更多操作", Modifier.size(20.dp))
            }
        }) {
            if (book != null && !book.isLocal) {
                if (hasPayAction) {
                    ShenDropdownMenuItem(text = { Text("章节购买") }, onClick = {
                        expanded = false
                        payConfirmation = true
                    })
                }
                BookSourceMenuActions(book) { event ->
                    expanded = false
                    vm.sourceAction(event) { value ->
                        if (event == "clickShareBook") {
                            val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
                                .putExtra(Intent.EXTRA_TEXT, book.name + "\n" + value)
                            context.startActivity(Intent.createChooser(intent, "分享图书"))
                        } else if (event != "clickClearCache") {
                            copy(value)
                        }
                    }
                }
            }
            ShenDropdownMenuItem(text = { Text("下载管理") }, onClick = {
                expanded = false
                onDownloads()
            })
        }
    }
}

@Composable
internal fun BookSourceMenuActions(book: Book, onAction: (String) -> Unit) {
    val actions = listOf(
        "分享图书" to "clickShareBook",
        "复制图书地址" to "clickCopyBookUrl",
        "复制目录地址" to "clickCopyTocUrl",
        "清理正文缓存" to "clickClearCache",
    ) +
        if (book.type in setOf(BookType.AUDIO, BookType.VIDEO, BookType.FILE)) {
            listOf("复制播放地址" to "clickCopyPlayUrl")
        } else {
            emptyList()
        }
    actions.forEach { (label, event) -> ShenDropdownMenuItem(text = { Text(label) }, onClick = { onAction(event) }) }
}
