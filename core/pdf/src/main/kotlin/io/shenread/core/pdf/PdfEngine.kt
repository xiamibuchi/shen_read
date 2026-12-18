package io.shenread.core.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.File
import java.io.IOException

/** Android-only adapter contract. Bitmap is a platform type; no PDF SDK types escape this module. */
interface PdfEngine {
    fun open(path: String): PdfSession
}

interface PdfSession : Closeable {
    val pageCount: Int
    fun pageSize(index: Int): PdfPageSize
    fun render(index: Int, plan: PdfRenderPlan): Bitmap
    fun renderFullPage(index: Int, edge: Int): Bitmap {
        val page = pageSize(index)
        val scale = edge.coerceIn(1, PdfGeometry.MAX_EDGE).toFloat() / maxOf(page.width, page.height)
        val plan = PdfRenderPlan(
            (page.width * scale).toInt().coerceAtLeast(1),
            (page.height * scale).toInt().coerceAtLeast(1),
            scale,
            0f,
            0f,
        )
        return render(index, PdfGeometry.bounded(plan))
    }
}

object PdfEngines {
    const val MAX_PAGES = 20_000
    fun create(): PdfEngine = PlatformPdfEngine()
}

/** Open, page operations and close run on IO threads; a session serializes native access. */
private class PlatformPdfEngine : PdfEngine {
    override fun open(path: String): PdfSession {
        val descriptor = ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)
        var renderer: PdfRenderer? = null
        var transferred = false
        try {
            val opened = PdfRenderer(descriptor).also { renderer = it }
            require(opened.pageCount in 1..PdfEngines.MAX_PAGES) { "PDF 页数无效或超过 2 万页" }
            return PlatformPdfSession(opened).also { transferred = true }
        } catch (error: SecurityException) {
            throw IOException("此 PDF 需要密码或受保护，首版暂不支持，请使用未加密原件", error)
        } catch (error: IOException) {
            throw IOException("PDF 无法打开，文件可能损坏：${error.message.orEmpty()}", error)
        } finally {
            if (!transferred) {
                if (renderer != null) renderer.close() else descriptor.close()
            }
        }
    }
}

private class PlatformPdfSession(private val renderer: PdfRenderer) : PdfSession {
    override val pageCount = renderer.pageCount
    private var closed = false

    @Synchronized override fun pageSize(index: Int): PdfPageSize {
        check(!closed) { "PDF 会话已关闭" }
        require(index in 0 until pageCount) { "PDF 页码越界" }
        return renderer.openPage(index).use { PdfPageSize(it.width, it.height) }
    }

    // Any native runtime failure must release the unpublished allocation before propagating.
    @Suppress("TooGenericExceptionCaught")
    @Synchronized
    override fun render(index: Int, plan: PdfRenderPlan): Bitmap {
        check(!closed) { "PDF 会话已关闭" }
        require(index in 0 until pageCount) { "PDF 页码越界" }
        require(plan.width in 1..PdfGeometry.MAX_EDGE && plan.height in 1..PdfGeometry.MAX_EDGE) { "PDF 渲染边长过大" }
        require(plan.width.toLong() * plan.height <= PdfGeometry.MAX_PIXELS) { "PDF 渲染区域过大" }
        require(plan.scale.isFinite() && plan.scale > 0 && plan.x.isFinite() && plan.y.isFinite())
        val bitmap = Bitmap.createBitmap(plan.width, plan.height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            renderer.openPage(index).use { page ->
                val matrix = Matrix().apply {
                    setScale(plan.scale, plan.scale)
                    postTranslate(plan.x, plan.y)
                }
                page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
            return bitmap
        } catch (error: RuntimeException) {
            bitmap.recycle()
            throw error
        }
    }

    @Synchronized override fun close() {
        if (!closed) {
            renderer.close()
            closed = true
        }
    }
}
