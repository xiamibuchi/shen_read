package io.shenread.core.data.dictionary

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.io.File

data class DictionaryEntry(
    val dictionary: String,
    val headword: String,
    val readings: List<String>,
    val senses: List<String>,
)

data class DictionaryLookupResult(val hasDictionaries: Boolean, val entries: List<DictionaryEntry>)

class LocalDictionary @javax.inject.Inject constructor(private val store: DictionaryStore) {
    suspend fun lookup(text: String): DictionaryLookupResult = store.withInstalled { items ->
        val key = dictionaryKey(text)
        val entries = if (key.isEmpty() || key.codePointCount(0, key.length) > 100) {
            emptyList()
        } else {
            val preferred = if (key.first().code < 128) "en-zh" else "zh-zh"
            items.sortedBy {
                if (it.first.id == preferred) {
                    0
                } else if (it.first.official) {
                    1
                } else {
                    2
                }
            }
                .flatMap { (entry, file) ->
                    if (entry.sha256.isEmpty()) {
                        lookupLegacy(entry.id, file, key)
                    } else {
                        MdxDatabase.lookup(file, entry.name, key)
                    }
                }
        }
        DictionaryLookupResult(items.isNotEmpty(), entries)
    }

    private fun lookupLegacy(id: String, file: File, key: String): List<DictionaryEntry> =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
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
}
