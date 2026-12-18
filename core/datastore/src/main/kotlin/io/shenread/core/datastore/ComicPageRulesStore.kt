package io.shenread.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.model.book.BookId
import io.shenread.core.model.comic.ComicBookRules
import io.shenread.core.model.comic.ComicPageRule
import io.shenread.core.model.settings.ComicSpreadMode
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

private val Context.comicRules by preferencesDataStore(name = "comic_page_rules")

/** Small book/page preferences. No source URLs, temporary image files or display indices are stored. */
@Singleton
class ComicPageRulesStore internal constructor(private val dataStore: DataStore<Preferences>) {
    @Inject constructor(@ApplicationContext context: Context) : this(context.comicRules)

    fun observe(book: BookId) = dataStore.data.map { decode(it[key(book)]) }.distinctUntilChanged()

    suspend fun setDefault(book: BookId, mode: ComicSpreadMode?) = change(book) { value ->
        if (mode == null) value.remove("default") else value.put("default", mode.name)
    }

    suspend fun setPage(book: BookId, pageId: String, rule: ComicPageRule) {
        require(pageId.matches(Regex("[a-f0-9]{64}"))) { "漫画原图标识无效" }
        change(book) { value ->
            val pages = value.optJSONObject("pages") ?: JSONObject()
            if (rule == ComicPageRule.FOLLOW_BOOK) pages.remove(pageId) else pages.put(pageId, rule.name)
            value.put("pages", pages)
        }
    }

    private suspend fun change(book: BookId, edit: (JSONObject) -> Unit) {
        dataStore.edit { prefs ->
            val value = json(prefs[key(book)])
            edit(value)
            val encoded = value.toString()
            require(encoded.length <= MAX_BOOK_BYTES) { "本书逐页设置过多，请先移除不再使用的例外" }
            prefs[key(book)] = encoded
        }
    }

    private fun key(book: BookId) = stringPreferencesKey("book:${book.value}")

    companion object {
        private const val MAX_BOOK_BYTES = 1_000_000
        private fun json(value: String?): JSONObject = try {
            JSONObject(value ?: "{}")
        } catch (_: org.json.JSONException) {
            JSONObject()
        }

        internal fun decode(value: String?): ComicBookRules {
            val json = json(value)
            val mode = ComicSpreadMode.entries.firstOrNull { it.name == json.optString("default") }
            val pages = json.optJSONObject("pages") ?: JSONObject()
            val rules = pages.keys().asSequence().mapNotNull { id ->
                ComicPageRule.entries.firstOrNull { it.name == pages.optString(id) && it != ComicPageRule.FOLLOW_BOOK }
                    ?.let { id to it }
            }.toMap()
            return ComicBookRules(mode, rules)
        }
    }
}
