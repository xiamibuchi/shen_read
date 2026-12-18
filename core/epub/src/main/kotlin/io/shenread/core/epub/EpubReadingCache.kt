@file:Suppress("MagicNumber")

package io.shenread.core.epub

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.*

internal class EpubReadingLru(private val maxEntries: Int = 4, private val maxWeight: Long = 8 * 1024 * 1024) {
    private val values = LinkedHashMap<EpubReadingKey, EpubReadingData>(4, .75f, true)
    private var weight = 0L

    @Synchronized fun get(key: EpubReadingKey): EpubReadingData? = values[key]

    @Synchronized fun put(key: EpubReadingKey, value: EpubReadingData) {
        values.remove(key)?.let { weight -= it.weight() }
        val cost = value.weight()
        if (cost > maxWeight) return
        values[key] = value
        weight += cost
        while (values.size > maxEntries || weight > maxWeight) {
            val first = values.entries.first()
            weight -= first.value.weight()
            values.remove(first.key)
        }
    }

    @Synchronized fun clear() {
        values.clear()
        weight = 0
    }

    @Synchronized fun removeOwner(owner: String) {
        val removed = values.keys.filter { it.owner == owner }
        removed.forEach { key -> values.remove(key)?.let { weight -= it.weight() } }
    }

    @Synchronized fun retainOwners(owners: Set<String>) {
        values.keys.map { it.owner }.filterNot { it in owners }.distinct().forEach(::removeOwner)
    }
}

/** Each API runs on IO. Locks coalesce concurrent opens; the disk never owns live publication state. */
internal class EpubReadingCache(
    private val root: File,
    private val memory: EpubReadingLru = EpubReadingLru(),
    private val diskBytes: Long = 256L * 1024 * 1024,
    private val diskEntries: Int = 4096,
    private val event: (String) -> Unit = {},
    private val maintenance: (File, Long, () -> Unit) -> Unit = { root, bytes, clean ->
        EpubCacheMaintenance.shared.request(root, bytes, clean)
    },
    private val deferWrite: ((suspend () -> Unit) -> Unit)? = null,
) {
    private val locks = Array(16) { Mutex() }
    private data class PendingWrite(val ticket: Any, val data: EpubReadingData)
    private val pendingWrites = java.util.concurrent.ConcurrentHashMap<EpubReadingKey, PendingWrite>()
    fun clearMemory() {
        memory.clear()
        pendingWrites.clear()
    }
    suspend fun diskSize(): Long = withContext(Dispatchers.IO) {
        root.listFiles().orEmpty().filter { owned(it) }.sumOf(File::length)
    }
    suspend fun clear() = withContext(Dispatchers.IO) {
        lockAll(0) {
            pendingWrites.clear()
            memory.clear()
            root.listFiles().orEmpty().filter { owned(it) }.forEach {
                if (!it.delete() && it.exists()) throw IOException("部分阅读缓存未能清理，请稍后重试")
            }
        }
    }
    suspend fun removeOwner(owner: String) = withContext(Dispatchers.IO) {
        lockAll(0) {
            pendingWrites.keys.removeAll { it.owner == owner }
            memory.removeOwner(owner)
            val prefix = readingOwnerPrefix(owner)
            root.listFiles().orEmpty().filter { owned(it) && it.name.startsWith(prefix) }.forEach {
                if (!it.delete() && it.exists()) throw IOException("部分图书阅读缓存未能清理，请稍后重试")
            }
        }
    }
    suspend fun retainOwners(owners: Set<String>) = withContext(Dispatchers.IO) {
        lockAll(0) {
            pendingWrites.keys.removeAll { it.owner !in owners }
            memory.retainOwners(owners)
            val prefixes = owners.map(::readingOwnerPrefix).toSet()
            root.listFiles().orEmpty().filter { owned(it) && it.name.substringBefore('-') + "-" !in prefixes }
                .forEach { if (!it.delete() && it.exists()) throw IOException("部分孤立阅读缓存未能清理，请稍后重试") }
        }
    }
    private suspend fun lockAll(index: Int, block: () -> Unit) {
        if (index == locks.size) block() else locks[index].withLock { lockAll(index + 1, block) }
    }
    private fun owned(file: File) = file.isFile && (
        file.name.matches(CACHE_NAME) ||
            file.name.matches(LEGACY_NAME) ||
            (file.name.startsWith("reading-") && file.name.endsWith(".tmp"))
        )

    suspend fun getOrBuild(
        key: EpubReadingKey,
        valid: (EpubReadingData) -> Boolean = { true },
        validMemory: (EpubReadingData) -> Boolean = valid,
        build: suspend () -> EpubReadingData,
    ): EpubReadingData = withContext(Dispatchers.IO) {
        val lock = locks[(key.hashCode() and Int.MAX_VALUE) % locks.size]
        lock.withLock {
            memory.get(key)?.takeIf(validMemory)?.let {
                event("memory.hit")
                return@withLock it
            }
            read(key)?.takeIf(valid)?.let { value ->
                event("disk.hit")
                memory.put(key, value)
                return@withLock value
            }
            event("miss")
            val fresh = build()
            currentCoroutineContext().ensureActive()
            if (valid(fresh)) {
                memory.put(key, fresh)
                val defer = deferWrite
                if (defer == null) {
                    write(key, fresh)
                } else {
                    val ticket = Any()
                    synchronized(pendingWrites) {
                        // Deferred jobs retain only a key/token; bound the value snapshots as well.
                        if (pendingWrites.size >= 4) pendingWrites.keys.firstOrNull()?.let(pendingWrites::remove)
                        pendingWrites[key] = PendingWrite(ticket, fresh)
                    }
                    defer {
                        lock.withLock {
                            // Clear/delete wins even if persistence was queued before the first frame.
                            val pending = pendingWrites[key]
                            if (pending?.ticket === ticket &&
                                pendingWrites.remove(key, pending)
                            ) {
                                write(key, pending.data)
                            }
                        }
                    }
                }
            }
            fresh
        }
    }

    private fun read(key: EpubReadingKey): EpubReadingData? = cacheIo("read.failed") {
        val file = File(root, key.fileName)
        if (!file.isFile) return@cacheIo null
        try {
            if (file.length() > EpubReadingCodec.MAX_BYTES + 44) throw IOException("Oversized EPUB cache")
            val size = file.length().toInt()
            val bytes = DataInputStream(file.inputStream()).use { input ->
                ByteArray(size).also {
                    input.readFully(it)
                    if (input.read() != -1) throw IOException("EPUB cache grew during read")
                }
            }
            EpubReadingCodec.decode(key, bytes)
                .also { file.setLastModified(System.currentTimeMillis()) }
        } catch (_: IOException) {
            event("invalid")
            file.delete()
            null
        }
    }

    private fun write(key: EpubReadingKey, value: EpubReadingData) = cacheIo("write.failed") {
        val bytes = EpubReadingCodec.encode(key, value)
        if (!root.isDirectory && !root.mkdirs()) throw IOException("Cannot create EPUB cache directory")
        val temporary = File.createTempFile("reading-", ".tmp", root)
        try {
            FileOutputStream(temporary).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            Files.move(temporary.toPath(), File(root, key.fileName).toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            event("written")
            maintenance(root, bytes.size.toLong()) { prune() }
        } finally {
            temporary.delete()
        }
    }

    @Synchronized private fun prune() {
        root.listFiles().orEmpty().filter { it.name.matches(LEGACY_NAME) }.forEach(File::delete)
        val files = root.listFiles().orEmpty().filter { it.name.matches(CACHE_NAME) }
            .sortedByDescending(File::lastModified)
        var total = 0L
        files.forEachIndexed { index, file ->
            total += file.length()
            if (index >= diskEntries || total > diskBytes) file.delete()
        }
        val old = System.currentTimeMillis() - 24 * 60 * 60 * 1000
        root.listFiles().orEmpty().filter {
            it.name.startsWith("reading-") && it.name.endsWith(".tmp") &&
                it.lastModified() < old
        }
            .forEach(File::delete)
    }

    private inline fun <T> cacheIo(failure: String, block: () -> T): T? = try {
        block()
    } catch (_: IOException) {
        event(failure)
        null
    } catch (_: SecurityException) {
        event(failure)
        null
    }

    private companion object {
        val CACHE_NAME = Regex("[a-f0-9]{64}-[a-f0-9]{64}\\.cache")
        val LEGACY_NAME = Regex("[a-f0-9]{64}\\.cache")
    }
}
