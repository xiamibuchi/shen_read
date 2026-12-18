package io.shenread.core.data.localbook

import android.util.AtomicFile
import com.google.gson.Gson
import io.shenread.core.model.book.LocalEpub
import java.io.File

/** Immutable archives plus one atomic history pointer. Imported originals are never overwritten. */
internal object EpubCorrectionFiles {
    private val gson = Gson()
    private data class History(val revisions: List<String>)
    private val hashPattern = Regex("[a-f0-9]{64}")

    fun revisions(original: LocalEpub): List<String> {
        val pointer = AtomicFile(File(File(original.path).parentFile, "corrections.json"))
        if (!pointer.baseFile.exists() &&
            !File(pointer.baseFile.path + ".bak").exists()
        ) {
            return listOf(original.revision)
        }
        val history = pointer.openRead().reader().use { gson.fromJson(it, History::class.java) }
        require(
            history.revisions.isNotEmpty() && history.revisions.first() == original.revision &&
                history.revisions.all { it.matches(hashPattern) },
        ) { "校订记录损坏，请恢复备份" }
        return history.revisions
    }

    fun current(
        original: LocalEpub,
        verify: (File, String) -> Unit = { file, hash ->
            require(file.isFile && TxtFileCodec.hash(file) == hash) { "校订副本校验失败，原件仍保留" }
        },
    ): LocalEpub {
        val revision = revisions(original).last()
        if (revision == original.revision) return original
        val file = File(File(original.path).parentFile, "corrected-$revision.epub")
        verify(file, revision)
        return original.copy(path = file.path, revision = revision)
    }

    fun publish(original: LocalEpub, revisions: List<String>) {
        val pointer = AtomicFile(File(File(original.path).parentFile, "corrections.json"))
        val output = pointer.startWrite()
        try {
            output.write(gson.toJson(History(revisions)).toByteArray(Charsets.UTF_8))
            pointer.finishWrite(output)
        } catch (error: java.io.IOException) {
            pointer.failWrite(output)
            throw error
        }
    }
}
