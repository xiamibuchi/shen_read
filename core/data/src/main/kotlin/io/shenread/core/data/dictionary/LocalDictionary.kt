package io.shenread.core.data.dictionary

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.Normalizer
import java.util.zip.ZipFile

data class DictionaryEntry(
    val dictionary: String,
    val headword: String,
    val readings: List<String>,
    val senses: List<String>,
)

/** The bundled release packs are opened only on the IO dispatcher; each query uses a read-only connection. */
class LocalDictionary(private val context: Context) {
    private companion object {
        const val BUNDLED_VERSION = 4
    }

    private val ready = mutableMapOf<String, File>()

    suspend fun lookup(text: String): List<DictionaryEntry> = withContext(Dispatchers.IO) {
        val key = Normalizer.normalize(text.trim(), Normalizer.Form.NFC)
            .replace(Regex("[A-Z]")) { it.value.lowercase() }
        if (key.isEmpty() || key.codePointCount(0, key.length) > 100) return@withContext emptyList()
        val order = if (key.first().isLetter() && key.first().code < 128) {
            listOf("en-zh")
        } else if (key.first().code > 127) {
            listOf("zh-zh", "zh-en")
        } else {
            listOf("zh-zh", "zh-en", "en-zh")
        }
        order.flatMap { id ->
            val database = installed(id)
            SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery(
                    "SELECT e.payload_json FROM lookup_keys k JOIN entries e ON e.entry_id = k.entry_id " +
                        "WHERE k.lookup_key = ? ORDER BY e.entry_id LIMIT 8",
                    arrayOf(key),
                ).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add(parse(id, JSONObject(cursor.getString(0))))
                    }
                }
            }
        }
    }

    private fun installed(id: String): File = synchronized(this) {
        ready[id] ?: install(id).also { ready[id] = it }
    }

    private fun install(id: String): File {
        val directory = File(context.filesDir, "dictionaries/$id/$BUNDLED_VERSION").apply { mkdirs() }
        val target = File(directory, "dictionary.sqlite")
        val marker = File(directory, "dictionary.sha256")
        if (target.isFile && marker.isFile && marker.readText().trim() == sha256(target)) return target

        val pack = File.createTempFile("dictionary-", ".dictpack", context.cacheDir)
        val temporary = File.createTempFile("dictionary-", ".sqlite", directory)
        try {
            context.assets.open("dictionaries/$id.dictpack").use { input -> pack.outputStream().use(input::copyTo) }
            ZipFile(pack).use { zip ->
                val manifest =
                    JSONObject(zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader().use { it.readText() })
                require(manifest.getInt("formatVersion") == 1 && manifest.getInt("databaseVersion") == 1)
                require(manifest.getInt("dataVersion") == BUNDLED_VERSION)
                val entry = zip.getEntry("dictionary.sqlite") ?: error("Missing dictionary database")
                val expected = manifest.getJSONObject("files").getJSONObject("dictionary.sqlite")
                require(entry.size == expected.getLong("bytes"))
                zip.getInputStream(entry).use { input -> temporary.outputStream().use(input::copyTo) }
                require(sha256(temporary) == expected.getString("sha256"))
                val db = SQLiteDatabase.openDatabase(temporary.path, null, SQLiteDatabase.OPEN_READONLY)
                db.use { require(it.version == 1) }
                if (target.exists()) check(target.delete()) { "Cannot replace dictionary" }
                check(temporary.renameTo(target)) { "Cannot install dictionary" }
                marker.writeText(expected.getString("sha256"))
            }
        } finally {
            pack.delete()
            temporary.delete()
        }
        return target
    }

    private fun parse(id: String, json: JSONObject): DictionaryEntry {
        val readings = json.getJSONArray("readings")
        val headword = json.getString("headword")
        val pronunciation = buildList {
            for (index in 0 until readings.length()) {
                val reading = readings.getJSONObject(index)
                if (reading.optString("form").let { it.isEmpty() || it == headword }) {
                    add(reading.getString("text"))
                }
            }
        }
        val senses = json.getJSONArray("senses")
        return DictionaryEntry(
            dictionary = when (id) {
                "zh-zh" -> "汉汉"
                "zh-en" -> "汉英"
                else -> "英汉"
            },
            headword = headword,
            readings = pronunciation.distinct(),
            senses = buildList {
                for (index in 0 until senses.length()) {
                    val sense = senses.getJSONObject(index)
                    add(
                        listOf(sense.optString("partOfSpeech"), sense.getString("gloss"))
                            .filter { it.isNotBlank() }.joinToString("  "),
                    )
                }
            },
        )
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
