package io.shenread.core.data.source

import io.shenread.core.data.repository.SourceSessionRepository
import io.shenread.core.model.source.BookSource

/** Search item variables belong to a book, never to the next search result or another source. */
internal class BookRuleVariables(private val sessions: SourceSessionRepository?) {
    private val memory = object : LinkedHashMap<String, Map<String, String>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<String, String>>): Boolean =
            size > MAX_BOOKS
    }

    @Synchronized
    fun read(source: BookSource, url: String): Map<String, String> {
        val key = key(source, url)
        return memory[key] ?: readStored(source, url, key).also { memory[key] = it }
    }

    @Synchronized
    fun save(source: BookSource, url: String, values: Map<String, String>) {
        val key = key(source, url)
        val copy = values.toMap()
        memory[key] = copy
        sessions?.saveBookVariables(key, copy)
    }

    private fun key(source: BookSource, url: String): String {
        val rules = listOf(
            source.header, source.jsLib, source.searchUrl, source.exploreUrl, source.ruleSearch,
            source.ruleExplore, source.ruleBookInfo, source.ruleToc, source.ruleContent, source.loginCheckJs,
        )
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(com.google.gson.Gson().toJson(rules).toByteArray())
            .joinToString("") { "%02x".format(it) }
        return "${source.url}\n$digest\n$url"
    }

    private fun readStored(source: BookSource, url: String, key: String): Map<String, String> {
        val store = sessions ?: return emptyMap()
        val hashes = listOf(
            source.hashCode(),
            (
                (source.hashCode() - (source.ruleReview?.hashCode() ?: 0)).toLong() * INVERSE_31
                ).toInt(),
        )
        val candidates = listOf(key) + hashes.map { "${source.url}\n$it\n$url" }
        for (candidate in candidates) {
            val values = store.bookVariables(candidate)
            if (values.isNotEmpty()) {
                if (candidate != key) store.saveBookVariables(key, values)
                return values
            }
        }
        return emptyMap()
    }

    private companion object {
        const val MAX_BOOKS = 256

        // Inverse of 31 modulo 2^32 recovers the previous data-class hash before ruleReview was appended.
        const val INVERSE_31 = 3_186_588_639L
    }
}
