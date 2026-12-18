package io.shenread.feature.bookshelf

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import io.shenread.core.domain.localbook.LocalImportItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.Locale

internal data class LocalImportCandidate(
    val item: LocalImportItem,
    val folder: String = "",
    val supported: Boolean = true,
)

internal data class LocalImportScan(val entries: List<LocalImportCandidate>, val warnings: List<String> = emptyList())

internal suspend fun scanImportFiles(resolver: ContentResolver, uris: List<Uri>): LocalImportScan =
    withContext(Dispatchers.IO) {
        val entries = uris.distinct().take(SCAN_LIMIT).map { uri ->
            ensureActive()
            val name = runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            }.getOrNull()
            LocalImportCandidate(LocalImportItem(uri.toString(), name ?: "未命名文件"))
        }
        LocalImportScan(entries, if (uris.size > SCAN_LIMIT) listOf("仅检查前 ${SCAN_LIMIT} 个文件") else emptyList())
    }

internal suspend fun scanImportTree(resolver: ContentResolver, tree: Uri): LocalImportScan =
    withContext(Dispatchers.IO) { ImportTreeScanner(resolver, tree).scan() }

private data class ImportFolder(val id: String, val path: String, val depth: Int)

private class ImportTreeScanner(private val resolver: ContentResolver, private val tree: Uri) {
    private val entries = mutableListOf<LocalImportCandidate>()
    private val warnings = mutableListOf<String>()
    private val visited = mutableSetOf<String>()
    private var scanned = 0

    // A failed provider directory is recorded while scanning its readable siblings.
    @Suppress("TooGenericExceptionCaught")
    suspend fun scan(): LocalImportScan {
        val pending = ArrayDeque<ImportFolder>()
        val root = DocumentsContract.getTreeDocumentId(tree)
        visited += root
        pending.add(ImportFolder(root, "", 0))
        while (pending.isNotEmpty() && scanned < SCAN_LIMIT) {
            currentCoroutineContext().ensureActive()
            val folder = pending.removeFirst()
            try {
                readChildren(folder, pending)
            } catch (error: CancellationException) {
                throw error
            } catch (error: RuntimeException) {
                warnings += "无法读取 ${folder.path.ifEmpty { "所选目录" }}：${error.localizedMessage ?: "访问失败"}"
            }
        }
        if (scanned == SCAN_LIMIT) warnings += "已达到 ${SCAN_LIMIT} 项扫描上限，结果可能不完整"
        val sorted = entries.distinctBy { it.item.uri }
            .sortedWith(compareBy({ it.folder }, { it.item.name.lowercase(Locale.ROOT) }))
        return LocalImportScan(sorted, warnings)
    }

    private suspend fun readChildren(folder: ImportFolder, pending: ArrayDeque<ImportFolder>) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder.id)
        val projection = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        val jobContext = currentCoroutineContext()
        requireNotNull(resolver.query(children, projection, null, null, null)) { "文件提供方未返回目录" }.use { cursor ->
            while (scanned < SCAN_LIMIT && cursor.moveToNext()) {
                jobContext.ensureActive()
                scanned++
                val id = cursor.getString(0) ?: continue
                val name = cursor.getString(1)?.replace('/', '／') ?: "未命名"
                if (cursor.getString(2) == Document.MIME_TYPE_DIR) {
                    val path = listOf(folder.path, name).filter { it.isNotEmpty() }.joinToString("/")
                    if (folder.depth >= MAX_DEPTH) {
                        warnings += "目录层级超出上限：$path"
                    } else if (visited.add(id)) {
                        pending.add(ImportFolder(id, path, folder.depth + 1))
                    }
                } else {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                    val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    entries += LocalImportCandidate(
                        LocalImportItem(uri.toString(), name),
                        folder.path,
                        extension in eligibleExtensions,
                    )
                }
            }
        }
    }
}

private const val SCAN_LIMIT = 2_000
private const val MAX_DEPTH = 20
private val eligibleExtensions = setOf(
    "", "txt", "text", "epub", "pdf", "cbz", "zip", "cbr", "rar", "7z", "cb7",
    "mobi", "azw", "azw3", "azw4", "prc", "mp3", "mp4", "m4a", "m4v", "wav",
    "flac", "aac", "ogg", "opus", "mkv", "webm", "mov", "avi", "3gp",
)
