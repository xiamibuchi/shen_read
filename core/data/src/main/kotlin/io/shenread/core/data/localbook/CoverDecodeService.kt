package io.shenread.core.data.localbook

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.os.*
import io.shenread.core.epub.EpubEngines
import io.shenread.core.pdf.PdfEngines
import io.shenread.core.pdf.PdfRenderPlan
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Non-exported, same-UID remote process. It receives descriptors, never publication paths or DB access. */
open class CoverDecodeService : Service() {
    private val busy = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "cover-decoder").apply { isDaemon = true }
    }
    private val messenger = Messenger(
        Handler(Looper.getMainLooper()) { message ->
            if (message.sendingUid == applicationInfo.uid) {
                when (message.what) {
                    HELLO -> reply(message, HELLO, Process.myPid())
                    DECODE -> decode(message)
                }
            }
            true
        },
    )

    override fun onBind(intent: Intent) = messenger.binder

    @Suppress("DEPRECATION", "TooGenericExceptionCaught")
    private fun decode(message: Message) {
        val input = message.data.getParcelable<ParcelFileDescriptor>("input")
        val output = message.data.getParcelable<ParcelFileDescriptor>("output")
        if (input == null || output == null || !busy.compareAndSet(false, true)) {
            input?.close()
            output?.close()
            reply(message, FAILED)
            return
        }
        // Handler recycles its incoming Message after returning; the decoder owns this copy.
        val request = Message.obtain(message)
        executor.execute {
            val result = try {
                input.use { source ->
                    ParcelFileDescriptor.AutoCloseOutputStream(output).use { sink ->
                        val bytes = runBlocking { artwork(File("/proc/self/fd/${source.fd}"), request.arg2 == PDF) }
                        if (bytes == null) {
                            ABSENT
                        } else {
                            sink.write(bytes)
                            sink.fd.sync()
                            SUCCESS
                        }
                    }
                }
            } catch (_: Exception) {
                FAILED
            } finally {
                busy.set(false)
            }
            reply(request, result)
            request.recycle()
        }
    }

    protected open suspend fun artwork(source: File, pdf: Boolean): ByteArray? {
        val image = if (pdf) {
            PdfEngines.create().open(source.path).use { session ->
                val size = session.pageSize(0)
                val scale = MAX_EDGE.toFloat() / maxOf(size.width, size.height)
                session.render(
                    0,
                    PdfRenderPlan(
                        (size.width * scale).toInt().coerceAtLeast(1),
                        (size.height * scale).toInt().coerceAtLeast(1),
                        scale,
                        0f,
                        0f,
                    ),
                )
            }
        } else {
            EpubEngines.create(this).open(source.path, prepareReading = false).use { it.cover(MAX_EDGE) }
        } ?: return null
        return try {
            ByteArrayOutputStream().use { output ->
                check(image.compress(Bitmap.CompressFormat.JPEG, QUALITY, output))
                output.toByteArray()
            }
        } finally {
            image.recycle()
        }
    }

    private fun reply(request: Message, code: Int, pid: Int = 0) {
        try {
            request.replyTo?.send(Message.obtain(null, code, request.arg1, pid))
        } catch (_: RemoteException) {
            // The importer abandoned this request or exited. No publication files are writable here.
        }
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    internal companion object {
        const val HELLO = 1
        const val DECODE = 2
        const val SUCCESS = 3
        const val ABSENT = 4
        const val FAILED = 5
        const val PDF = 1
        private const val MAX_EDGE = 1024
        private const val QUALITY = 90
    }
}
