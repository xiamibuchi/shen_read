package io.shenread.core.data.repository

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.StorageRepository

@Module
@InstallIn(SingletonComponent::class)
abstract class StorageModule {
    @Binds
    abstract fun maintenance(
        implementation: CacheMaintenanceGate,
    ): io.shenread.core.contracts.repository.CacheMaintenance

    @Binds abstract fun storage(implementation: ManagedStorageRepository): StorageRepository
}
