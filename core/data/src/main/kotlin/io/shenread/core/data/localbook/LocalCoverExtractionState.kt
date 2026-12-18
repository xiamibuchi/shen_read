package io.shenread.core.data.localbook

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Versioned with the derived artwork; the caller serializes access to each original directory. */
internal class LocalCoverExtractionState(directory: File) {
    private val state = File(directory, "cover-v1.state")

    /** A normal empty result is final. Exceptions have a finite budget across process restarts. */
    @Suppress("TooGenericExceptionCaught")
    suspend fun extract(action: suspend () -> Boolean) {
        val previous = if (state.isFile && state.length() <= MAX_STATE_BYTES) state.readText() else ""
        if (previous == ABSENT) return
        val failures = previous.toIntOrNull()?.coerceIn(0, MAX_FAILURES) ?: 0
        try {
            currentCoroutineContext().ensureActive()
            val available = action()
            currentCoroutineContext().ensureActive()
            if (available) {
                Files.deleteIfExists(state.toPath())
            } else {
                persist(ABSENT)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            try {
                persist(if (failures + 1 >= MAX_FAILURES) ABSENT else (failures + 1).toString())
            } catch (storage: Exception) {
                failure.addSuppressed(storage)
            }
            throw failure
        }
    }

    private fun persist(value: String) {
        val temporary = File(state.parentFile, state.name + ".part")
        try {
            FileOutputStream(temporary).use {
                it.write(value.toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            Files.move(
                temporary.toPath(),
                state.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            temporary.delete()
        }
    }

    private companion object {
        const val ABSENT = "absent"
        const val MAX_FAILURES = 3
        const val MAX_STATE_BYTES = 32L
    }
}
