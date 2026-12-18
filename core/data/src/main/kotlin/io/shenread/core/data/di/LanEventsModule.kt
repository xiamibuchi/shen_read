package io.shenread.core.data.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.LanEventsRepository
import io.shenread.core.data.repository.DeviceLanEventsRepository

@Module
@InstallIn(SingletonComponent::class)
abstract class LanEventsModule {
    @Binds
    abstract fun bindEvents(implementation: DeviceLanEventsRepository): LanEventsRepository
}
