package io.shenread.core.ui.component

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.RadioButton
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.BookBackupContent
import io.shenread.core.model.book.BookBackupRestoreMode
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookReadingRestoreOptions
import io.shenread.core.model.book.ReadingBackupPreview

@Composable
fun ReadingBackupRestoreDialog(
    preview: ReadingBackupPreview,
    busy: Boolean,
    restore: (Boolean) -> Unit,
    dismiss: () -> Unit,
    restoreExisting: ((BookBackupRestoreMode) -> Unit)? = null,
    restoreTarget: ((BookId, BookBackupRestoreMode) -> Unit)? = null,
    restoreSelected: ((BookId?, BookReadingRestoreOptions) -> Unit)? = null,
) {
    val openBook = LocalBookDetailsAction.current
    var appearance by rememberSaveable(preview.token) { mutableStateOf(false) }
    var mode by rememberSaveable(preview.token) { mutableStateOf(BookBackupRestoreMode.MERGE_NOTES) }
    var bookmarks by rememberSaveable(preview.token) { mutableStateOf(true) }
    var highlights by rememberSaveable(preview.token) { mutableStateOf(true) }
    var progress by rememberSaveable(preview.token) { mutableStateOf(false) }
    val options = BookReadingRestoreOptions(mode, bookmarks, highlights, progress)
    var target by rememberSaveable(preview.token) {
        mutableStateOf<String?>(if (!preview.conflict && preview.candidates.isNotEmpty()) null else "")
    }
    val actions = ReadingRestoreActions(restore, restoreExisting, restoreTarget, restoreSelected)
    val versionCompatible = actions.available(preview, target)
    val existingTarget = preview.conflict || target?.isNotEmpty() == true
    val canRestore = versionCompatible && (!existingTarget || restoreSelected == null || options.hasSelection)
    ShenDialog(
        onDismissRequest = dismiss,
        title = { Text("恢复阅读备份") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("reading-backup-preview")) {
                Text(preview.title, style = MaterialTheme.typography.titleMedium)
                Text(preview.author)
                if (preview.createdAt > 0) {
                    Text("备份时间：" + java.text.DateFormat.getDateTimeInstance().format(java.util.Date(preview.createdAt)))
                }
                BackupArchiveContents(preview)
                if (restoreTarget != null && preview.candidates.isNotEmpty()) {
                    BackupRestoreTargets(preview, target, busy, openBook) { target = it }
                }
                if (existingTarget) {
                    ExistingBookRestoreOptions(busy, versionCompatible, mode, restoreSelected != null) { mode = it }
                    if (versionCompatible && restoreSelected != null) {
                        ReadingFieldOption("书签", bookmarks, busy) { bookmarks = it }
                        ReadingFieldOption("笔记与划线", highlights, busy) { highlights = it }
                        ReadingFieldOption("阅读进度（使用备份位置）", progress, busy) { progress = it }
                        Text("未勾选的项目保留本机；恢复前保存完整阅读数据安全副本。")
                    }
                } else if (preview.content == BookBackupContent.FULL) {
                    Row {
                        Checkbox(appearance, { appearance = it }, enabled = !busy)
                        Text("同时恢复全局阅读设置")
                    }
                    Text("默认保留本机阅读设置；勾选后将替换所有图书共用的排版、背景和阅读显示设置。")
                }
                Text("图书备份不包含书源配置；书源需要单独导入。")
            }
        },
        confirmButton = {
            Button(
                onClick = { actions.apply(preview, target, appearance, options) },
                enabled = !busy && canRestore,
                modifier = Modifier.testTag("reading-backup-confirm"),
            ) { Text("恢复") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

private class ReadingRestoreActions(
    private val newBook: (Boolean) -> Unit,
    private val existing: ((BookBackupRestoreMode) -> Unit)?,
    private val targetBook: ((BookId, BookBackupRestoreMode) -> Unit)?,
    private val selected: ((BookId?, BookReadingRestoreOptions) -> Unit)?,
) {
    fun available(preview: ReadingBackupPreview, target: String?): Boolean = when {
        target == null -> false
        target.isNotEmpty() -> BookId(target) in preview.compatibleTargets && (targetBook != null || selected != null)
        preview.conflict -> preview.existingCompatible && (existing != null || selected != null)
        else -> preview.content == BookBackupContent.FULL
    }

    fun apply(preview: ReadingBackupPreview, target: String?, appearance: Boolean, options: BookReadingRestoreOptions) {
        val id = target?.takeIf { it.isNotEmpty() }?.let(::BookId)
        when {
            (preview.conflict || id != null) && selected != null -> selected(id, options)
            id != null -> targetBook?.invoke(id, options.mode)
            preview.conflict -> existing?.invoke(options.mode)
            else -> newBook(appearance)
        }
    }
}

@Composable
private fun BackupRestoreTargets(
    preview: ReadingBackupPreview,
    target: String?,
    busy: Boolean,
    openBook: ((BookId) -> Unit)?,
    select: (String) -> Unit,
) {
    Text("发现本机作品候选；仅正文版本兼容的目标可恢复阅读数据。")
    if (!preview.conflict && preview.content == BookBackupContent.FULL) {
        Row {
            RadioButton(target == "", { select("") }, enabled = !busy)
            Text("新增共存，保留本机已有书")
        }
    }
    preview.candidates.forEach { candidate ->
        val compatible = candidate.book.id in preview.compatibleTargets
        Row {
            RadioButton(
                target == candidate.book.id.value,
                { select(candidate.book.id.value) },
                enabled =
                    !busy && compatible,
            )
            Column {
                Text("${candidate.book.name} · ${candidate.book.author.ifBlank { "作者未知" }}")
                Text(if (compatible) "正文版本兼容，可恢复到此书" else "仅同作品线索，版本不兼容；保留本机")
                Text("来源：${candidate.book.origin.ifBlank { "未知来源" }} · 目录 ${candidate.book.totalChapterCount} 章")
                if (openBook != null) {
                    TextButton(onClick = { openBook(candidate.book.id) }, enabled = !busy) { Text("打开已有书") }
                }
            }
        }
    }
}

@Composable
private fun BackupArchiveContents(preview: ReadingBackupPreview) {
    Text(
        when {
            preview.content == BookBackupContent.READING_DATA -> "仅阅读数据，不含正文；需要本机已有对应原书。"
            preview.local -> "包含本地原件"
            else -> "已缓存 " + preview.cachedChapters + " / " + preview.totalChapters + " 章"
        },
    )
    if (preview.content == BookBackupContent.FULL &&
        (preview.cachedChapters < preview.totalChapters || preview.missingImages > 0)
    ) {
        Text("缓存节选，缺失内容不会自动下载。", color = MaterialTheme.colorScheme.error)
    }
    if (preview.imageCount > 0 || preview.missingImages > 0) {
        Text("漫画图片 " + preview.imageCount + " 张；缺失 " + preview.missingImages + " 张（已缓存章节内）")
        Text("跨设备恢复到漫画页，原屏幕的像素滚动偏移不保留。")
    }
    Text(
        "书签 " + preview.bookmarks + " 条，批注 " + preview.highlights + " 条" +
            if (preview.hasCover) "，含自定义封面" else "",
    )
    Text("解压后约 " + preview.expandedBytes / MIB + " MiB；恢复还需额外存储空间。")
    Text("字体：" + (preview.fontName ?: "内置字体") + "；背景：" + (preview.backgroundName ?: "内置主题"))
    Text("备份保留了当时的全局阅读设置。")
}

@Composable
private fun ExistingBookRestoreOptions(
    busy: Boolean,
    canRestore: Boolean,
    mode: BookBackupRestoreMode,
    selectFields: Boolean,
    select: (BookBackupRestoreMode) -> Unit,
) {
    Text("书架已有此书，保留本机正文、封面和排版。操作前自动保存阅读数据安全副本。")
    if (!canRestore) {
        Text("正文或书源版本不一致，无法直接恢复阅读记录。请先恢复对应原书。", color = MaterialTheme.colorScheme.error)
        return
    }
    BookBackupRestoreMode.entries.forEach { option ->
        Row {
            RadioButton(mode == option, { select(option) }, enabled = !busy)
            Text(
                when {
                    selectFields && option == BookBackupRestoreMode.MERGE_NOTES -> "合并所选书签和笔记"
                    selectFields -> "用备份替换所选书签和笔记"
                    option == BookBackupRestoreMode.MERGE_NOTES -> "合并书签和笔记，保留当前进度"
                    else -> "恢复备份进度、书签和笔记"
                },
            )
        }
    }
}

@Composable
private fun ReadingFieldOption(label: String, checked: Boolean, busy: Boolean, select: (Boolean) -> Unit) {
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Checkbox(checked, select, enabled = !busy)
        Text(label)
    }
}

private const val MIB = 1024 * 1024
