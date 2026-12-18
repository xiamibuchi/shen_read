package io.shenread.core.contracts.repository

import io.shenread.core.model.source.*

interface SourceBackupRepository {
    suspend fun create(): SourceBackupFile
    suspend fun history(): List<SourceBackupFile>
    suspend fun export(id: String, uri: String)
    suspend fun prepare(uri: String): SourceBackupPreview
    suspend fun prepareLocal(id: String): SourceBackupPreview
    suspend fun discard(id: String)
    suspend fun restore(id: String, mode: SourceBackupRestoreMode): SourceBackupRestoreResult
    suspend fun destination(): SourceBackupDestination
    suspend fun listRemote(space: String): List<RemoteSourceBackup>

    /** Upload the same immutable snapshot on retry, even if the acknowledgement was lost. */
    suspend fun upload(id: String, space: String)
    suspend fun prepareRemote(file: RemoteSourceBackup): SourceBackupPreview
}
