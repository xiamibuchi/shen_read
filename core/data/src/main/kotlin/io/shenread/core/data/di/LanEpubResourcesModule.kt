package io.shenread.core.data.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.LanEpubResourcesRepository
import io.shenread.core.data.repository.DeviceLanEpubResourcesRepository

@Module
@InstallIn(SingletonComponent::class)
abstract class LanEpubResourcesModule {
    @Binds
    abstract fun bindEpubResources(implementation: DeviceLanEpubResourcesRepository): LanEpubResourcesRepository
}
