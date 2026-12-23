package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonParser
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
 * 书源导入与存取测试。
 *
 * 除了「三种 JSON 外壳都能吃下」，更重要的是**字段零丢失**：
 * 书源有 20+ 个字段，少一个就是少一块能力，而且不报错。
 */
class BookSourceImportTest {

    private class FakeDao : BookSourceDao {
        val store = LinkedHashMap<String, BookSourceEntity>()

        override suspend fun managementPage(
            query: String,
            limit: Int,
            offset: Int,
        ): List<io.shenread.core.database.dao.SourceManagementRow> = error("导入测试不使用管理分页")
        override suspend fun managementCount(query: String): Int = error("导入测试不使用管理分页")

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

    private val dao = FakeDao()

    // runTest 的调度器要与仓库内部一致，否则协程体不会推进
    private val repository = RoomBookSourceRepository(dao, Dispatchers.Unconfined)

    @Test
    fun `selected management preserves unknown rules and disabled state through export and refresh`() = runTest {
        repository.import(fullSourceJson)
        repository.import(sourceJson("https://other.example", "其他"))
        val selected = setOf("https://full.example.com")
        repository.setEnabled(selected, false)
        repository.setGroup(selected, "收藏,文本")
        val exported = JsonParser.parseString(repository.exportSelected(selected)).asJsonArray
        assertThat(exported.size()).isEqualTo(1)
        assertThat(exported[0].asJsonObject.get("enabled").asBoolean).isFalse()
        assertThat(exported[0].asJsonObject.get("bookSourceGroup").asString).isEqualTo("收藏,文本")
        assertThat(exported[0].asJsonObject.get("ruleReview")).isNotNull()
        repository.import(fullSourceJson)
        assertThat(repository.getSource(selected.single())!!.enabled).isFalse()
        repository.delete(selected)
        assertThat(repository.count()).isEqualTo(1)
        assertThat(repository.getSource("https://other.example")).isNotNull()
    }

    @Test
    fun `invalid replacements leave original untouched and valid replacement keeps identity`() = runTest {
        val url = "https://site.com"
        repository.import(sourceJson(url, "原始"))
        repository.setEnabled(url, false)
        for (invalid in listOf(
            "[]",
            "bad json",
            sourceJson("https://other.com", "替换"),
            sourceJson(url, ""),
        )) {
            assertThat(runCatching { repository.replace(url, invalid) }.isFailure).isTrue()
            assertThat(repository.getSource(url)!!.name).isEqualTo("原始")
            assertThat(repository.count()).isEqualTo(1)
        }
        repository.replace(url, sourceJson(url, "修改后"))
        assertThat(repository.getSource(url)!!.name).isEqualTo("修改后")
        assertThat(repository.getSource(url)!!.enabled).isFalse()
    }

    private fun sourceJson(url: String, name: String) = """
        {
          "bookSourceUrl": "$url",
          "bookSourceName": "$name",
          "bookSourceGroup": "测试",
          "enabled": true,
          "searchUrl": "https://site.com/search?q={{key}}",
          "ruleSearch": {"bookList": "class.list@li", "name": "class.n@text", "bookUrl": "class.n@href"},
          "ruleToc": {"chapterList": "class.toc@li", "chapterName": "a@text", "chapterUrl": "a@href"},
          "ruleContent": {"content": "id.content@html"}
        }
    """.trimIndent()

    /**
     * 一条字段齐全的真实书源。
     *
     * 用它做往返测试：导入 → 导出 → 逐字段比对。
     * 之前只存 3 个规则字段，`ruleBookInfo` / `exploreUrl` / `loginUrl` 等 13 个
     * 会在导入时悄悄消失 —— 表现为「导入成功但详情页/发现页失效」。
     */
    private val fullSourceJson = """
        {
          "bookSourceComment": "评论",
          "bookSourceGroup": "分组A",
          "bookSourceName": "完整书源",
          "bookSourceType": 0,
          "bookSourceUrl": "https://full.example.com",
          "bookUrlPattern": "/book/123",
          "customOrder": 7,
          "enabled": true,
          "enabledCookieJar": true,
          "enabledExplore": true,
          "exploreUrl": "发现页: /explore?page={{page}}",
          "header": "{\"UA\":\"x\"}",
          "lastUpdateTime": 1700000000000,
          "loginUrl": "/login",
          "respondTime": 321,
          "ruleBookInfo": {
            "name": "class.bookname@text",
            "author": "class.author@text",
            "coverUrl": "class.cover@src",
            "intro": "class.intro@text",
            "kind": "class.kind@text",
            "lastChapter": "class.last@text",
            "tocUrl": "class.toc@href",
            "wordCount": "class.count@text"
          },
          "ruleContent": {"content": "id.content@html", "nextContentUrl": "a.next@href"},
          "ruleExplore": {"bookList": "class.elist@li", "name": "a@text"},
          "ruleReview": {"reviewList": "class.review@li"},
          "ruleSearch": {
            "bookList": "class.list@li",
            "name": "class.n@text",
            "author": "class.a@text",
            "bookUrl": "class.n@href",
            "coverUrl": "class.c@src",
            "intro": "class.i@text",
            "kind": "class.k@text",
            "lastChapter": "class.lc@text"
          },
          "ruleToc": {
            "chapterList": "class.toc@li",
            "chapterName": "a@text",
            "chapterUrl": "a@href",
            "nextTocUrl": "a.next@href"
          },
          "searchUrl": "https://full.example.com/search?q={{key}}",
          "weight": 10
        }
    """.trimIndent()

    // ── 导入外壳 ────────────────────────────────────────────────

    @Test
    fun `imports a single source object`() = runTest {
        val result = repository.import(sourceJson("https://site.com", "测试源"))

        assertThat(result.imported).isEqualTo(1)
        assertThat(result.isSuccess).isTrue()
        assertThat(repository.count()).isEqualTo(1)
    }

    @Test
    fun `imports an array of sources`() = runTest {
        val json = "[" + sourceJson("https://a.com", "A") + "," + sourceJson("https://b.com", "B") + "]"
        val result = repository.import(json)

        assertThat(result.imported).isEqualTo(2)
        assertThat(repository.count()).isEqualTo(2)
    }

    @Test
    fun `imports legacy backup wrapper`() = runTest {
        // 旧 App 备份格式：{ "bookSources": [ ... ] }
        val json = """{"bookSources": [${sourceJson("https://c.com", "C")}]}"""
        val result = repository.import(json)

        assertThat(result.imported).isEqualTo(1)
        assertThat(repository.getSource("https://c.com")?.name).isEqualTo("C")
    }

    @Test
    fun `re-importing the same url overwrites instead of duplicating`() = runTest {
        repository.import(sourceJson("https://site.com", "旧名"))
        repository.import(sourceJson("https://site.com", "新名"))

        assertThat(repository.count()).isEqualTo(1)
        assertThat(repository.getSource("https://site.com")?.name).isEqualTo("新名")
    }

    @Test
    fun `source without name is reported instead of silently dropped`() = runTest {
        val json = """{"bookSourceUrl": "https://x.com"}"""
        val result = repository.import(json)

        assertThat(result.imported).isEqualTo(0)
        assertThat(result.isSuccess).isFalse()
        assertThat(result.failures.first()).contains("bookSourceName")
    }

    @Test
    fun `malformed json yields a clear failure not a crash`() = runTest {
        val result = repository.import("{ not json")
        assertThat(result.imported).isEqualTo(0)
        assertThat(result.failures).isNotEmpty()
    }

    // ── 字段保真（关键）────────────────────────────────────────

    @Test
    fun `full source round-trips with zero field loss`() = runTest {
        repository.import(fullSourceJson)

        val exported = repository.exportAll()
        val original = JsonParser.parseString(fullSourceJson).asJsonObject
        val roundTripped = JsonParser.parseString(exported).asJsonArray[0].asJsonObject

        // 逐字段比对：任何字段丢失都会在这里失败
        original.keySet().forEach { key ->
            assertThat(roundTripped.get(key)).isEqualTo(original.get(key))
        }
    }

    @Test
    fun `book info rule survives import`() = runTest {
        repository.import(fullSourceJson)
        val source = checkNotNull(repository.getSource("https://full.example.com"))

        // ruleBookInfo 之前被整段丢弃 → 详情页名字/封面/简介全取不到
        assertThat(source.ruleBookInfo?.name).isEqualTo("class.bookname@text")
        assertThat(source.ruleBookInfo?.tocUrl).isEqualTo("class.toc@href")
        assertThat(source.rawJson).isNotNull()
    }

    @Test
    fun `explore url survives import`() = runTest {
        repository.import(fullSourceJson)
        val source = checkNotNull(repository.getSource("https://full.example.com"))

        // exploreUrl 之前被丢弃 → 发现页完全不可用
        assertThat(source.exploreUrl).isEqualTo("发现页: /explore?page={{page}}")
    }

    @Test
    fun `search rule extra fields survive`() = runTest {
        repository.import(fullSourceJson)
        val rule = checkNotNull(repository.getSource("https://full.example.com")).ruleSearch

        // 之前只保留 bookList/name/author/bookUrl/coverUrl，其余丢失
        assertThat(rule?.intro).isEqualTo("class.i@text")
        assertThat(rule?.kind).isEqualTo("class.k@text")
        assertThat(rule?.lastChapter).isEqualTo("class.lc@text")
    }

    @Test
    fun `toc next page url survives`() = runTest {
        repository.import(fullSourceJson)
        val toc = checkNotNull(repository.getSource("https://full.example.com")).ruleToc

        // 目录分页丢失会导致长书只能看到第一页目录
        assertThat(toc?.nextTocUrl).isEqualTo("a.next@href")
    }

    @Test
    fun `image scripts are usable after import and survive export reimport`() = runTest {
        val json = """
            {"bookSourceUrl":"https://images.test","bookSourceName":"图片源",
            "coverDecodeJs":"cover(result)","ruleContent":{"imageDecode":"manga(result)"}}
        """.trimIndent()
        repository.import(json)
        val exported = repository.exportAll()
        repository.import(exported)
        val source = checkNotNull(repository.getSource("https://images.test"))
        assertThat(source.coverDecodeJs).isEqualTo("cover(result)")
        assertThat(source.ruleContent?.imageDecode).isEqualTo("manga(result)")
    }

    @Test
    fun `string headers and legacy double encoded rows are normalized`() = runTest {
        repository.import(fullSourceJson)
        val url = "https://full.example.com"
        assertThat(repository.getSource(url)?.header).isEqualTo("""{"UA":"x"}""")
        val stored = checkNotNull(dao.store[url])
        dao.store[url] = stored.copy(headerJson = com.google.gson.Gson().toJson(stored.headerJson))
        assertThat(repository.getSource(url)?.header).isEqualTo("""{"UA":"x"}""")
    }
}

