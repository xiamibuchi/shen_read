package io.shenread.core.database.di

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.shenread.core.database.DatabaseMigrations
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.dao.BookDao
import io.shenread.core.database.dao.BookSourceDao
import io.shenread.core.database.dao.BookmarkDao
import io.shenread.core.database.dao.ChapterDao
import io.shenread.core.database.dao.HighlightDao
import io.shenread.core.database.dao.ReplaceRuleDao
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides
    fun providesBookChanges(database: ShenReadDatabase): io.shenread.core.database.BookChanges = database.bookChanges

    @Provides
    fun providesDownloadTaskDao(database: ShenReadDatabase): io.shenread.core.database.dao.DownloadTaskDao =
        database.downloadTaskDao()

    @Provides
    @Singleton
    fun providesDatabase(@ApplicationContext context: Context): ShenReadDatabase =
        Room.databaseBuilder(context, ShenReadDatabase::class.java, "shenread.db")
            // 迁移必须逐个注册：找不到迁移时 Room 会抛异常（而不是清空数据），
            // 这样问题在开发期就暴露，不会等到用户升级后才发现数据没了。
            .addMigrations(*DatabaseMigrations.ALL)
            .build()

    @Provides
    fun providesBookDao(database: ShenReadDatabase): BookDao = database.bookDao()

    @Provides
    fun providesChapterDao(database: ShenReadDatabase): ChapterDao = database.chapterDao()

    @Provides
    fun providesBookSourceDao(database: ShenReadDatabase): BookSourceDao = database.bookSourceDao()

    @Provides
    fun providesBookmarkDao(database: ShenReadDatabase): BookmarkDao = database.bookmarkDao()

    @Provides
    fun providesHighlightDao(database: ShenReadDatabase): HighlightDao = database.highlightDao()

    @Provides
    fun providesReplaceRuleDao(database: ShenReadDatabase): ReplaceRuleDao = database.replaceRuleDao()
}
