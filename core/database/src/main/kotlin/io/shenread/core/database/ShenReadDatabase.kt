package io.shenread.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import io.shenread.core.database.dao.BookDao
import io.shenread.core.database.dao.BookSourceDao
import io.shenread.core.database.dao.BookmarkDao
import io.shenread.core.database.dao.ChapterDao
import io.shenread.core.database.dao.HighlightDao
import io.shenread.core.database.dao.LocalDocumentDao
import io.shenread.core.database.dao.ReplaceRuleDao
import io.shenread.core.database.entity.BookChapterEntity
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.BookGroupEntity
import io.shenread.core.database.entity.BookSourceEntity
import io.shenread.core.database.entity.BookmarkEntity
import io.shenread.core.database.entity.ChapterContentEntity
import io.shenread.core.database.entity.HighlightEntity
import io.shenread.core.database.entity.LocalDocumentEntity
import io.shenread.core.database.entity.ReadingPositionEntity
import io.shenread.core.database.entity.ReplaceRuleEntity

/**
 * 新 schema 从 version 1 开始，不继承旧库的 113 个版本。
 *
 * migration 策略：
 * - 开发期允许 downgrade 破坏性迁移（见 DatabaseModule）
 * - 上线前必须补齐 1→2 的正式 migration，并启用 Room 的 schema 校验测试
 */
@Database(
    entities = [
        io.shenread.core.database.entity.RemoteBookLinkEntity::class,
        io.shenread.core.database.entity.LibraryTaskEntity::class,
        io.shenread.core.database.entity.SubscriptionEntity::class,
        io.shenread.core.database.entity.SubscriptionArticleEntity::class,
        io.shenread.core.database.entity.SubscriptionQueryArticleEntity::class,
        io.shenread.core.database.entity.ContentStateEntity::class,
        io.shenread.core.database.entity.ContentOfflineTaskEntity::class,
        BookEntity::class,
        BookGroupEntity::class,
        BookChapterEntity::class,
        ChapterContentEntity::class,
        BookSourceEntity::class,
        BookmarkEntity::class,
        HighlightEntity::class,
        ReplaceRuleEntity::class,
        LocalDocumentEntity::class,
        ReadingPositionEntity::class,
        io.shenread.core.database.entity.BookshelfEntryEntity::class,
        io.shenread.core.database.entity.LocalPublicationEntity::class,
        io.shenread.core.database.entity.DownloadTaskEntity::class,
        io.shenread.core.database.entity.ChapterSourceOverrideEntity::class,
        io.shenread.core.database.entity.BookChangeEntity::class,
        io.shenread.core.database.entity.ProgressSyncEntity::class,
        io.shenread.core.database.entity.ReadingSessionEntity::class,
        io.shenread.core.database.entity.PrivateBookTargetEntity::class,
        io.shenread.core.database.entity.PrivateGroupTargetEntity::class,
    ],
    version = 29,
    exportSchema = true,
)
abstract class ShenReadDatabase : RoomDatabase() {
    abstract fun remoteLibraryDao(): io.shenread.core.database.dao.RemoteLibraryDao
    private val changes = lazy { BookChanges(this) }
    val bookChanges: BookChanges get() = changes.value
    abstract fun bookChangeDao(): io.shenread.core.database.dao.BookChangeDao
    abstract fun progressSyncDao(): io.shenread.core.database.dao.ProgressSyncDao
    abstract fun readingSessionDao(): io.shenread.core.database.dao.ReadingSessionDao
    abstract fun privacyTargetDao(): io.shenread.core.database.dao.PrivacyTargetDao

    override fun close() {
        if (changes.isInitialized()) changes.value.close()
        super.close()
    }

    abstract fun chapterSourceDao(): io.shenread.core.database.dao.ChapterSourceDao
    abstract fun downloadTaskDao(): io.shenread.core.database.dao.DownloadTaskDao
    abstract fun localPublicationDao(): io.shenread.core.database.dao.LocalPublicationDao
    abstract fun bookshelfDao(): io.shenread.core.database.dao.BookshelfDao
    abstract fun localDocumentDao(): LocalDocumentDao
    abstract fun bookDao(): BookDao
    abstract fun bookGroupDao(): io.shenread.core.database.dao.BookGroupDao
    abstract fun chapterDao(): ChapterDao
    abstract fun bookSourceDao(): BookSourceDao
    abstract fun bookmarkDao(): BookmarkDao
    abstract fun highlightDao(): HighlightDao
    abstract fun replaceRuleDao(): ReplaceRuleDao
    abstract fun subscriptionDao(): io.shenread.core.database.dao.SubscriptionDao
    abstract fun contentWorkspaceDao(): io.shenread.core.database.dao.ContentWorkspaceDao
}

