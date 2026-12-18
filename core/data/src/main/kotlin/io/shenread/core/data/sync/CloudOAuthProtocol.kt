package io.shenread.core.data.sync

import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

internal object CloudOAuthProtocol {
    private const val RANDOM_BYTES = 32
    fun random(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(
        ByteArray(RANDOM_BYTES).also { SecureRandom().nextBytes(it) },
    )
    fun challenge(verifier: String): String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
    fun code(callback: String, redirect: String, expectedState: String): String {
        val uri = URI(callback)
        val expected = URI(redirect)
        require(
            uri.scheme == expected.scheme && uri.rawAuthority == expected.rawAuthority &&
                uri.rawPath == expected.rawPath && uri.rawFragment == null,
        ) { "云盘授权回调地址不匹配，请重新连接" }
        val pairs = uri.rawQuery.orEmpty().split("&").filter { it.isNotEmpty() }.map { pair ->
            val fields = pair.split("=", limit = 2)
            URLDecoder.decode(fields[0], "UTF-8") to URLDecoder.decode(fields.getOrElse(1) { "" }, "UTF-8")
        }
        require(pairs.map { it.first }.distinct().size == pairs.size) { "云盘授权回调参数重复" }
        val params = pairs.toMap()
        require(MessageDigest.isEqual(params["state"].orEmpty().toByteArray(), expectedState.toByteArray())) {
            "云盘授权状态不匹配，请重新连接"
        }
        require("error" !in params) { "云盘授权已取消或被拒绝，请重新连接" }
        return requireNotNull(params["code"]?.takeIf { it.isNotBlank() && it.length <= MAX_CODE }) { "云盘未返回有效授权码" }
    }
    private const val MAX_CODE = 16 * 1024
}
