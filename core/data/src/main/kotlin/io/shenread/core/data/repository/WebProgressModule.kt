package io.shenread.core.data.repository

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.LanReadingProgressRepository
import io.shenread.core.contracts.repository.WebProgressRepository
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class WebProgressModule {
    @Binds @Singleton
    abstract fun progress(impl: DeviceWebProgressRepository): WebProgressRepository

    @Binds @Singleton
    abstract fun linkedProgress(impl: DeviceLanReadingProgressRepository): LanReadingProgressRepository
}
