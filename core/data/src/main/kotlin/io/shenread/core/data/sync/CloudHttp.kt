// Standard HTTP status codes, bounded wire buffers and transport timeouts.
@file:Suppress("MagicNumber")

package io.shenread.core.data.sync

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class CloudResponse(val code: Int, val text: String, val location: String?)
internal class CloudHttpException(val code: Int) :
    IOException(
        when (code) {
            401 -> "云盘授权已失效，请重新连接账号"
            403 -> "云盘权限不足，请检查应用目录权限后重新连接"
            429 -> "云盘请求过于频繁，将保留进度并稍后重试"
            else -> "云盘请求失败，HTTP $code；本机进度已保留"
        },
    )

/** Dedicated client: no cookies, request logging or redirects carrying Authorization. */
@Singleton
class CloudHttp internal constructor(private val client: OkHttpClient) {
    @Inject constructor() : this(
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .connectTimeout(
                15,
                TimeUnit.SECONDS,
            ).readTimeout(20, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS).build(),
    )
    internal suspend fun execute(
        request: Request,
        accepted: Set<Int> = setOf(200),
        limit: Int = METADATA_LIMIT,
    ): CloudResponse = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(e)
            }

            // A parser/size failure must reach the awaiting coroutine and keep the outbox intact.
            @Suppress("TooGenericExceptionCaught")
            override fun onResponse(call: Call, response: Response) {
                try {
                    val value = response.use {
                        if (it.code !in accepted) throw CloudHttpException(it.code)
                        require(it.body.contentLength() <= limit) { "云盘响应超过允许大小" }
                        val bytes = it.body.byteStream().use { input ->
                            val output = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(4096)
                            while (output.size() <= limit) {
                                val count = input.read(buffer, 0, minOf(buffer.size, limit + 1 - output.size()))
                                if (count < 0) break
                                output.write(buffer, 0, count)
                            }
                            require(output.size() <= limit) { "云盘响应超过允许大小" }
                            output.toByteArray()
                        }
                        CloudResponse(it.code, String(bytes, Charsets.UTF_8), it.header("Location"))
                    }
                    continuation.resume(value)
                } catch (error: Exception) {
                    continuation.resumeWithException(error)
                }
            }
        })
    }
    internal fun request(url: HttpUrl, token: String): Request.Builder = Request.Builder().url(url)
        .header("Authorization", "Bearer $token").header("Cache-Control", "no-cache")
    internal fun json(text: String): RequestBody = text.toRequestBody("application/json; charset=utf-8".toMediaType())
    companion object {
        const val METADATA_LIMIT = 2 * 1024 * 1024
    }
}
