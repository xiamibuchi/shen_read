package io.shenread.feature.reader.page

import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import io.shenread.core.model.settings.ReaderTextAlignment

/** Shared, bounded prepared windows. Callers use separate cursors; paint changes only on the UI thread. */
internal object ReaderLayoutCache {
    private var observingMemory = false

    @Synchronized
    fun observeMemory(context: android.content.Context) {
        if (observingMemory) return
        observingMemory = true
        context.applicationContext.registerComponentCallbacks(object : android.content.ComponentCallbacks2 {
            // Width, actual pixel size, locales and Typeface already participate in each entry key.
            override fun onConfigurationChanged(newConfig: android.content.res.Configuration) = Unit
            override fun onLowMemory() {
                clear()
            }
            override fun onTrimMemory(level: Int) {
                if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) clear()
            }
        })
    }
    private data class Key(
        val text: String,
        val width: Int,
        val height: Int,
        val size: Float,
        val spacing: Float,
        val extra: Float,
        val letters: Float,
        val typeface: android.graphics.Typeface?,
        val locales: String,
        val indent: String,
        val before: Float,
        val after: Float,
        val alignment: ReaderTextAlignment,
    )
    data class Result(val layout: StaticLayout, val pages: List<IntRange>, val paragraphs: Int)
    private val cache = object : LruCache<Key, Result>(8 * 1024 * 1024) {
        override fun sizeOf(key: Key, value: Result): Int =
            256 + key.text.length * 8 + value.pages.size * 32 + value.paragraphs * 384
    }
    fun cached(text: String, width: Int, height: Int, paint: TextPaint, style: ReaderStyle): Result? =
        cache.get(key(text, width, height, paint, style))

    private fun key(text: String, width: Int, height: Int, paint: TextPaint, style: ReaderStyle) = Key(
        text, width, height, paint.textSize, style.lineSpacingMultiplier,
        style.lineSpacingExtra, paint.letterSpacing, paint.typeface, paint.textLocales.toLanguageTags(),
        style.paragraphIndent, style.paragraphBeforePx, style.paragraphAfterPx, style.alignment,
    )

    fun prepare(text: String, width: Int, height: Int, paint: TextPaint, style: ReaderStyle): Result {
        val key = key(text, width, height, paint, style)
        cache.get(key)?.let { return it }
        val alignment = when (style.alignment) {
            ReaderTextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
            ReaderTextAlignment.END -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_NORMAL
        }
        val justification = if (style.alignment == ReaderTextAlignment.JUSTIFY) {
            Layout.JUSTIFICATION_MODE_INTER_WORD
        } else {
            Layout.JUSTIFICATION_MODE_NONE
        }
        val layout = StaticLayout.Builder.obtain(readerParagraphText(text, paint, style), 0, text.length, paint, width)
            .setAlignment(alignment)
            .setJustificationMode(justification)
            .setLineSpacing(style.lineSpacingExtra, style.lineSpacingMultiplier)
            .setIncludePad(false).build()
        val pageable = object : PageableLayout {
            override val lineCount: Int get() = layout.lineCount
            override fun lineTop(line: Int) = layout.getLineTop(line)
            override fun lineBottom(line: Int) = layout.getLineBottom(line)
            override fun lineStartOffset(line: Int) = layout.getLineStart(line)
            override fun lineEndOffset(line: Int) = layout.getLineEnd(line)
        }
        return Result(
            layout,
            ReaderPagination.paginate(pageable, text.length, height),
            text.count { it == '\n' } + 1,
        ).also { result ->
            synchronized(cache) {
                // StaticLayout holds its Typeface strongly: byte estimates cannot account for native font memory.
                cache.snapshot().keys.filter { it.typeface != key.typeface }.forEach { cache.remove(it) }
                cache.put(key, result)
            }
        }
    }
    fun clear() = cache.evictAll()
}
