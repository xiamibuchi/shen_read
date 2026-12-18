package io.shenread.core.contracts.source

/**
 * 下载远程书源文件。
 *
 * 领域层依赖此契约，HTTP 实现保留在 core:data。
 */
interface RemoteSourceFetcher {
    /** 返回书源 JSON 文本；失败返回 null。 */
    suspend fun fetch(url: String): String?
}
