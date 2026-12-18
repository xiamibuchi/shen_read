package io.shenread.core.data.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.contracts.repository.LocalBookRepository
import io.shenread.core.contracts.repository.PrivacyRepository
import io.shenread.core.contracts.repository.ReadingSessionRepository
import io.shenread.core.contracts.repository.ReplaceRuleRepository
import io.shenread.core.data.repository.BookmarkRepository
import io.shenread.core.data.repository.DefaultReaderSettingsRepository
import io.shenread.core.data.repository.HighlightRepository
import io.shenread.core.data.repository.ManagedLocalBookRepository
import io.shenread.core.data.repository.OfflineFirstBookRepository
import io.shenread.core.data.repository.OfflineFirstChapterRepository
import io.shenread.core.data.repository.ReaderSettingsRepository
import io.shenread.core.data.repository.RoomBookmarkRepository
import io.shenread.core.data.repository.RoomHighlightRepository
import io.shenread.core.data.repository.RoomPrivacyRepository
import io.shenread.core.data.repository.RoomReplaceRuleRepository
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class DataModule {
    @Binds
    @Singleton
    abstract fun bindsPrivacyRepository(impl: RoomPrivacyRepository): PrivacyRepository

    @Binds
    @Singleton
    abstract fun bindsWebReadingRepository(
        impl: io.shenread.core.data.repository.DeviceWebReadingRepository,
    ): io.shenread.core.contracts.repository.WebReadingRepository

    @Binds
    @Singleton
    abstract fun bindSourceBackups(
        impl: io.shenread.core.data.repository.LocalSourceBackupRepository,
    ): io.shenread.core.contracts.repository.SourceBackupRepository

    @Binds
    @Singleton
    abstract fun bindsProgressSyncRepository(
        impl: io.shenread.core.data.sync.WebDavProgressSyncRepository,
    ): io.shenread.core.contracts.repository.ProgressSyncRepository

    @Binds
    @Singleton
    abstract fun bindsBookExportRepository(
        impl: io.shenread.core.data.repository.ManagedBookExportRepository,
    ): io.shenread.core.contracts.repository.BookExportRepository

    @Binds
    @Singleton
    abstract fun bindsBookSearchContentRepository(
        impl: io.shenread.core.data.repository.CachedBookSearchContentRepository,
    ): io.shenread.core.contracts.repository.BookSearchContentRepository

    @Binds
    @Singleton
    abstract fun bindsLocalPublicationRepository(
        impl: io.shenread.core.data.repository.ManagedLocalPublicationRepository,
    ): io.shenread.core.contracts.repository.LocalPublicationRepository

    @Binds
    @Singleton
    abstract fun bindsLocalBookRepository(impl: ManagedLocalBookRepository): LocalBookRepository

    @Binds
    @Singleton
    abstract fun bindsBookRepository(impl: OfflineFirstBookRepository): BookRepository

    @Binds
    @Singleton
    abstract fun bindsChapterRepository(impl: OfflineFirstChapterRepository): ChapterRepository

    @Binds
    @Singleton
    abstract fun bindsReaderSettingsRepository(impl: DefaultReaderSettingsRepository): ReaderSettingsRepository

    @Binds
    @Singleton
    abstract fun bindsBookmarkRepository(impl: RoomBookmarkRepository): BookmarkRepository

    @Binds
    @Singleton
    abstract fun bindsReplaceRuleRepository(impl: RoomReplaceRuleRepository): ReplaceRuleRepository

    @Binds
    @Singleton
    abstract fun bindsHighlightRepository(impl: RoomHighlightRepository): HighlightRepository

    @Binds
    @Singleton
    abstract fun bindsReadingSessionRepository(
        impl: io.shenread.core.data.repository.RoomReadingSessionRepository,
    ): ReadingSessionRepository
}
