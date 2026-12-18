package io.shenread.core.data.sync

import io.shenread.core.contracts.repository.ProgressSyncRepository
import io.shenread.core.model.book.CloudOAuthClients
import io.shenread.core.model.book.ProgressSyncProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CloudAuthorization @Inject internal constructor(
    private val clients: CloudOAuthClients,
    private val vault: CloudAccountVault,
    private val http: CloudHttp,
    private val oneDrive: OneDriveProgressApi,
    private val google: GoogleDriveProgressApi,
    private val progress: ProgressSyncRepository,
) {
    suspend fun begin(provider: ProgressSyncProvider, redirect: String): String = withContext(Dispatchers.IO) {
        val client = when (provider) {
            ProgressSyncProvider.ONEDRIVE -> clients.microsoftClientId.also {
                require(it.isNotBlank()) { "此构建尚未配置 OneDrive 应用标识，请配置 ONEDRIVE_CLIENT_ID 后重新构建" }
            }

            ProgressSyncProvider.DROPBOX -> clients.dropboxAppKey.also {
                require(it.isNotBlank()) { "此构建尚未配置 Dropbox 应用标识，请配置 DROPBOX_APP_KEY 后重新构建" }
            }

            else -> error("此服务不使用网页授权")
        }
        val verifier = CloudOAuthProtocol.random()
        val state = CloudOAuthProtocol.random()
        vault.pending(
            JSONObject().put("provider", provider.name).put("clientId", client).put("redirect", redirect)
                .put("verifier", verifier).put("state", state).put("createdAt", System.currentTimeMillis()),
        )
        val base = if (provider == ProgressSyncProvider.ONEDRIVE) {
            "https://login.microsoftonline.com/common/oauth2/v2.0/authorize"
        } else {
            "https://www.dropbox.com/oauth2/authorize"
        }
        base.toHttpUrl().newBuilder().addQueryParameter("client_id", client).addQueryParameter("redirect_uri", redirect)
            .addQueryParameter("response_type", "code").addQueryParameter("state", state)
            .addQueryParameter(
                "code_challenge_method",
                "S256",
            ).addQueryParameter("code_challenge", CloudOAuthProtocol.challenge(verifier))
            .apply {
                if (provider == ProgressSyncProvider.ONEDRIVE) {
                    addQueryParameter("scope", "offline_access Files.ReadWrite.AppFolder")
                    addQueryParameter("prompt", "select_account")
                } else {
                    addQueryParameter("scope", "files.metadata.read files.content.read files.content.write")
                    addQueryParameter("token_access_type", "offline")
                }
            }.build().toString()
    }
    suspend fun complete(callback: String) = withContext(Dispatchers.IO) {
        val pending = requireNotNull(vault.pending()) { "没有待完成的云盘授权，请重新连接" }
        val code = CloudOAuthProtocol.code(callback, pending.getString("redirect"), pending.getString("state"))
        require(System.currentTimeMillis() - pending.getLong("createdAt") in 0..AUTH_TIMEOUT_MS) { "云盘授权已过期，请重新连接" }
        vault.pending(null)
        val provider = ProgressSyncProvider.valueOf(pending.getString("provider"))
        val form = FormBody.Builder().add("grant_type", "authorization_code").add("code", code)
            .add("client_id", pending.getString("clientId")).add("redirect_uri", pending.getString("redirect"))
            .add("code_verifier", pending.getString("verifier")).build()
        val response = http.execute(Request.Builder().url(CloudTokens.tokenEndpoint(provider)).post(form).build())
        val json = JSONObject(response.text)
        val access = json.getString("access_token")
        val refresh = json.getString("refresh_token")
        val expires = CloudTokens.expiry(json)
        val credentials = if (provider == ProgressSyncProvider.ONEDRIVE) {
            oneDrive.identify(access, pending.getString("clientId"), refresh, expires)
        } else {
            CloudCredentials(
                provider,
                pending.getString("clientId"),
                json.getString("account_id"),
                "Dropbox · " + json.getString("account_id").takeLast(8),
                "app-folder",
                access,
                refresh,
                expires,
            )
        }
        vault.connect(credentials)
        progress.loadSettings()
        progress.requestSync()
    }
    suspend fun completeGoogle(token: String) = withContext(Dispatchers.IO) {
        vault.connect(google.identify(token))
        progress.loadSettings()
        progress.requestSync()
    }
    private companion object {
        const val AUTH_TIMEOUT_MS = 10 * 60 * 1000L
    }
}
