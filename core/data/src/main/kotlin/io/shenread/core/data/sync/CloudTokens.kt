package io.shenread.core.data.sync

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.model.book.ProgressSyncProvider
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal suspend fun <T> Task<T>.awaitCloud(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { continuation.resume(it) }
    addOnFailureListener { continuation.resumeWithException(IOException("Google 授权失败，请检查网络、应用登记或重新连接账号")) }
    addOnCanceledListener { continuation.cancel() }
}

@Singleton
class CloudTokens @Inject constructor(
    @ApplicationContext private val context: Context,
    private val vault: CloudAccountVault,
    private val http: CloudHttp,
) {
    private val lock = Mutex()
    internal suspend fun valid(expected: CloudCredentials, force: Boolean = false): CloudCredentials = lock.withLock {
        val current = requireNotNull(vault.load(expected.provider)) { "请重新连接云盘账号" }
        require(
            current.accountId == expected.accountId && current.clientId == expected.clientId &&
                current.rootId == expected.rootId,
        ) { "云盘账号或应用目录已变化，请重新同步" }
        if (!force && current.expiresAt > System.currentTimeMillis() + EXPIRY_MARGIN_MS) return@withLock current
        val updated = if (current.provider == ProgressSyncProvider.GOOGLE_DRIVE) {
            if (force) {
                Identity.getAuthorizationClient(
                    context,
                ).clearToken(ClearTokenRequest.builder().setToken(current.accessToken).build()).awaitCloud()
            }
            val request = googleRequest(current.googleEmail)
            val result = Identity.getAuthorizationClient(context).authorize(request).awaitCloud()
            if (result.hasResolution()) throw IOException("Google Drive 需要重新授权，请在设置中连接账号")
            current.copy(
                accessToken = requireNotNull(result.accessToken),
                expiresAt =
                    System.currentTimeMillis() + GOOGLE_TOKEN_MS,
            )
        } else {
            val body = FormBody.Builder().add("grant_type", "refresh_token")
                .add("client_id", current.clientId).add("refresh_token", current.refreshToken).build()
            val response = http.execute(
                Request.Builder().url(tokenEndpoint(current.provider)).post(body).build(),
                setOf(200, 400),
            )
            val json = JSONObject(response.text)
            if (response.code == 400) throw IOException("云盘授权已失效，请在设置中重新连接账号")
            current.copy(
                accessToken = json.getString("access_token"),
                refreshToken = json.optString("refresh_token", current.refreshToken),
                expiresAt = expiry(json),
            )
        }
        vault.refresh(current, updated)
        updated
    }
    companion object {
        const val GOOGLE_SCOPE = "https://www.googleapis.com/auth/drive.appdata"
        private const val EXPIRY_MARGIN_MS = 60_000L
        private const val GOOGLE_TOKEN_MS = 3_000_000L
        internal fun googleRequest(email: String = ""): AuthorizationRequest = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(GOOGLE_SCOPE))).apply {
                if (email.isNotBlank()) setAccount(Account(email, "com.google"))
            }.build()
        internal fun tokenEndpoint(provider: ProgressSyncProvider): String = when (provider) {
            ProgressSyncProvider.ONEDRIVE -> "https://login.microsoftonline.com/common/oauth2/v2.0/token"
            ProgressSyncProvider.DROPBOX -> "https://api.dropboxapi.com/oauth2/token"
            else -> error("此云盘不使用网页 Token 交换")
        }
        internal fun expiry(json: JSONObject): Long {
            val seconds = json.getLong("expires_in")
            require(seconds in 1..MAX_EXPIRY_SECONDS) { "云盘令牌有效期无效" }
            return System.currentTimeMillis() + seconds * 1000
        }
        private const val MAX_EXPIRY_SECONDS = 31_536_000L
    }
}
