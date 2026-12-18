package io.shenread.core.datastore

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

data class ExploreFavorite(val sourceUrl: String, val title: String, val groupUrl: String)

private val Context.exploreFavorites by preferencesDataStore(name = "explore_favorites")

@Singleton
class ExploreFavoritesStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val key = stringPreferencesKey("categories")
    val favorites = context.exploreFavorites.data.map { decode(it[key]) }

    suspend fun setFavorite(favorite: ExploreFavorite, enabled: Boolean) {
        context.exploreFavorites.edit { prefs ->
            val existing = decode(prefs[key])
            val others = existing.filterNot { it.sourceUrl == favorite.sourceUrl && it.groupUrl == favorite.groupUrl }
            val updated = if (enabled) listOf(favorite) + others else others
            prefs[key] = JSONArray().apply {
                updated.forEach { item ->
                    put(JSONObject().put("source", item.sourceUrl).put("title", item.title).put("url", item.groupUrl))
                }
            }.toString()
        }
    }

    private fun decode(value: String?): List<ExploreFavorite> {
        val entries = value?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptyList()
        return (0 until entries.length()).mapNotNull { index ->
            val entry = entries.optJSONObject(index) ?: return@mapNotNull null
            val source = entry.optString("source")
            val title = entry.optString("title")
            val url = entry.optString("url")
            if (source.isBlank() || title.isBlank() || url.isBlank()) null else ExploreFavorite(source, title, url)
        }
    }
}
