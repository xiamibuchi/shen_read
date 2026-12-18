package io.shenread.core.data.repository

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.data.localbook.EpubCorrectionFiles
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.LocalEpub
import java.io.File
import javax.inject.Inject

/** Keep the imported original and immutable correction chain together without rewriting either. */
class ReadingBackupEpub @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: ShenReadDatabase,
) {
    private suspend fun original(id: BookId): LocalEpub? {
        val row = database.localPublicationDao().get(id.value)?.takeIf { it.format == "epub" } ?: return null
        return LocalEpub(
            File(File(File(context.filesDir, "local-publications"), row.rawHash), "archive.zip").path,
            row.rawHash,
        )
    }

    internal suspend fun identity(id: BookId): String? = original(id)?.let { EpubCorrectionFiles.current(it).revision }

    internal suspend fun snapshot(id: BookId, directory: File): List<String> {
        val original = original(id) ?: return emptyList()
        val revisions = EpubCorrectionFiles.revisions(original)
        for (revision in revisions.drop(1).distinct()) {
            val name = "corrected-$revision.epub"
            val source = File(File(original.path).parentFile, name)
            require(source.isFile && ReadingArchiveFiles.hash(source) == revision) { "校订副本缺失或损坏" }
            source.copyTo(File(directory, name))
        }
        return revisions
    }

    internal fun validate(archive: BookReadingArchive, directory: File) {
        val revisions = archive.epubRevisions
        if (revisions.isEmpty()) return
        require(
            archive.payload != null && revisions.size <= 1000 &&
                revisions.all { it.matches(Regex("[a-f0-9]{64}")) } &&
                archive.hashes[archive.payload] == revisions.first() &&
                archive.contentIdentity == revisions.last(),
        ) { "EPUB 校订版本记录无效" }
        for (revision in revisions.drop(1)) {
            val name = "corrected-$revision.epub"
            require(archive.hashes[name] == revision && File(directory, name).isFile) { "EPUB 校订副本缺失" }
        }
    }

    internal suspend fun restore(id: BookId, archive: BookReadingArchive, directory: File) {
        if (archive.epubRevisions.isEmpty()) return
        val original = requireNotNull(original(id)) { "备份校订内容与图书格式不符" }
        require(original.revision == archive.epubRevisions.first()) { "备份校订原件不符" }
        for (revision in archive.epubRevisions.drop(1).distinct()) {
            val name = "corrected-$revision.epub"
            File(directory, name).copyTo(File(File(original.path).parentFile, name), overwrite = true)
        }
        EpubCorrectionFiles.publish(original, archive.epubRevisions)
    }
}
