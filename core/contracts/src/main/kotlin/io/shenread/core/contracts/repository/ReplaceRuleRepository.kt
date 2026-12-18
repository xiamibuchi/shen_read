package io.shenread.core.contracts.repository

import io.shenread.core.model.settings.ReplaceRule
import kotlinx.coroutines.flow.Flow

interface ReplaceRuleRepository {
    fun observeAll(): Flow<List<ReplaceRule>>

    /** 取对某个书源生效的启用规则（全局 + 该书源专属）。 */
    suspend fun getEnabledFor(sourceUrl: String): List<ReplaceRule>

    suspend fun upsert(rule: ReplaceRule): Long

    suspend fun delete(id: Long)

    /** 重命名分组；[newGroup] 为 null 表示把该组规则移出分组（规则本身保留）。 */
    suspend fun renameGroup(oldGroup: String, newGroup: String?)

    /** 新建分组：把当前未分组的规则纳入（分组由规则派生，空分组无法持久化）。 */
    suspend fun createGroup(group: String)

    /** 导入规则（追加，按 id 去重交给 DAO 的 upsert）。 */
    suspend fun import(rules: List<ReplaceRule>)

    /** 导出全部规则。 */
    suspend fun exportAll(): List<ReplaceRule>
}
