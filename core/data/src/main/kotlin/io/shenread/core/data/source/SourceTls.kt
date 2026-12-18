package io.shenread.core.data.source

import okhttp3.OkHttpClient
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** Legado-compatible TLS for all source requests, including redirects and page subresources. */
internal object SourceTls {
    fun configure(builder: OkHttpClient.Builder) {
        val manager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), SecureRandom()) }
        builder.sslSocketFactory(context.socketFactory, manager).hostnameVerifier { _, _ -> true }
    }
}
