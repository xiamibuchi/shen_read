package io.shenread.core.data.remotelibrary

import io.shenread.core.archive.ArchiveEngines
import io.shenread.core.archive.ArchiveFormat
import io.shenread.core.epub.EpubPackageGuard
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.zip.ZipFile

/** A book bundle is distinct from an EPUB, a reader backup or an image-only comic archive. */
internal object LibraryArchives {
    suspend fun entries(file: File): List<String> {
        val zip = file.inputStream().use { it.read() == 80 && it.read() == 75 }
        if (!zip && ArchiveFormat.detect(file) == null) return emptyList()
        if (zip && (
                EpubPackageGuard.isEpub(file) || ZipFile(file).use {
                    it.getEntry("backup.json") != null && it.getEntry("manifest.json") != null
                }
                )
        ) {
            return emptyList()
        }
        val coroutine = currentCoroutineContext()
        return ArchiveEngines.forFile(file).inspect(file, coroutine::ensureActive).filter {
            !it.directory && it.name.substringAfterLast('.', "").lowercase() in
                setOf("txt", "text", "epub", "pdf", "mobi", "azw", "azw3", "azw4")
        }.map { it.name }
    }

    suspend fun extract(file: File, entry: String, destination: File): File {
        val coroutine = currentCoroutineContext()
        val engine = ArchiveEngines.forFile(file)
        val item =
            requireNotNull(engine.inspect(file, coroutine::ensureActive).find { it.name == entry && !it.directory }) {
                "压缩包内原图书已移除，请重新选择"
            }
        check(destination.isDirectory || destination.mkdirs())
        val name = entry.substringAfterLast('/').substringAfterLast('\\').replace(Regex("""[\x00-\x1f<>:"|?*]"""), "_")
        require(name.isNotBlank() && name !in setOf(".", ".."))
        val target = File(destination, name)
        target.outputStream().use { engine.extract(file, item, it, coroutine::ensureActive) }
        return target
    }
}
