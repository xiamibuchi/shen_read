package io.shenread.core.data.source

import io.shenread.core.contracts.source.RemoteSourceFetcher
import io.shenread.engine.url.RequestSpec
import javax.inject.Inject
import javax.inject.Singleton

internal const val SOURCE_DOWNLOAD_LIMIT_MIB = 10
internal const val SOURCE_DOWNLOAD_LIMIT_BYTES = SOURCE_DOWNLOAD_LIMIT_MIB * 1024 * 1024

/**
 * 下载远程书源文件。
 *
 * 书源分享站返回的就是一段 JSON，直接取 body 即可；
 * 加 UA 是因为部分站点对空 UA 会返回 403。
 */
@Singleton
class OkHttpRemoteSourceFetcher @Inject constructor(private val host: OkHttpHostServices) : RemoteSourceFetcher {

    override suspend fun fetch(url: String): String? {
        val result = runCatching {
            host.fetchBounded(
                RequestSpec(url = url, headers = mapOf("User-Agent" to UA)),
                SOURCE_DOWNLOAD_LIMIT_BYTES.toLong(),
            )
        }.getOrElse { error ->
            if (error is kotlinx.coroutines.CancellationException) throw error
            if (error is SourceResponseTooLargeException) throw error
            null
        } ?: run {
            return null
        }

        if (result.error != null || result.statusCode !in SUCCESS_RANGE) return null
        return result.body?.takeIf { it.isNotBlank() }
    }

    private companion object {
        val SUCCESS_RANGE = 200..299
        const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"
    }
}

internal class SourceResponseTooLargeException :
    IllegalArgumentException("书源文件超过 $SOURCE_DOWNLOAD_LIMIT_MIB MiB，请拆分后重试")
