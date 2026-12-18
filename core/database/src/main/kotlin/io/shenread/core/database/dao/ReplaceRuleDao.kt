package io.shenread.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import io.shenread.core.database.entity.ReplaceRuleEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ReplaceRuleDao {

    @Query("SELECT * FROM replace_rules ORDER BY sort_order ASC, id ASC")
    fun observeAll(): Flow<List<ReplaceRuleEntity>>

    @Query("SELECT * FROM replace_rules WHERE enabled = 1 ORDER BY sort_order ASC, id ASC")
    suspend fun getEnabled(): List<ReplaceRuleEntity>

    @Query("SELECT * FROM replace_rules ORDER BY sort_order ASC, id ASC")
    suspend fun getAll(): List<ReplaceRuleEntity>

    @Upsert
    suspend fun upsert(rule: ReplaceRuleEntity): Long

    @Query("DELETE FROM replace_rules WHERE id = :id")
    suspend fun deleteById(id: Long)

    /** 重命名/删除分组：把属于该组的规则批量改到新分组（null = 移出分组）。 */
    @Query("UPDATE replace_rules SET group_name = :newGroup WHERE group_name = :oldGroup")
    suspend fun renameGroup(oldGroup: String, newGroup: String?)

    /** 把「未分组」的规则纳入某个分组（新建分组时用，与旧版阅读器 一致）。 */
    @Query("UPDATE replace_rules SET group_name = :group WHERE group_name IS NULL OR group_name = ''")
    suspend fun assignUngroupedTo(group: String)

    /** 导入时批量写入。 */
    @Upsert
    suspend fun upsertAll(rules: List<ReplaceRuleEntity>)
}
