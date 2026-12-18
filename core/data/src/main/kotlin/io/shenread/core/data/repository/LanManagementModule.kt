package io.shenread.core.data.repository

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.LanManagementRepository
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class LanManagementModule {
    @Binds
    @Singleton
    abstract fun management(impl: DeviceLanManagementRepository): LanManagementRepository
}
