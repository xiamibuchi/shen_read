package io.shenread.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import io.shenread.core.database.entity.BookSourceEntity
import kotlinx.coroutines.flow.Flow

@Dao
@Suppress("TooManyFunctions") // Keep import, removal and recovery in the same Room transaction boundary.
interface BookSourceDao {
    @Query(
        """
        SELECT source_url AS url, name, COALESCE(group_name, '') AS groupName, enabled FROM book_sources
        WHERE removed = 0 AND (:query = '' OR instr(lower(name), lower(:query)) > 0
          OR instr(lower(source_url), lower(:query)) > 0 OR instr(lower(COALESCE(group_name, '')), lower(:query)) > 0)
        ORDER BY name COLLATE NOCASE, source_url LIMIT :limit OFFSET :offset
    """,
    )
    suspend fun managementPage(query: String, limit: Int, offset: Int): List<SourceManagementRow>

    @Query(
        """
        SELECT COUNT(*) FROM book_sources WHERE removed = 0 AND (:query = '' OR instr(lower(name), lower(:query)) > 0
          OR instr(lower(source_url), lower(:query)) > 0 OR instr(lower(COALESCE(group_name, '')), lower(:query)) > 0)
    """,
    )
    suspend fun managementCount(query: String): Int

    @Query(
        """
        WITH source_meta AS (
            SELECT source_url, name, group_name, enabled, removed, explore_url, updated_at,
                   CASE WHEN json_valid(raw_json) THEN raw_json ELSE NULL END AS doc
            FROM book_sources WHERE :includeDisabled OR (enabled = 1 AND removed = 0)
        )
        SELECT source_url AS url, name, (enabled AND NOT removed) AS enabled, removed, updated_at AS updatedAt,
               COALESCE(group_name, json_extract(doc, '$.bookSourceGroup')) AS groupName,
               CASE WHEN length(trim(explore_url)) > 0 THEN 1 ELSE 0 END AS hasExplore,
               CASE WHEN length(trim(json_extract(doc, '$.loginUrl'))) > 0 THEN 1 ELSE 0 END AS hasLogin,
               CASE WHEN length(trim(json_extract(doc, '$.loginUi'))) > 0 THEN 1 ELSE 0 END AS hasLoginUi,
               CAST(json_extract(doc, '$.enabledExplore') AS TEXT) AS enabledExplore,
               CAST(json_extract(doc, '$.bookSourceType') AS TEXT) AS sourceType,
               CAST(json_extract(doc, '$.customOrder') AS TEXT) AS customOrder,
               CAST(json_extract(doc, '$.lastUpdateTime') AS TEXT) AS lastUpdateTime,
               CAST(json_extract(doc, '$.respondTime') AS TEXT) AS respondTime,
               CAST(json_extract(doc, '$.weight') AS TEXT) AS weight,
               substr(json_extract(doc, '$.bookSourceComment'), 1, 2048) AS comment,
               json_extract(doc, '$.bookUrlPattern') AS bookUrlPattern
        FROM source_meta ORDER BY name ASC
        """,
    )
    fun observeSummaries(includeDisabled: Boolean): Flow<List<BookSourceSummaryRow>>

    @Query("SELECT source_url FROM book_sources ORDER BY name ASC")
    suspend fun getUrls(): List<String>

    @Query("SELECT enabled FROM book_sources WHERE source_url = :sourceUrl")
    suspend fun getEnabled(sourceUrl: String): Boolean?

    @Query("UPDATE book_sources SET enabled = :enabled WHERE source_url = :sourceUrl AND removed = 0")
    suspend fun updateEnabled(sourceUrl: String, enabled: Boolean)

    @Query("UPDATE book_sources SET removed = :removed WHERE source_url = :sourceUrl")
    suspend fun setRemoved(sourceUrl: String, removed: Boolean)

    @Query("SELECT source_url FROM book_sources WHERE removed = 1")
    suspend fun getRemovedUrls(): List<String>

    @Query(
        """
        SELECT source_url, name, group_name, enabled, updated_at, removed, raw_json,
               NULL AS header_json, NULL AS search_url, NULL AS explore_url,
               NULL AS rule_search_json, NULL AS rule_toc_json, NULL AS rule_content_json,
               NULL AS rule_book_info_json, NULL AS rule_explore_json
        FROM book_sources WHERE source_url = :sourceUrl
        """,
    )
    suspend fun getDocument(sourceUrl: String): BookSourceEntity?

    @Query(
        """
        SELECT source_url, name, group_name, enabled, updated_at, removed, header_json, search_url, explore_url,
               CASE WHEN :search THEN rule_search_json END AS rule_search_json,
               CASE WHEN :explore THEN rule_explore_json END AS rule_explore_json,
               CASE WHEN :bookInfo THEN rule_book_info_json END AS rule_book_info_json,
               CASE WHEN :reading THEN rule_toc_json END AS rule_toc_json,
               CASE WHEN :reading THEN rule_content_json END AS rule_content_json,
               NULL AS raw_json
        FROM book_sources WHERE source_url = :sourceUrl
        """,
    )
    suspend fun getRules(
        sourceUrl: String,
        search: Boolean,
        explore: Boolean,
        bookInfo: Boolean,
        reading: Boolean,
    ): BookSourceEntity?

    @Transaction
    suspend fun getByUrl(
        sourceUrl: String,
        search: Boolean = true,
        explore: Boolean = true,
        bookInfo: Boolean = true,
        reading: Boolean = true,
    ): BookSourceEntity? = getRules(sourceUrl, search, explore, bookInfo, reading)?.copy(
        rawJson = getDocument(sourceUrl)?.rawJson,
    )

    @Transaction
    suspend fun getExportable(sourceUrl: String): BookSourceEntity? {
        val document = getDocument(sourceUrl) ?: return null
        return if (document.rawJson == null) getByUrl(sourceUrl) else document
    }

    @Upsert
    suspend fun upsert(source: BookSourceEntity)

    @Upsert
    suspend fun upsertAll(sources: List<BookSourceEntity>)

    @Transaction
    suspend fun upsertImported(sources: List<BookSourceEntity>): Int {
        val removed = getRemovedUrls().toHashSet()
        val allowed = sources.filterNot { it.sourceUrl in removed }.map { source ->
            source.copy(enabled = getEnabled(source.sourceUrl) ?: source.enabled)
        }
        upsertAll(allowed)
        return allowed.size
    }

    @Query("DELETE FROM book_sources WHERE source_url = :sourceUrl")
    suspend fun deleteByUrl(sourceUrl: String)

    @Query("SELECT COUNT(*) FROM book_sources")
    suspend fun count(): Int

    @Transaction
    suspend fun deleteSelected(urls: Set<String>) {
        urls.forEach { deleteByUrl(it) }
    }

    @Transaction
    suspend fun enableSelected(urls: Set<String>, enabled: Boolean) {
        urls.forEach { url -> updateEnabled(url, enabled) }
    }

    @Transaction
    suspend fun replaceExisting(source: BookSourceEntity) {
        val current = getDocument(source.sourceUrl) ?: error("书源已不存在")
        upsert(source.copy(enabled = current.enabled, removed = current.removed))
    }

    /** Read and write management changes in one transaction so concurrent edits cannot be lost. */
    @Transaction
    suspend fun transformAll(transform: (List<BookSourceEntity>) -> List<BookSourceEntity>) {
        upsertAll(transform(getUrls().mapNotNull { getByUrl(it) }))
    }

    @Transaction
    suspend fun insertNew(source: BookSourceEntity) {
        require(getEnabled(source.sourceUrl) == null) { "此书源标识已存在，请修改标识后保存" }
        upsert(source)
    }
}

data class SourceManagementRow(val url: String, val name: String, val groupName: String, val enabled: Boolean)

data class BookSourceSummaryRow(
    val url: String,
    val name: String,
    val enabled: Boolean,
    val groupName: String?,
    val hasExplore: Boolean,
    val hasLogin: Boolean,
    val hasLoginUi: Boolean,
    val enabledExplore: String?,
    val sourceType: String?,
    val customOrder: String?,
    val lastUpdateTime: String?,
    val respondTime: String?,
    val weight: String?,
    val comment: String?,
    val bookUrlPattern: String?,
    val removed: Boolean,
    val updatedAt: Long,
)

