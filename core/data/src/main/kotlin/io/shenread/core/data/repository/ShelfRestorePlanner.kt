package io.shenread.core.data.repository

import io.shenread.core.data.mapper.toBook
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.BookshelfEntryEntity
import io.shenread.core.model.book.*

/** Builds a complete plan: no silently filtered rows, even for unavailable originals. */
@Suppress("CyclomaticComplexMethod", "CognitiveComplexMethod")
internal object ShelfRestorePlanner {
    fun plan(
        token: String,
        input: ShelfManifest,
        existing: List<BookEntity>,
        entries: List<BookshelfEntryEntity>,
        archive: Boolean,
    ): ShelfRestorePlan {
        val shelf = entries.associateBy { it.bookUrl }
        val records = existing.map { entity ->
            val book = entity.toBook()
            val state = shelf[entity.bookUrl]
            BookSummary(
                book.id, book.name, book.author, book.coverUrl, book.lastReadChapterTitle,
                type = book.type, isLocal = book.isLocal, groupId = book.groupId,
                onShelf = state?.onShelf ?: true, archived = state?.archived ?: false,
            )
        }
        val index = WorkCandidateIndex(records)
        val byId = records.associateBy { it.id.value }
        val bySource = existing.groupBy { it.origin to it.sourceBookUrl.ifBlank { it.bookUrl } }
        val groupNames = input.groups.associate { it.id to it.name }
        val previous = mutableMapOf<Pair<String, BookType>, MutableList<WorkIdentity>>()
        val rows = input.books.map { entity ->
            val book = entity.toBook()
            val candidates = index.candidates(book).toMutableList()
            // A previously changed source may have a stable ID different from its current source URL.
            val sameSource = if (book.isLocal) emptyList() else bySource[book.origin to book.sourceBookUrl].orEmpty()
            sameSource.forEach { same ->
                val record = requireNotNull(byId[same.bookUrl])
                candidates.removeAll { it.book.id == record.id }
                candidates.add(0, WorkCandidate(record, WorkMatch.SAME_INSTANCE))
            }
            val identity = book.workIdentity()
            val bucket = previous.getOrPut(identity.title to identity.type) { mutableListOf() }
            val duplicate = bucket.any { identity.match(it) != null }
            bucket += identity
            val same = candidates.any { it.match == WorkMatch.SAME_INSTANCE }
            val missing = book.isLocal && !archive && !same
            val actions = buildSet {
                add(ShelfRestoreAction.SKIP)
                if (!same && !missing) add(ShelfRestoreAction.ADD)
                if (candidates.isNotEmpty()) add(ShelfRestoreAction.KEEP)
                if (candidates.count { it.match == WorkMatch.SAME_INSTANCE } == 1) {
                    add(ShelfRestoreAction.RESTORE_ORGANIZATION)
                }
                if (!same && !book.isLocal && candidates.any { !it.book.isLocal }) add(ShelfRestoreAction.MIGRATE)
            }
            ShelfRestoreRow(
                book,
                candidates,
                actions,
                when {
                    candidates.isNotEmpty() -> ShelfRestoreAction.KEEP
                    missing || duplicate -> ShelfRestoreAction.SKIP
                    else -> ShelfRestoreAction.ADD
                },
                reason(same, missing, duplicate, candidates),
                groupNames[book.groupId],
                book.isLocal && archive,
                when {
                    same -> ShelfRestoreOperation.UPDATE
                    candidates.isNotEmpty() -> ShelfRestoreOperation.KEEP
                    else -> ShelfRestoreOperation.INSERT
                },
            )
        }
        // Surface safe cleanup candidates in the same frozen plan. These are old local or
        // archived duplicate records that are not represented by the incoming manifest;
        // deletion is opt-in and therefore cannot surprise a normal restore.
        val incomingIds = input.books.map { it.bookUrl }.toSet()
        val duplicateIds = records.groupBy { it.workIdentity() }
            .filterValues { it.size > 1 }
            .values.flatten().map { it.id }.toSet()
        val cleanupRows = records.filter {
            it.id in duplicateIds && it.id.value !in incomingIds && (it.isLocal || !it.onShelf || it.archived)
        }.map { summary ->
            ShelfRestoreRow(
                book = existing.first { it.bookUrl == summary.id.value }.toBook(),
                candidates = emptyList(),
                actions = setOf(ShelfRestoreAction.SKIP, ShelfRestoreAction.DELETE),
                defaultAction = ShelfRestoreAction.SKIP,
                reason = "重复或临时记录；默认保留，可在恢复计划中删除",
                groupName = null,
                hasLocalOriginal = summary.isLocal,
                operation = ShelfRestoreOperation.DELETE,
            )
        }
        return ShelfRestorePlan(token, rows + cleanupRows)
    }

    private fun reason(same: Boolean, missing: Boolean, duplicate: Boolean, candidates: List<WorkCandidate>) = when {
        same -> "本机已有相同实例；默认保留本机整理与进度"
        missing -> "清单没有本地原件，无法新增；请导入原件或完整图书备份"
        candidates.any { it.match == WorkMatch.POSSIBLE_TITLE } -> "作者缺失，仅为疑似同名，请核对版本"
        candidates.isNotEmpty() -> "本机有同作品候选；不同版本不能直接复制阅读坐标"
        duplicate -> "本次输入还有同名候选；默认跳过，可明确选择共存"
        else -> "新增图书；已有阅读进度不会被覆盖"
    }

    fun validate(plan: ShelfRestorePlan, choices: List<ShelfRestoreChoice>) {
        require(choices.size == plan.rows.size && choices.map { it.bookId }.toSet().size == choices.size) {
            "恢复计划条目不完整或重复，请重新预览"
        }
        val rows = plan.rows.associateBy { it.book.id }
        val targets = mutableSetOf<BookId>()
        choices.forEach { choice ->
            val row = requireNotNull(rows[choice.bookId]) { "恢复计划包含未知图书" }
            require(choice.action in row.actions) { "图书不支持所选恢复方式" }
            if (choice.action == ShelfRestoreAction.MIGRATE) {
                val target = row.candidates.firstOrNull { it.book.id == choice.targetBookId }
                require(target != null && !target.book.isLocal && target.book.type == row.book.type) { "迁移目标无效" }
                require(targets.add(target.book.id)) { "多条输入不能同时迁移到同一本书，请保留其中一项" }
            } else {
                require(choice.targetBookId == null) { "此动作不允许指定迁移目标" }
                if (choice.action == ShelfRestoreAction.RESTORE_ORGANIZATION) {
                    val target = row.candidates.single { it.match == WorkMatch.SAME_INSTANCE }.book.id
                    require(targets.add(target)) { "多条输入不能同时修改同一本书，请保留其中一项" }
                }
            }
            require(
                choice.action == ShelfRestoreAction.RESTORE_ORGANIZATION ||
                    (!choice.restoreGroup && !choice.restoreShelfState),
            ) { "仅整理恢复允许修改已有图书的分组或入架状态" }
        }
    }
}
