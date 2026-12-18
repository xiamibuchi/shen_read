package io.shenread.core.data.repository

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.LanTransferRepository
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class LanTransferModule {
    @Binds
    @Singleton
    abstract fun transfers(impl: DeviceLanTransferRepository): LanTransferRepository
}
