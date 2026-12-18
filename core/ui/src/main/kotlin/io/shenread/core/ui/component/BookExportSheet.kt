package io.shenread.core.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.EdgeToEdgeSheet
import io.shenread.core.designsystem.component.RadioButton
import io.shenread.core.designsystem.component.ShenLinearProgress
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookExportSheet(
    info: BookExportInfo,
    busy: Boolean,
    status: String?,
    onExport: (BookExportKind, Boolean, Boolean) -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    correctedExport: CorrectedBookExport? = null,
) {
    var selectedKind by rememberSaveable(info.options) { mutableStateOf(info.options.firstOrNull()?.kind) }
    var displayed by rememberSaveable { mutableStateOf(false) }
    var partial by rememberSaveable { mutableStateOf(false) }
    val selected = info.options.firstOrNull { it.kind == selectedKind }
    val availableFileNames = remember(info.options, correctedExport?.fileName) {
        info.options.map { it.fileName } + listOfNotNull(correctedExport?.fileName)
    }
    val onlyBackup = info.options.isNotEmpty() && info.options.all { it.kind.isBackup } && correctedExport == null
    val showScope = !info.isLocal && selected?.kind?.hasCachedContent == true
    val showReplacements = !info.isLocal && selected?.kind in textExportKinds
    EdgeToEdgeSheet(onDismissRequest = onDismiss, maxWidth = 480.dp) {
        Text(
            if (onlyBackup) "阅读备份" else "导出图书",
            Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
            style = MaterialTheme.typography.titleLarge,
        )
        Column(
            Modifier.fillMaxWidth().weight(1f, fill = false)
                .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        ) {
            BookExportOptions(info, selectedKind, busy, correctedExport != null) { selectedKind = it }
            if (!info.isLocal && info.options.any { it.kind.hasCachedContent }) {
                ExportScope(
                    info,
                    showScope,
                    showReplacements,
                    partial,
                    displayed,
                    enabled = !busy,
                    onPartial = { partial = it },
                    onDisplayed = { displayed = it },
                )
            }
        }
        BookExportFooter(
            selected?.fileName ?: correctedExport?.fileName,
            availableFileNames,
            status,
            busy,
            selected != null || correctedExport != null,
            onCancel,
            onDismiss,
        ) {
            if (selected == null) {
                correctedExport?.launch?.invoke()
            } else {
                onExport(selected.kind, displayed && showReplacements, partial && showScope)
            }
        }
    }
}

@Composable
private fun ExportScope(
    info: BookExportInfo,
    showScope: Boolean,
    showReplacements: Boolean,
    partial: Boolean,
    displayed: Boolean,
    enabled: Boolean,
    onPartial: (Boolean) -> Unit,
    onDisplayed: (Boolean) -> Unit,
) {
    Box(Modifier.reserveSpaceWhenHidden(showScope)) {
        SettingsFormSection("导出范围", dividerAfter = false) {
            Text(
                "已缓存 ${info.cachedChapters} / ${info.totalChapters} 章",
                Modifier.padding(horizontal = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SettingsFormSwitch("仅导出已缓存内容", "导出全本前，请先下载缺失内容", partial, enabled, onPartial)
            if (info.options.any { it.kind in textExportKinds }) {
                Box(Modifier.reserveSpaceWhenHidden(showReplacements)) {
                    SettingsFormSwitch("应用替换规则", "关闭时导出原文", displayed, enabled, onDisplayed)
                }
            }
        }
    }
}

/** Fit the tallest available selection at the current width and font size. */
private fun Modifier.reserveSpaceWhenHidden(visible: Boolean): Modifier {
    if (visible) return this
    return clearAndSetSemantics { hideFromAccessibility() }.layout { measurable, constraints ->
        val content = measurable.measure(constraints)
        layout(content.width, content.height) {}
    }
}

@Composable
private fun BookExportOptions(
    info: BookExportInfo,
    selectedKind: BookExportKind?,
    busy: Boolean,
    correctedAvailable: Boolean,
    select: (BookExportKind?) -> Unit,
) {
    val formats = info.options.filterNot { it.kind.isBackup }
    val backups = info.options.filter { it.kind.isBackup }
    Column(Modifier.selectableGroup()) {
        if (formats.isNotEmpty() || correctedAvailable) {
            SettingsFormSection("文件格式", dividerAfter = backups.isNotEmpty(), topPadding = 0.dp) {
                formats.forEach { option ->
                    ExportOptionRow(option.kind, option.kind == selectedKind, !busy) { select(option.kind) }
                }
                if (correctedAvailable) ExportOptionRow(null, selectedKind == null, !busy) { select(null) }
            }
        }
        if (backups.isNotEmpty()) {
            SettingsFormSection("备份内容", dividerAfter = false, topPadding = 0.dp) {
                backups.forEach { option ->
                    ExportOptionRow(option.kind, option.kind == selectedKind, !busy) { select(option.kind) }
                }
                Text(
                    info.backupUnavailableReason ?: "书源配置可在书源管理中单独备份",
                    Modifier.padding(start = 4.dp, top = 8.dp, end = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (formats.isEmpty() && backups.isEmpty() && !correctedAvailable) {
            Text(info.backupUnavailableReason ?: "暂无可用导出方式")
        }
    }
}

@Composable
private fun ExportOptionRow(kind: BookExportKind?, selected: Boolean, enabled: Boolean, select: () -> Unit) {
    val (label, summary) = when (kind) {
        BookExportKind.ORIGINAL -> "原件" to "保留原始文件格式"
        BookExportKind.TXT -> "TXT 正文" to "纯文本 · UTF-8"
        BookExportKind.EPUB -> "EPUB 正文" to "电子书 · 保留章节目录"
        BookExportKind.CBZ -> "CBZ 漫画" to "打包已下载的漫画图片"
        BookExportKind.READING_BACKUP -> "完整阅读备份" to "原件或正文、阅读数据、排版和资源"
        BookExportKind.READING_DATA_BACKUP -> "仅阅读数据" to "进度、书签、批注和排版，不含正文"
        null -> "校订版" to "包含已保存的正文校订"
    }
    SettingsFormRow(
        label,
        summary,
        trailing = { RadioButton(selected = selected, onClick = null, enabled = enabled) },
        modifier = Modifier.testTag("book-export-" + (kind?.name?.lowercase() ?: "corrected"))
            .clip(MaterialTheme.shapes.small)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = select)
            .padding(horizontal = 8.dp),
    )
}

@Composable
private fun BookExportFooter(
    fileName: String?,
    availableFileNames: List<String>,
    status: String?,
    busy: Boolean,
    canExport: Boolean,
    cancel: () -> Unit,
    dismiss: () -> Unit,
    export: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().testTag("book-export-footer")) {
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (busy) ShenLinearProgress(Modifier.fillMaxSize()) else HorizontalDivider()
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            if (!busy && fileName != null) {
                BookExportFileName(fileName, availableFileNames)
            }
            if (status != null) {
                Text(
                    status,
                    Modifier.padding(start = 4.dp, bottom = 6.dp).testTag("book-export-status")
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (busy) {
                    TextButton(onClick = cancel) { Text("取消导出") }
                } else {
                    TextButton(onClick = dismiss) { Text("取消") }
                    Button(
                        onClick = export,
                        enabled = canExport,
                        modifier = Modifier.testTag("book-export-confirm"),
                    ) { Text("选择保存位置") }
                }
            }
        }
    }
}

@Composable
private fun BookExportFileName(fileName: String, availableFileNames: List<String>) {
    val style = MaterialTheme.typography.bodySmall
    val measurer = rememberTextMeasurer(cacheSize = availableFileNames.size)
    Layout(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 6.dp),
        content = {
            Text(
                fileName,
                style = style,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
    ) { children, constraints ->
        val labelConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val label = children.single().measure(labelConstraints)
        // Fallback fonts can make one filename taller even when both fit on a single line.
        val tallest = availableFileNames.maxOf {
            measurer.measure(
                it,
                style = style,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                constraints = labelConstraints,
            ).size.height
        }
        val height = maxOf(label.height, tallest, constraints.minHeight).coerceAtMost(constraints.maxHeight)
        layout(constraints.maxWidth, height) { label.placeRelative(0, (height - label.height) / 2) }
    }
}

private val BookExportKind.isBackup: Boolean
    get() = this == BookExportKind.READING_BACKUP || this == BookExportKind.READING_DATA_BACKUP

private val textExportKinds = setOf(BookExportKind.TXT, BookExportKind.EPUB)

private val BookExportKind.hasCachedContent: Boolean
    get() = this in textExportKinds || this == BookExportKind.CBZ || this == BookExportKind.READING_BACKUP
