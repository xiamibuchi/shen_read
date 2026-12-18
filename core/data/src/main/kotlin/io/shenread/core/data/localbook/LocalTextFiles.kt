package io.shenread.core.data.localbook

import android.content.Context
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** Immutable revisions remain available to readers until the next process starts. */
@Singleton
class LocalTextFiles @Inject constructor(@ApplicationContext context: Context) {
    private val locks = Array(16) { Any() }
    private val indexes = object : android.util.LruCache<String, TxtManifest>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: TxtManifest): Int =
            256 + value.blocks.size * 64 + value.chapters.sumOf { 80 + it.title.length * 2 }
    }
    private val windows = object : android.util.LruCache<String, String>(2 * 1024 * 1024) {
        override fun sizeOf(key: String, value: String): Int = 64 + value.length * 2
    }

    internal fun read(bookId: String, manifest: TxtManifest, start: Long, end: Long): String {
        val body = File(directory(bookId, manifest.revision), "content.utf8")
        val key = body.absolutePath + ":" + body.lastModified() + ":" + body.length() + ":" + start + ":" + end
        return windows.get(key) ?: TxtFileCodec.read(body, manifest, start, end).also { windows.put(key, it) }
    }
    internal val root = File(context.filesDir, "local-books").apply { mkdirs() }
    internal val gson = Gson()

    init {
        context.registerComponentCallbacks(object : android.content.ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: android.content.res.Configuration) = Unit
            override fun onLowMemory() {
                windows.evictAll()
                indexes.evictAll()
            }
            override fun onTrimMemory(level: Int) {
                if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) onLowMemory()
            }
        })
    }

    /** Move a storage checkpoint to a nearby complete grapheme without changing canonical offsets. */
    internal fun boundary(bookId: String, manifest: TxtManifest, offset: Long): Long {
        if (offset <= 0 || offset >= manifest.length) return offset
        val start = maxOf(0, offset - 128)
        val text = read(bookId, manifest, start, minOf(manifest.length, offset + 128))
        val iterator = android.icu.text.BreakIterator.getCharacterInstance().apply { setText(text) }
        val relative = (offset - start).toInt()
        return if (iterator.isBoundary(relative)) {
            offset
        } else {
            val next = iterator.following(relative)
            if (next == android.icu.text.BreakIterator.DONE) offset else start + next
        }
    }

    internal fun original(directory: File, rawHash: String): File {
        val variant = originalVariant(directory, rawHash)
        return variant.takeIf { it.isFile } ?: File(directory, "original.bin")
    }

    internal fun originalVariant(directory: File, rawHash: String): File {
        require(rawHash.matches(Regex("[a-f0-9]{64}"))) { "原件哈希无效" }
        return File(directory, "original-$rawHash.bin")
    }

    internal fun directory(bookId: String, revision: String): File {
        require(revision.matches(Regex("[a-f0-9]{64}"))) { "本地版本索引无效" }
        val key = MessageDigest.getInstance("SHA-256").digest(bookId.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(File(root, key), revision)
    }

    internal fun manifest(bookId: String, revision: String, indexName: String? = null): TxtManifest {
        val dir = directory(bookId, revision)
        require(indexName == null || indexName.matches(Regex("index-[a-f0-9-]+[.]json")))
        val index = File(dir, indexName ?: "manifest.json")
        val body = File(dir, "content.utf8")
        val key = body.absolutePath + ":" + PublicationFileVerification.fingerprint(body)
        val indexKey = key + ":" + index.name + ":" + index.lastModified() + ":" + index.length()
        return synchronized(locks[(body.absolutePath.hashCode() and Int.MAX_VALUE) % locks.size]) {
            val manifest = indexes.get(indexKey) ?: index.reader().use { gson.fromJson(it, TxtManifest::class.java) }
            check(manifest.format == 1 && manifest.revision == revision && body.length() == manifest.bytes) {
                "本地正文或索引已损坏，请重新导入"
            }
            PublicationFileVerification.verify(body, revision)
            indexes.put(indexKey, manifest)
            manifest
        }
    }
}
