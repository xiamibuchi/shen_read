package io.shenread.core.data.repository

import android.content.Context
import android.net.Uri
import com.google.gson.Gson
import io.shenread.core.model.book.BookBackupContent
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ShelfRestorePaused
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** A shelf manifest and one independently validated reading archive for each local book. */
internal class ShelfArchive(private val context: Context, private val backups: BookReadingBackupRepository) {
    suspend fun preview(uri: String): Int {
        val snapshot = Gson().fromJson(inspect(uri).toString(Charsets.UTF_8), ShelfManifest::class.java)
        return snapshot.books.size
    }

    /** Called on a private staged copy. Verify all nested assets before exposing choices. */
    suspend fun inspect(uri: String): ByteArray {
        val file = File(java.net.URI(uri))
        require(file.length() in 1..ARCHIVE_LIMIT) { "书架备份大小无效" }
        return ZipFile(file).use { zip ->
            val entries = zip.entries().asSequence().toList()
            require(entries.map { it.name }.distinct().size == entries.size) { "书架备份含重复条目" }
            val entry = requireNotNull(zip.getEntry(MANIFEST)) { "书架备份缺少清单" }
            val coroutine = currentCoroutineContext()
            val bytes = zip.getInputStream(entry).use { input ->
                java.io.ByteArrayOutputStream().also {
                    ReadingArchiveFiles.copy(input, it, ReadingArchiveFiles.METADATA_LIMIT, coroutine::ensureActive)
                }.toByteArray()
            }
            val snapshot = Gson().fromJson(bytes.toString(Charsets.UTF_8), ShelfManifest::class.java)
            validateManifest(snapshot)
            val names =
                snapshot.books.filter { it.origin.startsWith("loc_book") }.indices.map(::bookName).toSet() + MANIFEST
            require(
                entries.size == names.size && entries.all {
                    !it.isDirectory && it.name in names
                },
            ) { "书架备份图书条目不完整或无效" }
            val bookFile = File.createTempFile("shelf-check-", ".lgrb", context.cacheDir)
            try {
                var expanded = 0L
                snapshot.books.filter { it.origin.startsWith("loc_book") }.forEachIndexed { index, book ->
                    expanded += extract(zip, bookName(index), bookFile)
                    require(expanded <= ARCHIVE_LIMIT) { "书架备份解压后超过 8 GiB" }
                    val preview = backups.prepare(Uri.fromFile(bookFile).toString())
                    try {
                        require(
                            preview.local && preview.content == BookBackupContent.FULL &&
                                backups.stagedBookId(preview.token) == book.bookUrl,
                        ) { "本地图书与清单不匹配" }
                    } finally {
                        backups.discard(preview.token)
                    }
                }
            } finally {
                bookFile.delete()
            }
            bytes
        }
    }

    @Suppress("TooGenericExceptionCaught") // Document providers can fail with arbitrary exceptions.
    suspend fun export(uri: String, snapshot: ShelfManifest, manifest: ByteArray) {
        val staged = File.createTempFile("shelf-export-", ".zip", context.cacheDir)
        val bookFile = File.createTempFile("shelf-book-", ".lgrb", context.cacheDir)
        try {
            ZipOutputStream(staged.outputStream().buffered()).use { zip ->
                zip.putNextEntry(ZipEntry(MANIFEST))
                zip.write(manifest)
                zip.closeEntry()
                snapshot.books.filter { it.origin.startsWith("loc_book") }.forEachIndexed { index, book ->
                    currentCoroutineContext().ensureActive()
                    backups.export(BookId(book.bookUrl), bookFile, progress = {})
                    zip.putNextEntry(ZipEntry(bookName(index)))
                    bookFile.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
            check(staged.length() <= ARCHIVE_LIMIT) { "书架备份超过 8 GiB 上限" }
            try {
                val coroutine = currentCoroutineContext()
                checkNotNull(context.contentResolver.openOutputStream(Uri.parse(uri), "wt")) { "无法写入备份文件" }
                    .use { output ->
                        staged.inputStream().use {
                            ReadingArchiveFiles.copy(it, output, ARCHIVE_LIMIT, coroutine::ensureActive)
                        }
                    }
            } catch (error: Exception) {
                runCatching { context.contentResolver.delete(Uri.parse(uri), null, null) }
                throw error
            }
        } finally {
            staged.delete()
            bookFile.delete()
        }
    }

    @Suppress("TooGenericExceptionCaught", "ThrowsCount") // Report partial publication for any restore failure.
    suspend fun restore(
        uri: String,
        shouldRestore: (String) -> Boolean = { true },
        beforeRestore: suspend () -> Unit = {},
        beforeBook: suspend () -> Unit = {},
        afterBook: suspend (String) -> Unit = {},
        restoreManifest: suspend (ByteArray) -> String,
    ): String {
        val staged = File.createTempFile("shelf-restore-", ".zip", context.cacheDir)
        val bookFile = File.createTempFile("shelf-book-", ".lgrb", context.cacheDir)
        var restored = 0
        try {
            val coroutine = currentCoroutineContext()
            checkNotNull(context.contentResolver.openInputStream(Uri.parse(uri))) { "无法读取备份文件" }.use { input ->
                staged.outputStream().use {
                    ReadingArchiveFiles.copy(input, it, ARCHIVE_LIMIT, coroutine::ensureActive)
                }
            }
            ZipFile(staged).use { zip ->
                val entries = zip.entries().asSequence().toList()
                require(entries.map { it.name }.distinct().size == entries.size) { "书架备份含重复条目" }
                val manifestEntry = requireNotNull(zip.getEntry(MANIFEST)) { "书架备份缺少清单" }
                val manifest = zip.getInputStream(manifestEntry).use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    ReadingArchiveFiles.copy(input, output, ReadingArchiveFiles.METADATA_LIMIT, coroutine::ensureActive)
                    output.toByteArray()
                }
                val snapshot = Gson().fromJson(manifest.toString(Charsets.UTF_8), ShelfManifest::class.java)
                validateManifest(snapshot)
                val locals = snapshot.books.filter { it.origin.startsWith("loc_book") }
                val names = locals.indices.map(::bookName).toSet() + MANIFEST
                require(entries.size == names.size && entries.all { !it.isDirectory && it.name in names }) {
                    "书架备份图书条目不完整或无效"
                }
                var total = 0L
                // Validate every nested archive and its identity before changing the shelf.
                locals.forEachIndexed { index, book ->
                    total += extract(zip, bookName(index), bookFile)
                    require(total <= ARCHIVE_LIMIT) { "书架备份解压后超过 8 GiB" }
                    val preview = backups.prepare(Uri.fromFile(bookFile).toString())
                    try {
                        require(
                            preview.local && preview.content == BookBackupContent.FULL &&
                                backups.stagedBookId(preview.token) == book.bookUrl,
                        ) { "本地图书与清单不匹配" }
                    } finally {
                        backups.discard(preview.token)
                    }
                }
                beforeRestore()
                locals.forEachIndexed { index, _ ->
                    if (!shouldRestore(locals[index].bookUrl)) return@forEachIndexed
                    beforeBook()
                    extract(zip, bookName(index), bookFile)
                    val preview = backups.prepare(Uri.fromFile(bookFile).toString())
                    try {
                        if (preview.conflict) {
                            error("预览后本地图书已存在，请重新预览；当前图书与进度已保留")
                        } else {
                            backups.restoreStaged(preview.token, false)
                            restored++
                        }
                        afterBook(locals[index].bookUrl)
                    } finally {
                        backups.discard(preview.token)
                    }
                }
                return "已恢复 $restored 本本地书。" + restoreManifest(manifest)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (pause: ShelfRestorePaused) {
            throw pause
        } catch (error: Exception) {
            if (restored >
                0
            ) {
                throw IllegalStateException("恢复中断，已恢复 $restored 本本地书；可重新选择备份继续。${error.message.orEmpty()}", error)
            }
            throw error
        } finally {
            staged.delete()
            bookFile.delete()
        }
    }

    private suspend fun extract(zip: ZipFile, name: String, target: File): Long {
        val coroutine = currentCoroutineContext()
        return zip.getInputStream(requireNotNull(zip.getEntry(name))).use { input ->
            target.outputStream().use {
                ReadingArchiveFiles.copy(input, it, ReadingArchiveFiles.ARCHIVE_LIMIT, coroutine::ensureActive)
            }
        }
    }

    private fun bookName(index: Int) = "books/$index.lgrb"

    companion object {
        fun isArchive(context: Context, uri: String): Boolean =
            checkNotNull(context.contentResolver.openInputStream(Uri.parse(uri))) { "无法读取备份文件" }.use {
                it.read() == 'P'.code && it.read() == 'K'.code
            }

        const val MANIFEST = "bookshelf.json"
        const val ARCHIVE_LIMIT = 8L * 1024 * 1024 * 1024
    }
}
