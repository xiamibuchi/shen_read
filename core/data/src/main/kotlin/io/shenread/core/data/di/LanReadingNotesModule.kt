package io.shenread.core.data.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.LanReadingNotesRepository
import io.shenread.core.data.repository.DeviceLanReadingNotesRepository

@Module
@InstallIn(SingletonComponent::class)
abstract class LanReadingNotesModule {
    @Binds
    abstract fun bindNotes(implementation: DeviceLanReadingNotesRepository): LanReadingNotesRepository
}
