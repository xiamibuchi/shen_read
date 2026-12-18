package io.shenread.core.data.dictionary

import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.ensureActive
import org.jsoup.Jsoup
import java.io.File
import java.io.RandomAccessFile
import java.text.Normalizer
import kotlin.coroutines.CoroutineContext

internal fun dictionaryKey(word: String): String = Normalizer.normalize(word.trim(), Normalizer.Form.NFC)
    .replace(Regex("[A-Z]")) { it.value.lowercase() }

internal object MdxDatabase {
    private const val MAX_HITS = 8
    private const val MAX_LINK_DEPTH = 8
    private const val MAX_LINKS = 32
    private const val MAX_LINES = 80

    fun build(source: File, target: File, context: CoroutineContext): String {
        RandomAccessFile(source, "r").use { input ->
            val mdx = MdxReader(input)
            SQLiteDatabase.openOrCreateDatabase(target, null).use { db ->
                db.beginTransaction()
                try {
                    db.execSQL(
                        "CREATE TABLE words (key TEXT NOT NULL, headword TEXT NOT NULL, offset INTEGER NOT NULL)",
                    )
                    db.execSQL("CREATE TABLE records (offset INTEGER PRIMARY KEY, body TEXT NOT NULL)")
                    val count = db.compileStatement("INSERT INTO words VALUES (?, ?, ?)").use { insert ->
                        mdx.readKeys { word, offset ->
                            context.ensureActive()
                            insert.bindString(1, dictionaryKey(word))
                            insert.bindString(2, word)
                            insert.bindLong(3, offset)
                            insert.executeInsert()
                        }
                    }
                    require(count > 0) { "词典没有词条" }
                    saveRecords(db, mdx, count, context)
                    db.execSQL("CREATE INDEX words_lookup ON words (key)")
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            return Jsoup.parse(mdx.title).text()
        }
    }

    private fun saveRecords(db: SQLiteDatabase, mdx: MdxReader, count: Int, context: CoroutineContext) {
        db.rawQuery("SELECT DISTINCT offset FROM words ORDER BY offset", null).use { cursor ->
            val offsets = object : Iterator<Long> {
                private var available = cursor.moveToFirst()

                override fun hasNext() = available

                override fun next(): Long {
                    if (!available) throw NoSuchElementException()
                    val value = cursor.getLong(0)
                    available = cursor.moveToNext()
                    return value
                }
            }
            db.compileStatement("INSERT INTO records VALUES (?, ?)").use { insert ->
                mdx.readRecords(count, offsets) { offset, body ->
                    context.ensureActive()
                    insert.bindLong(1, offset)
                    insert.bindString(2, body)
                    insert.executeInsert()
                }
            }
        }
    }

    fun lookup(file: File, dictionary: String, key: String): List<DictionaryEntry> =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            query(db, dictionary, key, mutableSetOf(), 0).distinct().take(MAX_HITS)
        }

    private fun query(
        db: SQLiteDatabase,
        name: String,
        key: String,
        visited: MutableSet<String>,
        depth: Int,
    ): List<DictionaryEntry> {
        if (depth >= MAX_LINK_DEPTH || visited.size >= MAX_LINKS || !visited.add(key)) return emptyList()
        return db.rawQuery(
            "SELECT w.headword, r.body FROM words w JOIN records r ON r.offset = w.offset WHERE w.key = ? LIMIT $MAX_HITS",
            arrayOf(key),
        ).use { cursor ->
            buildList {
                while (size < MAX_HITS && cursor.moveToNext()) {
                    val word = cursor.getString(0)
                    val body = cursor.getString(1)
                    val link = body.trim().takeIf { it.startsWith("@@@LINK=") }?.removePrefix("@@@LINK=")
                    if (link != null) {
                        addAll(query(db, name, dictionaryKey(link), visited, depth + 1))
                    } else {
                        addAll(parse(name, word, body))
                    }
                }
            }
        }
    }

    private fun parse(name: String, word: String, body: String): List<DictionaryEntry> {
        val html = Jsoup.parseBodyFragment(body).body()
        html.select("script,style,iframe,object,template").remove()
        val entries = html.select(".shenread-entry")
        if (entries.isNotEmpty()) {
            return entries.take(MAX_HITS).map { entry ->
                DictionaryEntry(
                    name,
                    entry.selectFirst(".shenread-headword")?.text()?.ifBlank { word } ?: word,
                    entry.select(".shenread-reading").eachText().distinct(),
                    entry.select(".shenread-sense").eachText(),
                )
            }
        }
        html.select("p,div,li,tr,dd,dt").forEach { it.appendElement("br") }
        val lines = html.wholeText().lineSequence().map(
            String::trim,
        ).filter(String::isNotEmpty).take(MAX_LINES).toList()
        return if (lines.isEmpty()) emptyList() else listOf(DictionaryEntry(name, word, emptyList(), lines))
    }
}
