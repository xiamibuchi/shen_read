package io.shenread.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 书源表。
 *
 * 规则字段（`ruleSearch` / `ruleToc` / `ruleContent`）以 **JSON 字符串** 存储，
 * 而不是拆成几十列：
 * - 书源 JSON 有 47 个 `rule*` 字段，拆列会导致每次字段增减都要改表
 * - 规则本身是不透明文本，数据库不需要理解它的结构
 *
 * `url` 用书源的 `bookSourceUrl` 作主键，与旧库一致 —— 书源的天然身份就是它的站点地址。
 */
@Entity(tableName = "book_sources")
data class BookSourceEntity(
    @PrimaryKey
    @ColumnInfo(name = "source_url")
    val sourceUrl: String,

    @ColumnInfo(name = "name")
    val name: String,

    @ColumnInfo(name = "group_name")
    val groupName: String? = null,

    @ColumnInfo(name = "enabled", defaultValue = "1")
    val enabled: Boolean = true,

    /** 书源级请求头，JSON 字符串。 */
    @ColumnInfo(name = "header_json")
    val headerJson: String? = null,

    /** 搜索 URL 规则，含 `{{key}}` / `{{page}}`。 */
    @ColumnInfo(name = "search_url")
    val searchUrl: String? = null,

    @ColumnInfo(name = "rule_search_json")
    val ruleSearchJson: String? = null,

    @ColumnInfo(name = "rule_toc_json")
    val ruleTocJson: String? = null,

    @ColumnInfo(name = "rule_content_json")
    val ruleContentJson: String? = null,

    /** 发现页 URL 规则。 */
    @ColumnInfo(name = "explore_url")
    val exploreUrl: String? = null,

    @ColumnInfo(name = "rule_book_info_json")
    val ruleBookInfoJson: String? = null,

    @ColumnInfo(name = "rule_explore_json")
    val ruleExploreJson: String? = null,

    /**
     * **原始书源 JSON，逐字保存**。
     *
     * 书源有 20+ 个字段，拆成列一定会漏（之前就漏了 `ruleBookInfo` / `exploreUrl` /
     * `loginUrl` 等 13 个）。漏一个字段 = 导入后的书源少一块能力，而且**静默**。
     * 这一列是「书源语义不变」的兜底：导入存原文，导出原样吐出。
     */
    @ColumnInfo(name = "raw_json")
    val rawJson: String? = null,

    @ColumnInfo(name = "updated_at", defaultValue = "0")
    val updatedAt: Long = 0,

    @ColumnInfo(name = "removed", defaultValue = "0")
    val removed: Boolean = false,
)

