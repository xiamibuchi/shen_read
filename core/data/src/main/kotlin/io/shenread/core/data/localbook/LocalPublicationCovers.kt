package io.shenread.core.data.localbook

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream

/** Derived artwork lives beside the immutable original, independently of disposable page caches. */
internal object LocalPublicationCovers {
    private var decoder: RemoteCoverDecoder? = null
    fun file(directory: File) = File(directory, "cover-v1.jpg")

    suspend fun epub(context: Context, directory: File, source: File) =
        attempt(directory, source, false, decoder(context))
    suspend fun pdf(context: Context, directory: File, source: File) =
        attempt(directory, source, true, decoder(context))

    @Synchronized
    private fun decoder(context: Context): RemoteCoverDecoder =
        decoder ?: RemoteCoverDecoder(context).also { decoder = it }

    internal suspend fun attempt(directory: File, source: File, pdf: Boolean, taskDecoder: RemoteCoverDecoder) =
        optional {
            if (!file(directory).isFile) {
                LocalCoverExtractionState(directory).extract {
                    save(directory, taskDecoder.decode(source, pdf))
                }
            }
        }

    private suspend fun save(directory: File, bytes: ByteArray?): Boolean {
        if (bytes == null) return false
        val temporary = File(directory, "cover-v1.part")
        try {
            currentCoroutineContext().ensureActive()
            FileOutputStream(temporary).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            currentCoroutineContext().ensureActive()
            check(temporary.renameTo(file(directory)))
            return true
        } finally {
            temporary.delete()
        }
    }

    @Suppress("TooGenericExceptionCaught")
    suspend fun optional(action: suspend () -> Unit) {
        try {
            action()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w("LocalPublicationCover", "无法提取原书封面，继续使用默认封面", failure)
        }
    }
}
