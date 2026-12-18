// Import boundaries clean up failed drafts while preserving cancellation.
@file:Suppress("TooGenericExceptionCaught", "MagicNumber")

package io.shenread.core.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.datastore.ReaderSettingsStore
import io.shenread.core.model.settings.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/** Immutable private assets. Preferences contain only content hashes, never an external URI. */
@Singleton
class ReaderAppearanceAssets @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: ReaderSettingsStore,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    private val mutex = Mutex()
    private val directory get() = File(context.filesDir, "reader-appearance").apply { mkdirs() }
    val fonts get() = store.fonts
    val images get() = store.images
    fun fontFile(id: String): File? = assetFile(id, "font")?.takeIf { it.isFile }
    fun imageFile(id: String): File? = assetFile(id, "png")?.takeIf { it.isFile }
    private fun assetFile(id: String, extension: String): File? =
        id.takeIf(::isReaderAssetId)?.let { File(directory, "$it.$extension") }

    suspend fun importFont(uri: String, name: String): ReaderFontAsset = withContext(io) {
        mutex.withLock {
            reconcile()
            val draft = copyInput(uri, MAX_FONT)
            try {
                val magic = draft.inputStream().use { input ->
                    ByteArray(4).also { require(input.read(it) == 4) { "字体文件过短或无效" } }
                }
                require(magic.contentEquals(byteArrayOf(0, 1, 0, 0)) || magic.contentEquals("OTTO".toByteArray())) {
                    "请选择有效的 TTF 或 OTF 字体"
                }
                // Validate before publication; do not retain all imported font faces in memory.
                runCatching { Typeface.createFromFile(draft) }.getOrElse {
                    throw IllegalArgumentException("字体文件无法加载，请使用有效的 TTF 或 OTF 字体", it)
                }
                val id = hash(draft)
                val value = ReaderFontAsset(id, assetName(name, "自定义字体"), draft.length())
                publish(draft, requireNotNull(assetFile(id, "font"))) { store.addFont(value) }
                value
            } finally {
                draft.delete()
            }
        }
    }

    suspend fun importImage(uri: String, name: String): ReaderImageAsset = withContext(io) {
        mutex.withLock {
            reconcile()
            val draft = copyInput(uri, MAX_IMAGE)
            val output = File(directory, "draft-" + UUID.randomUUID() + ".png")
            try {
                val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(draft)) { decoder, info, _ ->
                    val width = info.size.width
                    val height = info.size.height
                    require(info.mimeType in IMAGE_TYPES) { "背景只支持 PNG、JPEG 或 WebP 图片" }
                    require(width > 0 && height > 0 && width.toLong() * height <= MAX_PIXELS) { "图片尺寸过大或无效" }
                    val scale = minOf(1f, MAX_EDGE.toFloat() / maxOf(width, height))
                    decoder.setTargetSize(
                        (width * scale).roundToInt().coerceAtLeast(1),
                        (height * scale).roundToInt().coerceAtLeast(1),
                    )
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
                val width = bitmap.width
                val height = bitmap.height
                try {
                    output.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally {
                    bitmap.recycle()
                }
                require(output.length() in 1..MAX_OUTPUT_IMAGE) { "处理后的背景图片超过大小上限，请选择较小的图片" }
                val value = ReaderImageAsset(hash(output), assetName(name, "自定义图片"), output.length(), width, height)
                publish(output, requireNotNull(assetFile(value.id, "png"))) { store.addImage(value) }
                value
            } finally {
                draft.delete()
                output.delete()
            }
        }
    }

    suspend fun deleteFont(id: String) = delete(id, true)
    suspend fun deleteImage(id: String) = delete(id, false)
    private suspend fun delete(id: String, font: Boolean) = withContext(io) {
        require(isReaderAssetId(id)) { "阅读资源 ID 无效" }
        mutex.withLock {
            withContext(NonCancellable) {
                store.removeAsset(id, font)
                assetFile(id, if (font) "font" else "png")?.let {
                    check(!it.exists() || it.delete()) { "资源文件清理失败，请重试" }
                }
            }
        }
    }

    private suspend fun copyInput(uri: String, limit: Long): File {
        val file = File(directory, "draft-" + UUID.randomUUID())
        try {
            val input = requireNotNull(context.contentResolver.openInputStream(Uri.parse(uri))) { "无法读取阅读资源" }
            input.use { source ->
                file.outputStream().use { target ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var size = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = source.read(buffer)
                        if (count < 0) break
                        size += count
                        require(size <= limit) { "阅读资源超过大小上限" }
                        target.write(buffer, 0, count)
                    }
                }
            }
            require(file.length() > 0) { "阅读资源是空文件" }
            return file
        } catch (failure: Exception) {
            file.delete()
            throw failure
        }
    }
    private suspend fun reconcile() {
        val retained = store.fonts.first().map { it.id + ".font" }.toSet() +
            store.images.first().map { it.id + ".png" }.toSet()
        directory.listFiles().orEmpty().filter { it.isFile && it.name !in retained }.forEach {
            check(it.delete()) { "无法清理未完成的阅读资源，请重试" }
        }
    }
    private suspend fun publish(draft: File, target: File, commit: suspend () -> Unit) {
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) {
            val existed = target.exists()
            if (!existed) check(draft.renameTo(target)) { "无法保存阅读资源" }
            try {
                commit()
            } catch (failure: Exception) {
                if (!existed) target.delete()
                throw failure
            }
        }
    }
    private fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { source ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = source.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    private fun assetName(name: String, fallback: String) =
        name.filter { !it.isISOControl() }.trim().take(80).ifBlank { fallback }

    private companion object {
        const val MAX_FONT = 32L * 1024 * 1024
        const val MAX_IMAGE = 20L * 1024 * 1024
        const val MAX_OUTPUT_IMAGE = 8L * 1024 * 1024
        const val MAX_PIXELS = 64_000_000L
        const val MAX_EDGE = 1024
        val IMAGE_TYPES = setOf("image/png", "image/jpeg", "image/webp")
    }
}
