package io.shenread.core.data.source

import android.webkit.CookieManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** Seed this source before the first request; Android's WebView cookie store remains shared. */
suspend fun seedSourceWebViewCookies(tag: String?) = withContext(Dispatchers.Main) {
    if (tag == null) return@withContext
    val manager = CookieManager.getInstance()
    CookieStore.snapshot(tag).forEach { cookie ->
        val accepted = suspendCancellableCoroutine<Boolean> { continuation ->
            val url = "${if (cookie.secure) "https" else "http"}://${cookie.domain}${cookie.path}"
            manager.setCookie(url, cookie.toString()) { success ->
                if (continuation.isActive) continuation.resume(success == true)
            }
        }
        check(accepted) { "无法同步书源登录状态，请重新登录后重试" }
    }
}
