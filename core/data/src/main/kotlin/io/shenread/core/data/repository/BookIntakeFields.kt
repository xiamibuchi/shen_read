package io.shenread.core.data.repository

import androidx.room.withTransaction
import io.shenread.core.data.mapper.toBook
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookCarryOptions
import io.shenread.core.model.book.BookId

/** Runs inside the publication transaction; managed covers are content addressed and reference counted by usage. */
internal suspend fun carryBookFields(
    database: ShenReadDatabase,
    covers: BookCoverRepository?,
    from: Book,
    to: BookId,
    options: BookCarryOptions,
) {
    require(from.id != to) { "携带字段的来源与目标不能相同" }
    val cover = if (options.customCover) covers?.asset(from.id) else null
    require(!options.customCover || from.customCoverUrl == null || cover != null) { "旧书自定义封面不可用，请重新预览" }
    database.withTransaction {
        val books = database.bookDao()
        val source = requireNotNull(books.getByUrl(from.id.value)) { "旧书已不存在，请重新预览" }
        require(source.toBook() == from) { "旧书已变化，请重新预览携带字段" }
        val target = requireNotNull(books.getByUrl(to.value)) { "目标图书已不存在" }
        books.upsert(
            target.copy(
                groupId = if (options.group) source.groupId else target.groupId,
                name = if (options.name) source.name else target.name,
                author = if (options.author) source.author else target.author,
                intro = if (options.intro) source.intro else target.intro,
            ),
        )
        if (options.tags) {
            val sourceEntry = database.bookshelfDao().get(from.id.value)
            val targetEntry = database.bookshelfDao().get(to.value)
            if (sourceEntry != null && targetEntry != null) {
                database.bookshelfDao().put(targetEntry.copy(tags = sourceEntry.tags))
            }
        }
        if (options.customCover && cover != null) books.setCustomCover(to.value, source.customCoverUrl)
    }
}
