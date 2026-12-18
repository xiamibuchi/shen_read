package io.shenread.engine.js

import com.google.gson.Gson
import java.security.MessageDigest

/** Legado cache API with second-based expiry and source-private persistence through the host. */
class JsSourceCache internal constructor(
    private val host: HostServices,
    private val sourceKey: () -> String?,
    private val now: () -> Long = System::currentTimeMillis,
    private val shared: Boolean = false,
) {
    private data class Entry(val value: String, val deadline: Long, val binary: Boolean = false)

    @JvmOverloads
    fun put(key: String, value: Any, saveTime: Int = 0) {
        if (value is ByteArray) {
            save("files", key, java.util.Base64.getEncoder().encodeToString(value), saveTime, binary = true)
        } else {
            save(
                "values",
                key,
                if (value is Number) org.htmlunit.corejs.javascript.Context.toString(value) else value.toString(),
                saveTime,
            )
        }
    }

    @JvmOverloads
    fun get(key: String, onlyDisk: Boolean = false): String? =
        (if (onlyDisk) null else getFromMemory(key) as? String) ?: load("values", key, onlyDisk)

    @JvmOverloads
    fun putFile(key: String, value: String, saveTime: Int = 0) = save("files", key, value, saveTime)

    fun getFile(key: String): String? = getByteArray(key)?.toString(Charsets.UTF_8)

    fun getByteArray(key: String): ByteArray? = loadEntry("files", key, false)?.let {
        if (it.binary) java.util.Base64.getDecoder().decode(it.value) else it.value.toByteArray(Charsets.UTF_8)
    }
    fun getInt(key: String): Int? = (getFromMemory(key) as? Int) ?: get(key, true)?.toIntOrNull()
    fun getLong(key: String): Long? = (getFromMemory(key) as? Long) ?: get(key, true)?.toLongOrNull()
    fun getDouble(key: String): Double? = (getFromMemory(key) as? Double) ?: get(key, true)?.toDoubleOrNull()
    fun getFloat(key: String): Float? = (getFromMemory(key) as? Float) ?: get(key, true)?.toFloatOrNull()

    fun putMemory(key: String, value: Any) {
        synchronized(memory) { memory[id("memory", key)] = value }
    }

    fun getFromMemory(key: String): Any? = synchronized(memory) {
        memory[id("memory", key)] ?: (memory[id("values", key)] as? Entry)?.takeIf {
            it.deadline == 0L || it.deadline > now()
        }?.value
    }

    fun deleteMemory(key: String) {
        synchronized(memory) { memory.remove(id("memory", key)) }
        synchronized(memory) { memory.remove(id("values", key)) }
    }

    fun delete(key: String) {
        deleteMemory(key)
        for (kind in listOf("values", "files", "binary")) {
            synchronized(memory) { memory.remove(id(kind, key)) }
            disk { host.sourceDeleteFile(path(kind, key), storageKey()) }
        }
    }

    private fun save(kind: String, key: String, value: String, seconds: Int, binary: Boolean = false) {
        val entry = Entry(value, if (seconds == 0) 0 else now() + seconds.toLong() * SECOND_MS, binary)
        synchronized(memory) { memory[id(kind, key)] = entry }
        disk { host.sourceWriteFile(path(kind, key), Gson().toJson(entry).toByteArray(), storageKey()) }
    }

    private fun load(kind: String, key: String, onlyDisk: Boolean): String? = loadEntry(kind, key, onlyDisk)?.value

    private fun loadEntry(kind: String, key: String, onlyDisk: Boolean): Entry? {
        val cached = if (onlyDisk) null else synchronized(memory) { memory[id(kind, key)] as? Entry }
        val entry = cached ?: disk {
            host.sourceReadFile(path(kind, key), storageKey())?.let {
                Gson().fromJson(it.toString(Charsets.UTF_8), Entry::class.java)
            }
        } ?: return null
        if (entry.deadline != 0L && entry.deadline <= now()) {
            synchronized(memory) { memory.remove(id(kind, key)) }
            disk { host.sourceDeleteFile(path(kind, key), storageKey()) }
            return null
        }
        if (!onlyDisk) synchronized(memory) { memory[id(kind, key)] = entry }
        return entry
    }

    private fun storageKey(): String? = if (shared) "shared-script-cache" else sourceKey()
    private fun id(kind: String, key: String) = listOf(storageKey().orEmpty(), kind, key)

    private fun path(kind: String, key: String): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return "script-cache/$kind/$hash.json"
    }

    /** Pure JVM probes have no app-private filesystem; the memory cache remains usable. */
    private fun <T> disk(block: () -> T): T? = try {
        block()
    } catch (_: java.io.IOException) {
        null
    } catch (_: IllegalStateException) {
        null
    } catch (_: com.google.gson.JsonParseException) {
        null
    }

    private companion object {
        const val SECOND_MS = 1000L
        const val MAX_ENTRIES = 1024
        val memory = object : LinkedHashMap<List<String>, Any>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<List<String>, Any>?): Boolean =
                size > MAX_ENTRIES
        }
    }
}
