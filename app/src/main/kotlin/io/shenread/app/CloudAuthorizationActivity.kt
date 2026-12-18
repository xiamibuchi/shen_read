package io.shenread.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.auth.api.identity.Identity
import dagger.hilt.android.AndroidEntryPoint
import io.shenread.core.data.sync.CloudAuthorization
import io.shenread.core.model.book.ProgressSyncProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Native consent surfaces and external provider pages; never an embedded login WebView. */
@AndroidEntryPoint
class CloudAuthorizationActivity : ComponentActivity() {
    @Suppress("LateinitUsage")
    @Inject
    lateinit var authorization: CloudAuthorization
    private val googleConsent =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            run {
                val response = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(result.data)
                authorization.completeGoogle(requireNotNull(response.accessToken) { "Google 未返回授权，请重新连接" })
                connected()
            }
        }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(
            TextView(this).apply {
                text = "正在连接云盘，请在官方页面完成授权…"
                val padding = (CONTENT_PADDING_DP * resources.displayMetrics.density).toInt()
                setPadding(padding, padding * 2, padding, padding)
            },
        )
        if (savedInstanceState == null) handle(intent)
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }
    private fun handle(intent: Intent) = run {
        val callback = intent.dataString
        if (intent.action == Intent.ACTION_VIEW && callback != null) {
            authorization.complete(callback)
            connected()
        } else {
            val provider = ProgressSyncProvider.valueOf(requireNotNull(intent.getStringExtra("provider")))
            if (provider == ProgressSyncProvider.GOOGLE_DRIVE) {
                authorizeGoogle()
            } else {
                val redirect =
                    packageName + ":/oauth/" + if (provider == ProgressSyncProvider.ONEDRIVE) "onedrive" else "dropbox"
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(authorization.begin(provider, redirect))))
                finish()
            }
        }
    }
    private fun authorizeGoogle() {
        val request = com.google.android.gms.auth.api.identity.AuthorizationRequest.builder()
            .setRequestedScopes(
                listOf(com.google.android.gms.common.api.Scope("https://www.googleapis.com/auth/drive.appdata")),
            )
            .setPrompt(com.google.android.gms.auth.api.identity.AuthorizationRequest.Prompt.SELECT_ACCOUNT).build()
        Identity.getAuthorizationClient(this).authorize(request).addOnSuccessListener { result ->
            if (result.hasResolution()) {
                googleConsent.launch(
                    IntentSenderRequest.Builder(requireNotNull(result.pendingIntent).intentSender).build(),
                )
            } else {
                run {
                    authorization.completeGoogle(requireNotNull(result.accessToken))
                    connected()
                }
            }
        }.addOnFailureListener { failed("Google 授权失败，请检查 Google Play 服务、OAuth 包名和签名登记后重试") }
    }
    private fun connected() {
        Toast.makeText(this, "云盘已连接，请返回设置启用自动同步", Toast.LENGTH_LONG).show()
        finish()
    }
    private fun failed(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }

    @Suppress("TooGenericExceptionCaught") // Never display authorization codes or raw provider payloads.
    private fun run(action: suspend () -> Unit) {
        lifecycleScope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                failed(
                    if (error is IllegalArgumentException) {
                        error.message ?: "云盘授权失败，请重试"
                    } else {
                        "云盘授权失败，请检查应用配置和网络后重新连接"
                    },
                )
            }
        }
    }
    private companion object {
        const val CONTENT_PADDING_DP = 16
    }
}
