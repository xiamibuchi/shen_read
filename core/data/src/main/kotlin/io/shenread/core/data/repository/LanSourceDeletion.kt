package io.shenread.core.data.repository

import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.SourceBackupRepository

/** The backup lock is acquired before the DB transaction; selected rules must still match before deletion. */
internal class LanSourceDeletion(
    private val sources: BookSourceRepository,
    private val backups: SourceBackupRepository,
) {
    suspend fun delete(urls: Set<String>, transaction: suspend (suspend () -> Unit) -> Unit) {
        val expected = snapshot(urls)
        backups.create()
        transaction {
            require(snapshot(urls) == expected) { "所选书源已变化，请重新载入后删除；安全备份已保留" }
            sources.delete(urls)
        }
    }

    private suspend fun snapshot(urls: Set<String>): String {
        val selected = SourceBackupFormat.sources(sources.exportSelected(urls))
        require(selected.size() == urls.size) { "部分书源已不存在，请刷新列表" }
        return selected.toString()
    }
}
