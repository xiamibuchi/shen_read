package io.shenread.feature.reader

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.AnchorMatchKind

@Composable
internal fun ReadingRestorePrompt(viewModel: ReaderViewModel) {
    val pending by viewModel.pendingRestore.collectAsStateWithLifecycle()
    val value = pending ?: return
    val back = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    ShenDialog(
        onDismissRequest = {
            if (value.initial) back?.onBackPressed() else viewModel.dismissRestorePosition()
        },
        title = { Text("确认阅读位置") },
        text = {
            Column {
                Text("内容或目录已变化，原位置和书签已保留。请选择可靠的位置继续阅读。")
                if (value.bookmarkId != null) {
                    Text("确认的位置会保存到此书签；选择章节将记住该章开头。")
                }
                value.original.quote.takeIf { it.isNotBlank() }?.let {
                    Text("原文：$it", Modifier.padding(vertical = 8.dp), maxLines = 3)
                }
                if (value.match.kind == AnchorMatchKind.APPROXIMATE) {
                    Text("找到一处相近文本，跳转前请确认。", Modifier.padding(vertical = 8.dp))
                }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    items(value.match.candidates, key = { it.index }) { chapter ->
                        TextButton(onClick = { viewModel.chooseRestoreChapter(chapter.index) }) {
                            Text("${chapter.title} · 从章首阅读")
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (value.match.locator != null) {
                Button(onClick = viewModel::confirmRestorePosition) {
                    Text(if (value.match.kind == AnchorMatchKind.APPROXIMATE) "跳到近似位置" else "重试跳转")
                }
            }
        },
        dismissButton = {
            Row {
                if (value.initial && back != null) {
                    TextButton(onClick = { back.onBackPressed() }) { Text("返回") }
                }
                TextButton(onClick = viewModel::dismissRestorePosition) {
                    Text(if (value.initial) "从开头阅读" else "取消")
                }
            }
        },
    )
}
