package io.shenread.core.data.repository

import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.ReplaceRuleRepository
import io.shenread.core.database.dao.ReplaceRuleDao
import io.shenread.core.database.entity.ReplaceRuleEntity
import io.shenread.core.model.settings.ReplaceRule
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomReplaceRuleRepository @Inject constructor(
    private val dao: ReplaceRuleDao,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : ReplaceRuleRepository {

    override fun observeAll(): Flow<List<ReplaceRule>> = dao.observeAll().map { list -> list.map { it.toModel() } }

    override suspend fun getEnabledFor(sourceUrl: String): List<ReplaceRule> = withContext(ioDispatcher) {
        dao.getEnabled()
            .filter { it.scopeSourceUrl == null || it.scopeSourceUrl == sourceUrl }
            // 按 sortOrder 排序：顺序会影响结果（先去水印再去空行 ≠ 反过来）
            .sortedBy { it.sortOrder }
            .map { it.toModel() }
    }

    override suspend fun upsert(rule: ReplaceRule): Long = withContext(ioDispatcher) {
        dao.upsert(rule.toEntity())
    }

    override suspend fun delete(id: Long) {
        withContext(ioDispatcher) { dao.deleteById(id) }
    }

    override suspend fun renameGroup(oldGroup: String, newGroup: String?) {
        withContext(ioDispatcher) { dao.renameGroup(oldGroup, newGroup) }
    }

    override suspend fun createGroup(group: String) {
        withContext(ioDispatcher) { dao.assignUngroupedTo(group) }
    }

    override suspend fun import(rules: List<ReplaceRule>) {
        withContext(ioDispatcher) {
            // id 置 0 让数据库自增，避免覆盖同 id 的既有规则
            dao.upsertAll(rules.map { it.copy(id = 0).toEntity() })
        }
    }

    override suspend fun exportAll(): List<ReplaceRule> = withContext(ioDispatcher) {
        dao.getAll().sortedBy { it.sortOrder }.map { it.toModel() }
    }

    private fun ReplaceRuleEntity.toModel() = ReplaceRule(
        id = id,
        name = name,
        pattern = pattern,
        replacement = replacement,
        isRegex = isRegex,
        enabled = enabled,
        scopeSourceUrl = scopeSourceUrl,
        group = group,
        sortOrder = sortOrder,
        scopeTitle = scopeTitle,
        scopeSource = scopeSource,
        scopeContent = scopeContent,
        scope = scope,
        excludeScope = excludeScope,
        timeoutMillisecond = timeoutMillisecond,
    )

    private fun ReplaceRule.toEntity() = ReplaceRuleEntity(
        id = id,
        name = name,
        pattern = pattern,
        replacement = replacement,
        isRegex = isRegex,
        enabled = enabled,
        scopeSourceUrl = scopeSourceUrl,
        group = group,
        sortOrder = sortOrder,
        scopeTitle = scopeTitle,
        scopeSource = scopeSource,
        scopeContent = scopeContent,
        scope = scope,
        excludeScope = excludeScope,
        timeoutMillisecond = timeoutMillisecond,
    )
}
