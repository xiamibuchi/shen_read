package io.shenread.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 正文替换规则。
 *
 * 用来去掉站点插入的广告、水印、"本章未完请点击下一页" 这类噪声。
 * `isRegex` 决定 [pattern] 按正则还是字面量匹配 —— 两者语义差别很大，
 * 不能自动推断（用户写 `\d+` 时可能是真想要正则，也可能就是找这五个字符）。
 */
@Entity(tableName = "replace_rules")
data class ReplaceRuleEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "name")
    val name: String,

    @ColumnInfo(name = "pattern")
    val pattern: String,

    @ColumnInfo(name = "replacement", defaultValue = "''")
    val replacement: String = "",

    @ColumnInfo(name = "is_regex", defaultValue = "0")
    val isRegex: Boolean = false,

    @ColumnInfo(name = "enabled", defaultValue = "1")
    val enabled: Boolean = true,

    /** 作用范围：为空表示全局；否则是书源 URL。 */
    @ColumnInfo(name = "scope_source_url")
    val scopeSourceUrl: String? = null,

    @ColumnInfo(name = "group_name")
    val group: String? = null,

    /** 应用顺序：小的先执行。 */
    @ColumnInfo(name = "sort_order", defaultValue = "0")
    val sortOrder: Int = 0,

    @ColumnInfo(name = "scope_title", defaultValue = "0")
    val scopeTitle: Boolean = false,

    @ColumnInfo(name = "scope_source", defaultValue = "0")
    val scopeSource: Boolean = false,

    @ColumnInfo(name = "scope_content", defaultValue = "1")
    val scopeContent: Boolean = true,
    @ColumnInfo(name = "scope")
    val scope: String? = null,
    @ColumnInfo(name = "exclude_scope")
    val excludeScope: String? = null,
    @ColumnInfo(name = "timeout_millisecond", defaultValue = "3000")
    val timeoutMillisecond: Long = 3000,
)
