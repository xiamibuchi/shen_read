package io.shenread.core.data.localbook

import androidx.room.withTransaction
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.LocalDocumentEntity
import io.shenread.core.model.book.ReadingLocator
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/** Copies SQLite UTF-8 blobs in bounded chunks, including chapters larger than CursorWindow. */
internal class LegacyTxtMigration(private val database: ShenReadDatabase, private val files: LocalTextFiles) {
    suspend fun migrate(id: String): Boolean {
        val dao = database.chapterDao()
        val book = database.bookDao().getByUrl(id) ?: return false
        if (!book.origin.startsWith("loc_book")) return false
        val chapters = dao.getChapters(id)
        if (chapters.isEmpty()) return false
        val sizes = chapters.map { dao.contentByteLength("$id#${it.chapterIndex}") ?: return false }
        val work = File(files.root, "work-${UUID.randomUUID()}").apply { check(mkdirs()) }
        try {
            val body = File(work, "content.utf8")
            val starts = mutableListOf<Pair<String, Long>>()
            var written = 0L
            FileOutputStream(body).use { output ->
                for ((index, chapter) in chapters.withIndex()) {
                    starts += chapter.title to written
                    var offset = 0L
                    while (offset < sizes[index]) {
                        currentCoroutineContext().ensureActive()
                        val bytes = checkNotNull(dao.contentBytes("$id#${chapter.chapterIndex}", offset + 1, 65536))
                        check(bytes.isNotEmpty()) { "旧正文已变更，迁移取消" }
                        output.write(bytes)
                        offset += bytes.size
                        written += bytes.size
                    }
                }
                output.fd.sync()
            }
            val coroutine = currentCoroutineContext()
            val manifest = TxtFileCodec.indexLegacy(body, starts) { coroutine.ensureActive() }
            FileOutputStream(File(work, "manifest.json")).use { output ->
                output.write(files.gson.toJson(manifest).toByteArray())
                output.fd.sync()
            }
            val target = files.directory(id, manifest.revision)
            check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
            if (!target.exists()) check(work.renameTo(target))
            coroutine.ensureActive()
            withContext(NonCancellable) {
                database.withTransaction {
                    if (database.localDocumentDao().get(id) == null && database.bookDao().getByUrl(id) != null) {
                        for (mark in database.bookmarkDao().getByBook(id)) {
                            val chapter = manifest.chapters.getOrNull(mark.chapterIndex) ?: continue
                            val offset =
                                chapter.start + mark.charOffset.toLong().coerceIn(0, chapter.end - chapter.start)
                            val anchor =
                                ReadingLocator(manifest.revision, offset, mark.chapterIndex, resource = "legacy")
                            database.bookmarkDao().insert(mark.copy(locatorJson = files.gson.toJson(anchor)))
                        }
                        for (mark in database.highlightDao().getByBook(id)) {
                            val chapter = manifest.chapters.getOrNull(mark.chapterIndex) ?: continue
                            val anchor =
                                ReadingLocator(
                                    manifest.revision,
                                    chapter.start + mark.startOffset,
                                    mark.chapterIndex,
                                    resource = "legacy",
                                    endOffset = chapter.start + mark.endOffset,
                                )
                            database.highlightDao().upsert(mark.copy(locatorJson = files.gson.toJson(anchor)))
                        }
                        database.localDocumentDao().put(
                            LocalDocumentEntity(
                                id,
                                manifest.revision,
                                "legacy:$id:${manifest.revision}",
                                book.name + ".txt",
                                "UTF-8",
                                null,
                                id.takeIf { it.startsWith("content:") },
                            ),
                        )
                        dao.clearContents(id)
                    }
                }
            }
            return true
        } finally {
            work.deleteRecursively()
        }
    }
}
