package io.shenread.feature.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.model.book.Book

/** A secondary row inside the reader chrome, not another modal navigation layer. */
@Composable
internal fun ReaderBookMenu(
    book: Book?,
    onDismiss: () -> Unit,
    onInfo: () -> Unit,
    onSwitchSource: () -> Unit,
    onRefresh: () -> Unit,
    onExportOriginal: (() -> Unit)? = null,
    onEditChapter: (() -> Unit)? = null,
    onExport: (() -> Unit)? = null,
    onBackup: (() -> Unit)? = null,
    onChapterSource: (() -> Unit)? = null,
    onAppearance: (() -> Unit)? = null,
    onTranslateNovel: (() -> Unit)? = null,
    onTextTools: (() -> Unit)? = null,
) {
    val orientation = LocalReaderOrientation.current
    val screenTime = LocalReaderScreenTimeAction.current
    val lanProgress = LocalReaderLanProgress.current
    val actions = buildList {
        onTranslateNovel?.let { add(ReaderMenuAction("翻译阅读", ShenIcon.SEARCH, it)) }
        lanProgress?.let { add(ReaderMenuAction("接续", ShenIcon.SWAP, it)) }
        screenTime?.let {
            add(ReaderMenuAction("息屏时间", ShenIcon.CLOCK, it, dismiss = false, tag = "reader-screen-timeout-open"))
        }
        orientation?.let {
            add(
                ReaderMenuAction(
                    if (it.landscape) "竖屏" else "横屏",
                    if (it.landscape) ShenIcon.PORTRAIT else ShenIcon.LANDSCAPE,
                    it.toggle,
                    dismiss = false,
                    tag = "reader-orientation",
                ),
            )
        }
        onTextTools?.let { add(ReaderMenuAction("正文工具", ShenIcon.EDIT, it)) }
        (onExport ?: onExportOriginal)?.let { add(ReaderMenuAction("导出", ShenIcon.EXPORT, it)) }
        onBackup?.let { add(ReaderMenuAction("备份", ShenIcon.BACKUP, it)) }
        onEditChapter?.let { add(ReaderMenuAction("编辑", ShenIcon.EDIT, it)) }
        add(ReaderMenuAction("书籍信息", ShenIcon.INFO, onInfo))
        onAppearance?.let { add(ReaderMenuAction("外观", ShenIcon.APPEARANCE, it)) }
        onChapterSource?.let { add(ReaderMenuAction("本章换源", ShenIcon.SWAP, it)) }
        if (book != null && !book.isLocal) {
            add(ReaderMenuAction("换源", ShenIcon.SWAP, onSwitchSource))
            add(ReaderMenuAction("刷新目录", ShenIcon.REFRESH, onRefresh))
        }
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag("reader-more-menu"),
        horizontalArrangement = Arrangement.Start,
    ) {
        actions.forEach { item ->
            Column(
                Modifier.width(72.dp).heightIn(min = 64.dp).testTag(item.tag ?: "reader-more-action-${item.label}")
                    .clickable {
                        if (item.dismiss) {
                            onDismiss()
                        }
                        item.run()
                    }
                    .padding(horizontal = 2.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ShenIcon(item.icon, null, Modifier.size(22.dp))
                Text(
                    item.label,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    textAlign = TextAlign.Center,
                    color = LocalContentColor.current,
                    maxLines = 2,
                )
            }
        }
    }
}

private data class ReaderMenuAction(
    val label: String,
    val icon: ShenIcon,
    val run: () -> Unit,
    val dismiss: Boolean = true,
    val tag: String? = null,
)
