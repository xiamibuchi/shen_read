package io.shenread.core.data.localbook

import androidx.room.withTransaction
import com.google.gson.Gson
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookChapterEntity
import io.shenread.core.database.entity.LocalDocumentEntity
import io.shenread.core.model.book.*
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

internal class TxtCorrectionEditor(private val database: ShenReadDatabase, private val files: LocalTextFiles) {
    private val dao get() = database.localDocumentDao()
    private val gson = Gson()
    private data class History(
        val previous: LocalDocumentEntity,
        val change: CorrectionChange,
        val changes: List<CorrectionChange>? = null,
    )

    suspend fun draft(id: BookId, resume: ReadingLocator, selection: ReadingLocator?): BookCorrection {
        val doc = requireNotNull(dao.get(id.value)) { "请先打开 TXT 正文" }
        require(doc.revision == resume.revision) { "正文已更新，请重新打开编辑" }
        require(selection == null || selection.revision == doc.revision) { "选文版本已失效，请重新选择" }
        val manifest = files.manifest(id.value, doc.revision, doc.indexName)
        val chapter = manifest.chapters[resume.chapterIndex]
        val start = selection?.offset ?: chapter.start
        val end = selection?.endOffset ?: chapter.end
        require(end - start <= TxtFileCodec.MAX_WINDOW) { "本章超过 128 Ki 字符，请使用选文修改" }
        require(start >= chapter.start && end <= chapter.end && start <= end) { "请在同一章内选择文字" }
        val text = files.read(id.value, manifest, start, end)
        return BookCorrection(
            id,
            doc.revision,
            "txt",
            chapter.title,
            listOf(CorrectionPart("$start:$end", text)),
            resume,
        )
    }

    suspend fun save(draft: BookCorrection, values: List<String>): ReadingLocator {
        require(values.size == 1 && values[0].length <= TxtFileCodec.MAX_WINDOW) { "编辑内容过长" }
        val doc = requireNotNull(dao.get(draft.bookId.value))
        require(doc.revision == draft.revision) { "正文已更新，请重新打开编辑" }
        val manifest = files.manifest(doc.bookUrl, doc.revision, doc.indexName)
        val part = draft.parts.single()
        val (start, end) = part.key.split(':').map(String::toLong)
        require(files.read(doc.bookUrl, manifest, start, end) == part.text) { "编辑快照已失效，请重新选择" }
        val value = values[0].replace("\r\n", "\n").replace('\r', '\n')
        if (part.text == value) return draft.resume
        val change = CorrectionChange.between(part.text, value, start)
        val changes = granularChanges(part.text, value, start, change)
        val working = File(files.root, "work-correction-" + UUID.randomUUID()).apply { check(mkdirs()) }
        try {
            val coroutine = currentCoroutineContext()
            val source = File(files.directory(doc.bookUrl, doc.revision), "content.utf8")
            val raw = File(working, "edited.utf8")
            source.reader(Charsets.UTF_8).use { input ->
                raw.writer(Charsets.UTF_8).use { output ->
                    copyChars(input, output, change.start) { coroutine.ensureActive() }
                    copyChars(input, null, change.end - change.start) { coroutine.ensureActive() }
                    output.write(change.text)
                    val buffer = CharArray(COPY_BUFFER)
                    while (true) {
                        coroutine.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
            val updated = TxtFileCodec.normalize(
                raw,
                File(working, "content.utf8"),
                "UTF-8",
                manifest.tocRule.takeUnless { it == "LEGACY" } ?: "AUTO",
                coroutine::ensureActive,
            )
                .copy(originalAvailable = manifest.originalAvailable)
            val destination = files.directory(doc.bookUrl, updated.revision).apply { mkdirs() }
            val body = File(destination, "content.utf8")
            if (!body.exists()) check(File(working, "content.utf8").renameTo(body))
            check(TxtFileCodec.hash(body) == updated.revision) { "校订正文校验失败" }
            PublicationFileVerification.record(body, updated.revision)
            if (!doc.rawHash.startsWith("legacy:")) {
                val original = files.original(files.directory(doc.bookUrl, doc.revision), doc.rawHash)
                val preserved = files.originalVariant(destination, doc.rawHash)
                if (original.isFile && !preserved.exists()) original.copyTo(preserved)
            }
            val index = "index-" + UUID.randomUUID() + ".json"
            write(File(destination, index), gson.toJson(updated))
            write(File(destination, "correction-$index"), gson.toJson(History(doc, change, changes)))
            coroutine.ensureActive()
            return publish(
                doc,
                doc.copy(revision = updated.revision, indexName = index),
                updated,
                changes,
                draft.resume,
            )
        } finally {
            working.deleteRecursively()
        }
    }

    suspend fun undo(id: BookId, resume: ReadingLocator): ReadingLocator {
        val doc = requireNotNull(dao.get(id.value))
        require(doc.revision == resume.revision) { "正文已更新，请重新打开图书" }
        val historyFile = File(files.directory(doc.bookUrl, doc.revision), "correction-" + doc.indexName)
        require(historyFile.isFile) { "没有可撤销的校订" }
        val history = historyFile.reader().use { gson.fromJson(it, History::class.java) }
        val previous = history.previous
        val manifest = files.manifest(previous.bookUrl, previous.revision, previous.indexName)
        var delta = 0L
        val inverse = (history.changes ?: listOf(history.change)).sortedBy { it.start }.map { change ->
            val oldText = TxtFileCodec.read(
                File(files.directory(previous.bookUrl, previous.revision), "content.utf8"),
                manifest,
                change.start,
                change.end,
            )
            val start = change.start + delta
            delta += change.text.length - (change.end - change.start)
            CorrectionChange(start, start + change.text.length, oldText)
        }
        return publish(doc, previous, manifest, inverse, resume)
    }

    private suspend fun publish(
        old: LocalDocumentEntity,
        next: LocalDocumentEntity,
        manifest: TxtManifest,
        changes: List<CorrectionChange>,
        resume: ReadingLocator,
    ): ReadingLocator = withContext(NonCancellable) {
        fun move(anchor: ReadingLocator): ReadingLocator {
            fun moved(offset: Long) = changes.sortedByDescending { it.start }.fold(offset) { value, change ->
                change.move(value)
            }.coerceIn(0, manifest.length)
            val offset = moved(anchor.offset)
            val chapter = manifest.chapters.indexOfLast { it.start <= offset }.coerceAtLeast(0)
            return anchor.copy(
                revision = next.revision, offset = offset, chapterIndex = chapter,
                offsetInChapter = offset - manifest.chapters[chapter].start,
                endOffset = anchor.endOffset?.let(::moved), quote = "", before = "", after = "",
                chapterTitle = manifest.chapters[chapter].title,
            )
        }
        database.withTransaction {
            check(dao.get(old.bookUrl) == old) { "正文已更新，本次校订未覆盖，请重新编辑" }
            dao.put(next)
            database.chapterDao().deleteChapters(old.bookUrl)
            database.chapterDao().upsertChapters(
                manifest.chapters.mapIndexed { index, chapter ->
                    BookChapterEntity(old.bookUrl, index, chapter.title, url = "txt:" + next.revision + ":$index")
                },
            )
            database.chapterDao().updateChapterCount(old.bookUrl, manifest.chapters.size)
            CorrectionAnchors(database).move(old.bookUrl, old.revision, ::move)
        }
        move(resume)
    }

    suspend fun file(id: BookId): File {
        val doc = requireNotNull(dao.get(id.value)) { "TXT 不存在" }
        files.manifest(doc.bookUrl, doc.revision, doc.indexName)
        return File(files.directory(doc.bookUrl, doc.revision), "content.utf8")
    }

    private fun write(file: File, text: String) = FileOutputStream(file).use {
        it.write(text.toByteArray(Charsets.UTF_8))
        it.fd.sync()
    }

    // Wholesale chapter rewrites have no fine-grained correspondence; clamp anchors within that range.
    private fun granularChanges(old: String, new: String, start: Long, fallback: CorrectionChange) = try {
        CorrectionDiff.changes(old, new, start)
    } catch (_: IllegalStateException) {
        listOf(fallback)
    }

    private fun copyChars(input: java.io.Reader, output: java.io.Writer?, length: Long, check: () -> Unit) {
        var remaining = length
        val buffer = CharArray(COPY_BUFFER)
        while (remaining > 0) {
            check()
            val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            require(count > 0) { "正文范围已失效" }
            output?.write(buffer, 0, count)
            remaining -= count
        }
    }

    private companion object {
        const val COPY_BUFFER = 32 * 1024
    }
}
