package io.shenread.core.model.source

data class SourceBackupFile(val id: String, val createdAt: Long, val count: Int, val safety: Boolean = false)
data class SourceBackupEntry(val name: String, val url: String, val changed: Boolean, val existing: Boolean)
data class SourceBackupPreview(val id: String, val createdAt: Long, val entries: List<SourceBackupEntry>) {
    val added: Int get() = entries.count { !it.existing }
    val changed: Int get() = entries.count { it.changed }
}
enum class SourceBackupRestoreMode { KEEP_EXISTING, UPDATE_MATCHING }
data class SourceBackupDestination(val space: String, val label: String, val available: Boolean)
data class RemoteSourceBackup(val name: String, val objectId: String, val space: String, val createdAt: Long)
data class SourceBackupRestoreResult(val added: Int, val updated: Int, val safetyId: String?)
