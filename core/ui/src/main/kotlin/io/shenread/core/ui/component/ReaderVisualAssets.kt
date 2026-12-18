package io.shenread.core.ui.component

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.util.LruCache
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import io.shenread.core.model.settings.ReaderTexture
import io.shenread.core.model.settings.assetPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.random.Random

/** Small caches. Published bitmaps are never recycled beneath a drawing surface. */
internal object ReaderVisualAssets {
    private val images = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val fonts = LruCache<String, Typeface>(2)
    private var observing = false

    @Synchronized fun observe(context: Context) {
        if (observing) return
        observing = true
        context.applicationContext.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) = clear()
            override fun onLowMemory() = clear()
            override fun onTrimMemory(level: Int) {
                if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) clear()
            }
        })
    }

    fun image(path: String): Bitmap? {
        val file = File(path)
        if (!file.isFile || file.length() !in 1..MAX_IMAGE_BYTES) return null
        val key = path + ":" + file.length() + ":" + file.lastModified()
        images.get(key)?.let { return it }
        return runCatching {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) return null
            options.inSampleSize = 1
            while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > MAX_IMAGE_EDGE) {
                options.inSampleSize *= 2
            }
            options.inJustDecodeBounds = false
            options.inPreferredConfig = Bitmap.Config.ARGB_8888
            BitmapFactory.decodeFile(path, options)?.also { images.put(key, it) }
        }.getOrNull()
    }

    @Synchronized fun paper(): Bitmap {
        images.get(PAPER_KEY)?.let { return it }
        val random = Random(PAPER_SEED)
        val pixels = IntArray(PAPER_EDGE * PAPER_EDGE) {
            val alpha = random.nextInt(PAPER_GRAIN_ALPHA)
            (alpha shl 24) or if (random.nextBoolean()) 0x00ffffff else 0
        }
        return Bitmap.createBitmap(pixels, PAPER_EDGE, PAPER_EDGE, Bitmap.Config.ARGB_8888)
            .also { images.put(PAPER_KEY, it) }
    }

    @Synchronized fun texture(context: Context, texture: ReaderTexture): Bitmap? {
        val path = texture.assetPath ?: return null
        images.get(path)?.let { return it }
        return runCatching { context.assets.open(path).use { BitmapFactory.decodeStream(it) } }
            .getOrNull()?.also { images.put(path, it) }
    }

    fun typeface(id: String, weight: Int, path: String?): Typeface {
        val family = when (id) {
            "serif" -> "serif"
            "sans" -> "sans-serif"
            "mono" -> "monospace"
            else -> null
        }
        val fallback = Typeface.create(Typeface.create(family, Typeface.NORMAL), weight, false)
        if (path == null) return fallback
        val file = File(path)
        if (!file.isFile || file.length() !in 1..MAX_FONT_BYTES) return fallback
        val key = id + ":" + weight + ":" + file.length() + ":" + file.lastModified()
        fonts.get(key)?.let { return it }
        return runCatching { Typeface.Builder(file).setWeight(weight).build() }
            .getOrDefault(fallback).also { fonts.put(key, it) }
    }

    private fun clear() {
        images.evictAll()
        fonts.evictAll()
    }

    private const val MAX_IMAGE_BYTES = 32L * 1024 * 1024
    private const val MAX_FONT_BYTES = 32L * 1024 * 1024
    private const val MAX_IMAGE_EDGE = 1536
    private const val PAPER_EDGE = 128
    private const val PAPER_GRAIN_ALPHA = 32
    private const val PAPER_SEED = 0x4c475244
    private const val PAPER_KEY = "builtin-reader-paper-v1"
}

data class ReaderTypefaceState(val typeface: Typeface, val ready: Boolean)

@Composable
fun rememberResolvedReaderTypeface(fontId: String, weight: Int, fontPath: String? = null): ReaderTypefaceState {
    val context = LocalContext.current
    remember(context) { ReaderVisualAssets.observe(context) }
    val key = Triple(fontId, weight, fontPath)
    val loaded by produceState<Pair<Triple<String, Int, String?>, Typeface>?>(null, key) {
        value = key to withContext(Dispatchers.IO) { ReaderVisualAssets.typeface(fontId, weight, fontPath) }
    }
    val resolved = loaded?.takeIf { it.first == key }?.second
    val typeface = resolved
        ?: remember(fontId, weight) { ReaderVisualAssets.typeface(fontId, weight, null) }
    return ReaderTypefaceState(typeface, fontPath == null || resolved != null)
}
