package io.shenread.app

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.shenread.core.model.book.CloudOAuthClients

@Module
@InstallIn(SingletonComponent::class)
object CloudOAuthModule {
    @Provides fun clients(): CloudOAuthClients = CloudOAuthClients(
        BuildConfig.ONEDRIVE_CLIENT_ID,
        BuildConfig.DROPBOX_APP_KEY,
    )
}
