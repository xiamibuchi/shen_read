package io.shenread.core.data.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.LanCatalogRepository
import io.shenread.core.data.repository.DeviceLanCatalogRepository
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class LanCatalogModule {
    @Binds
    @Singleton
    abstract fun catalog(impl: DeviceLanCatalogRepository): LanCatalogRepository
}
