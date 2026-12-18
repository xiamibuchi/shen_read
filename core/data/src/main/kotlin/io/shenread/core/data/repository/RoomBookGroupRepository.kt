package io.shenread.core.data.repository

import androidx.room.withTransaction
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookGroupRepository
import io.shenread.core.contracts.repository.PrivacyRepository
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookGroupEntity
import io.shenread.core.datastore.BookGroupSelectionStore
import io.shenread.core.model.book.BookGroup
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomBookGroupRepository @Inject constructor(
    private val database: ShenReadDatabase,
    private val selection: BookGroupSelectionStore,
    @IoDispatcher private val dispatcher: CoroutineDispatcher,
    private val privacy: PrivacyRepository? = null,
) : BookGroupRepository {
    private val dao get() = database.bookGroupDao()
    override fun observeGroups() = combine(
        dao.observeAll(),
        privacy?.privateGroups ?: kotlinx.coroutines.flow.flowOf(emptySet()),
        privacy?.unlocked ?: kotlinx.coroutines.flow.flowOf(true),
    ) { rows, privateGroups, unlocked ->
        rows.filter { unlocked || it.id !in privateGroups }
            .map { BookGroup(it.id, it.name, it.order, it.id in privateGroups) }
    }
    override val selectedGroup = combine(selection.selectedGroup, observeGroups()) { id, groups ->
        id.takeIf { id == BookGroup.ALL_GROUP_ID || id == BookGroup.UNGROUPED_ID || groups.any { it.id == id } }
            ?: BookGroup.ALL_GROUP_ID
    }

    override suspend fun selectGroup(id: Long) = withContext(dispatcher) {
        require(id in listOf(BookGroup.ALL_GROUP_ID, BookGroup.UNGROUPED_ID) || dao.getAll().any { it.id == id }) {
            "分组已不存在"
        }
        selection.select(id)
    }

    override suspend fun create(name: String): Long = withContext(dispatcher) {
        database.withTransaction {
            val groups = dao.getAll()
            validateName(name, groups)
            dao.insert(BookGroupEntity(name = name.trim(), order = (groups.maxOfOrNull { it.order } ?: -1) + 1))
        }
    }

    override suspend fun rename(id: Long, name: String) = withContext(dispatcher) {
        database.withTransaction {
            require(dao.getAll().any { it.id == id }) { "分组已不存在" }
            validateName(name, dao.getAll().filter { it.id != id })
            dao.rename(id, name.trim())
        }
    }

    override suspend fun delete(id: Long) = withContext(dispatcher) {
        require(id > 0) { "不能删除内置分组" }
        database.withTransaction {
            database.bookDao().ungroup(id)
            dao.delete(id)
        }
        if (selection.selectedGroup.first() == id) selection.select(BookGroup.ALL_GROUP_ID)
    }

    override suspend fun moveBooks(ids: List<BookId>, groupId: Long) = withContext(dispatcher) {
        database.withTransaction {
            require(groupId == 0L || dao.getAll().any { it.id == groupId }) { "分组已不存在" }
            val sourceGroups = mutableSetOf<Long>()
            // Chunk below SQLite's bind-parameter limit for large shelves.
            ids.distinct().chunked(MOVE_BATCH_SIZE).forEach { batch ->
                val urls = batch.map { it.value }
                sourceGroups += database.bookDao().groupsForBooks(urls)
                database.bookDao().moveToGroup(urls, groupId)
            }
            (sourceGroups - groupId).toList().chunked(MOVE_BATCH_SIZE).forEach { dao.deleteIfEmpty(it) }
        }
        val selected = selection.selectedGroup.first()
        if (selected > 0 && dao.getAll().none { it.id == selected }) selection.select(BookGroup.ALL_GROUP_ID)
    }

    override suspend fun reorder(ids: List<Long>) = withContext(dispatcher) {
        database.withTransaction {
            val existing = dao.getAll().map { it.id }
            require(ids.size == ids.distinct().size && ids.toSet() == existing.toSet()) { "分组已变化，请重试" }
            ids.forEachIndexed { index, id -> dao.updateOrder(id, index) }
        }
    }

    private fun validateName(name: String, groups: List<BookGroupEntity>) {
        require(name.isNotBlank()) { "分组名称不能为空" }
        require(groups.none { it.name.equals(name.trim(), ignoreCase = true) }) { "已有同名分组" }
    }

    private companion object {
        const val MOVE_BATCH_SIZE = 500
    }
}
