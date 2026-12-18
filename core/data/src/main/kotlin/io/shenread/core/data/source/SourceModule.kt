package io.shenread.core.data.source

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.source.RemoteSourceFetcher
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.data.repository.RoomBookSourceRepository
import io.shenread.engine.js.HostServices
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class SourceModule {
    @Binds
    abstract fun bindsContentSubscriptions(
        impl: io.shenread.core.data.repository.RoomContentSubscriptions,
    ): io.shenread.core.contracts.repository.ContentSubscriptions

    @Binds
    abstract fun bindsDownloadSubscriptions(
        impl: io.shenread.core.data.repository.RoomDownloadSubscriptions,
    ): io.shenread.core.contracts.repository.DownloadSubscriptions

    @Binds
    abstract fun bindsSourceEvents(impl: BookSourceEvents): io.shenread.core.contracts.source.SourceEvents

    @Binds
    @Singleton
    abstract fun bindsChapterResourceRepository(
        impl: io.shenread.core.data.repository.OfflineChapterResourceRepository,
    ): io.shenread.core.contracts.repository.ChapterResourceRepository

    @Binds
    @Singleton
    abstract fun bindsBookImageRepository(
        impl: io.shenread.core.data.repository.SourceBookImageRepository,
    ): io.shenread.core.contracts.repository.BookImageRepository

    @Binds
    @Singleton
    abstract fun bindsHostServices(impl: OkHttpHostServices): HostServices

    @Binds
    @Singleton
    abstract fun bindsSourceParser(impl: RuleSourceParser): SourceParser

    @Binds
    @Singleton
    abstract fun bindsBookSourceRepository(impl: RoomBookSourceRepository): BookSourceRepository

    @Binds
    @Singleton
    abstract fun bindsLoginService(impl: OkHttpLoginService): LoginService

    @Binds
    @Singleton
    abstract fun bindsRemoteSourceFetcher(impl: OkHttpRemoteSourceFetcher): RemoteSourceFetcher
}
