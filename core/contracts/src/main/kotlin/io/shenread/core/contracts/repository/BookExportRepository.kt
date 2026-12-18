package io.shenread.core.contracts.repository

import io.shenread.core.model.book.*

interface BookExportRepository {
    suspend fun inspect(id: BookId): BookExportInfo
    suspend fun export(
        id: BookId,
        kind: BookExportKind,
        destination: String,
        applyReplacements: Boolean = false,
        allowPartial: Boolean = false,
        onProgress: (String) -> Unit = {},
    )
    suspend fun restoreBackup(uri: String): BookId
    suspend fun prepareReadingBackup(uri: String): ReadingBackupPreview
    suspend fun restoreReadingBackup(token: String, restoreAppearance: Boolean = false): BookId
    suspend fun discardReadingBackup(token: String)
    suspend fun restoreReadingData(token: String, mode: BookBackupRestoreMode): BookId = error("此版本不支持恢复已有图书的阅读记录")
    suspend fun restoreReadingDataTo(token: String, target: BookId, mode: BookBackupRestoreMode): BookId =
        error("此版本不支持选择恢复目标")
    suspend fun restoreReadingDataSelected(token: String, target: BookId?, options: BookReadingRestoreOptions): BookId =
        error("此版本不支持选择阅读数据字段")
    suspend fun backupHistory(): List<BookBackupHistory> = emptyList()
    suspend fun prepareBackupHistory(id: String): ReadingBackupPreview = error("安全副本不存在")
    suspend fun exportBackupHistory(id: String, destination: String) {
        error("安全副本不存在")
    }
}
