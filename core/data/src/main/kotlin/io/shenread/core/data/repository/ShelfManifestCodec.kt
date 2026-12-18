package io.shenread.core.data.repository

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.model.book.BookType
import java.security.MessageDigest

/** Accepts our manifest and common name/author/bookUrl arrays exported by other readers. */
internal object ShelfManifestCodec {
    private val gson = Gson()

    fun decode(bytes: ByteArray): ShelfManifest {
        val text = bytes.toString(Charsets.UTF_8).trim()
        runCatching { gson.fromJson(text, ShelfManifest::class.java) }
            .getOrNull()?.takeIf { it.format == "shenread-bookshelf" }?.let { return it }
        val parsed = gson.fromJson(text, com.google.gson.JsonElement::class.java)
        val array = when {
            parsed.isJsonArray -> parsed.asJsonArray

            parsed.isJsonObject -> parsed.asJsonObject.get("books")?.takeIf { it.isJsonArray }?.asJsonArray
                ?: parsed.asJsonObject.get("data")?.takeIf { it.isJsonArray }?.asJsonArray
                ?: JsonArray()

            else -> JsonArray()
        }
        val books = array.mapNotNull { value ->
            val item = value as? JsonObject
            val plainUrl = value.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() }
            val name = item?.string("name") ?: item?.string("bookName")
                ?: plainUrl?.let(::displayName)
                ?: return@mapNotNull null
            val author = item?.string("author") ?: item?.string("bookAuthor").orEmpty()
            val url = item?.string("bookUrl") ?: item?.string("url") ?: plainUrl ?: stableUrl(name, author)
            val origin =
                item?.string("origin") ?: item?.string("source") ?: item?.string("sourceUrl") ?: "imported-list"
            BookEntity(
                bookUrl = url, name = name, author = author, origin = origin,
                coverUrl = item?.string("coverUrl") ?: item?.string("cover"), intro = item?.string("intro"),
                groupId = 0, totalChapterCount = 0, lastReadChapterTitle = null, lastReadAt = null,
                updatedAt = System.currentTimeMillis(), sourceBookUrl = url,
                type = item?.int("type") ?: BookType.TEXT.sourceValue,
            )
        }
        require(books.isNotEmpty()) { "清单没有可识别的书籍" }
        return ShelfManifest(books = books, groups = emptyList(), entries = emptyList(), positions = emptyList())
    }

    private fun JsonObject.string(name: String): String? = get(name)?.takeIf { it.isJsonPrimitive }?.asString
    private fun JsonObject.int(name: String): Int? = get(name)?.takeIf { it.isJsonPrimitive }?.asInt
    private fun stableUrl(name: String, author: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest("$name\u0000$author".toByteArray())
        return "imported://" + bytes.take(STABLE_ID_BYTES).joinToString("") { "%02x".format(it) }
    }

    private fun displayName(url: String): String = runCatching {
        java.net.URI(url).path.substringAfterLast('/').ifBlank { url }
    }.getOrDefault(url).removeSuffix(".json").ifBlank { url }

    private const val STABLE_ID_BYTES = 12
}
