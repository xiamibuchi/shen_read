package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.data.repository.RoomBookSourceRepository
import io.shenread.core.database.dao.BookSourceDao
import io.shenread.core.database.dao.BookSourceSummaryRow
import io.shenread.core.database.entity.BookSourceEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * 发现页规则（`ruleExplore`）的存取。
 *
 * 曾经只存了 `exploreUrl` 没有解析 `ruleExplore`，
 * 表现是发现页能显示分组 Tab（分组来自 exploreUrl）但一个条目都拿不到（规则为 null）。
 * 这类「字段丢了一半」的 bug 不会报错，只会让页面静默空白。
 */
class ExploreRulePersistenceTest {

    private class FakeDao : BookSourceDao {
        val store = LinkedHashMap<String, BookSourceEntity>()

        override suspend fun managementPage(
            query: String,
            limit: Int,
            offset: Int,
        ): List<io.shenread.core.database.dao.SourceManagementRow> = error("发现规则测试不使用管理分页")
        override suspend fun managementCount(query: String): Int = error("发现规则测试不使用管理分页")

        override fun observeSummaries(includeDisabled: Boolean): Flow<List<BookSourceSummaryRow>> = error("Not used")
        override suspend fun getUrls(): List<String> = store.keys.toList()
        override suspend fun getEnabled(sourceUrl: String): Boolean? = store[sourceUrl]?.enabled
        override suspend fun setRemoved(sourceUrl: String, removed: Boolean) {
            store[sourceUrl]?.let { store[sourceUrl] = it.copy(removed = removed) }
        }
        override suspend fun getRemovedUrls(): List<String> = store.values.filter { it.removed }.map { it.sourceUrl }
        override suspend fun updateEnabled(sourceUrl: String, enabled: Boolean) {
            store[sourceUrl]?.let { store[sourceUrl] = it.copy(enabled = enabled) }
        }

        override suspend fun getDocument(sourceUrl: String): BookSourceEntity? = store[sourceUrl]

        override suspend fun getRules(
            sourceUrl: String,
            search: Boolean,
            explore: Boolean,
            bookInfo: Boolean,
            reading: Boolean,
        ): BookSourceEntity? = store[sourceUrl]?.copy(
            rawJson = null,
            ruleSearchJson = store[sourceUrl]?.ruleSearchJson.takeIf { search },
            ruleExploreJson = store[sourceUrl]?.ruleExploreJson.takeIf { explore },
            ruleBookInfoJson = store[sourceUrl]?.ruleBookInfoJson.takeIf { bookInfo },
            ruleContentJson = store[sourceUrl]?.ruleContentJson.takeIf { reading },
            ruleTocJson = store[sourceUrl]?.ruleTocJson.takeIf { reading },
        )

        override suspend fun upsert(source: BookSourceEntity) {
            store[source.sourceUrl] = source
        }

        override suspend fun upsertAll(sources: List<BookSourceEntity>) {
            sources.forEach { store[it.sourceUrl] = it }
        }

        override suspend fun deleteByUrl(sourceUrl: String) {
            store.remove(sourceUrl)
        }

        override suspend fun count(): Int = store.size
    }

    private val repository = RoomBookSourceRepository(FakeDao(), Dispatchers.Unconfined)

    private val json = """
        [{
          "bookSourceUrl": "https://explore.com",
          "bookSourceName": "发现源",
          "exploreUrl": "[{\"title\":\"全部\",\"url\":\"/list\"}]",
          "ruleExplore": {
            "bookList": "class.item",
            "name": "class.t@text",
            "author": "class.a@text",
            "bookUrl": "class.t@href"
          }
        }]
    """.trimIndent()

    @Test
    fun `rule explore survives import round trip`() = runTest {
        repository.import(json)
        val source = repository.getSource("https://explore.com")

        assertThat(source).isNotNull()
        assertThat(source!!.exploreUrl).isNotNull()
        assertThat(source.ruleExplore).isNotNull()
        assertThat(source.ruleExplore?.bookList).isEqualTo("class.item")
        assertThat(source.ruleExplore?.name).isEqualTo("class.t@text")
        assertThat(source.ruleExplore?.bookUrl).isEqualTo("class.t@href")
    }

    @Test
    fun `export keeps rule explore`() = runTest {
        repository.import(json)
        val exported = repository.exportAll()

        assertThat(exported).contains("ruleExplore")
        assertThat(exported).contains("class.item")
    }
}

