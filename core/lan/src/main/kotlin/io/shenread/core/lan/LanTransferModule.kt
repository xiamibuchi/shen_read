package io.shenread.core.lan

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.LanTransferRepository
import kotlinx.coroutines.CoroutineDispatcher
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object LanTransferModule {
    @Provides
    @Singleton
    fun transfers(
        @ApplicationContext context: Context,
        repository: LanTransferRepository,
        @IoDispatcher io: CoroutineDispatcher,
    ): LanTransferEngine = LanTransferEngine(File(context.noBackupFilesDir, "lan-transfers"), repository, io)
}
