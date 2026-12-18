package io.shenread.core.data.sync

import io.shenread.core.model.book.ProgressSyncProvider
import javax.inject.Inject
import javax.inject.Singleton

/** Shared provider authorization; each feature owns its data format and collection. */
@Singleton
class CloudStorageTransport @Inject internal constructor(
    private val tokens: CloudTokens,
    private val oneDrive: OneDriveProgressApi,
    private val google: GoogleDriveProgressApi,
    private val dropbox: DropboxProgressApi,
) {
    internal suspend fun <T> authorized(
        account: WebDavAccount,
        action: suspend (CloudObjectApi, CloudCredentials) -> T,
    ): T {
        val expected = requireNotNull(account.cloud) { "请先连接云盘账号" }
        val api = when (expected.provider) {
            ProgressSyncProvider.ONEDRIVE -> oneDrive
            ProgressSyncProvider.GOOGLE_DRIVE -> google
            ProgressSyncProvider.DROPBOX -> dropbox
            ProgressSyncProvider.WEBDAV -> error("WebDAV 使用独立传输")
        }
        val auth = tokens.valid(expected)
        return try {
            action(api, auth)
        } catch (error: CloudHttpException) {
            if (error.code != HTTP_UNAUTHORIZED) throw error
            action(api, tokens.valid(auth, force = true))
        }
    }
    private companion object {
        const val HTTP_UNAUTHORIZED = 401
    }
}
