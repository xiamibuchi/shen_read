package io.shenread.core.data.repository

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.shenread.core.model.book.ReadingLocator

/** Source keys are stable identities, not source names or chapter indices. */
internal object BookmarkSourceMappings {
    private val gson = Gson()

    fun decode(json: String?): Map<String, ReadingLocator> {
        if (json == null) return emptyMap()
        return JsonParser.parseString(json).asJsonObject.entrySet().associate { (key, value) ->
            val locator = gson.fromJson(value, ReadingLocator::class.java)
            require(key == locator.sourceKey && locator.chapterIndex >= 0 && locator.offset >= 0) {
                "书签换源映射无效"
            }
            key to locator
        }
    }

    fun encode(mappings: Map<String, ReadingLocator>): String = JsonObject().apply {
        mappings.forEach { (key, locator) -> add(key, gson.toJsonTree(locator)) }
    }.toString()
}
