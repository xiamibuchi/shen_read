package io.shenread.core.data.repository

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.BookGroupRepository

@Module
@InstallIn(SingletonComponent::class)
abstract class BookGroupModule {
    @Binds
    abstract fun bindBookGroups(repository: RoomBookGroupRepository): BookGroupRepository
}
