package io.shenread.core.database.dao

import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.shenread.core.database.entity.ChapterContentEntity

/** Content-only cache queries shared by the transactional chapter DAO. */
interface ChapterContentQueries {
    @Query("DELETE FROM chapter_contents WHERE book_url = :bookUrl AND chapter_index = :index")
    suspend fun clearChapterContent(bookUrl: String, index: Int)

    @Query(
        "SELECT chapter_index AS chapterIndex, cached_at AS cachedAt, length(CAST(content AS BLOB)) AS bytes " +
            "FROM chapter_contents WHERE book_url = :bookUrl ORDER BY chapter_index",
    )
    suspend fun searchCacheMetadata(bookUrl: String): List<SearchCacheMetadata>

    @Query("SELECT length(CAST(content AS BLOB)) FROM chapter_contents WHERE cache_key = :key")
    suspend fun contentByteLength(key: String): Long?

    @Query("SELECT substr(CAST(content AS BLOB), :start, :count) FROM chapter_contents WHERE cache_key = :key")
    suspend fun contentBytes(key: String, start: Long, count: Int): ByteArray?

    @Query("SELECT * FROM chapter_contents WHERE cache_key = :cacheKey")
    suspend fun getContent(cacheKey: String): ChapterContentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertContent(content: ChapterContentEntity)
}
