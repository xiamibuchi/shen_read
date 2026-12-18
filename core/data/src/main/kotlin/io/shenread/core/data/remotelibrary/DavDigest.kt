@file:Suppress("MagicNumber") // WebDAV status codes, binary signatures and bounded transport/crypto sizes.

package io.shenread.core.data.remotelibrary

import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.security.MessageDigest
import java.util.UUID

/** NAS servers commonly challenge with Digest. Credentials stay on the configured authority. */
internal class DavDigest(private val username: String, private val password: String) : Authenticator {
    @Suppress("CyclomaticComplexMethod") // Digest algorithm and challenge variants share one authorization calculation.
    override fun authenticate(route: Route?, response: Response): Request? {
        if (generateSequence(response) { it.priorResponse }.count() > 2) return null
        val challenge = response.headers("WWW-Authenticate").firstOrNull { it.startsWith("Digest ", true) }
            ?: return if (response.request.header("Authorization") == null) {
                response.request.newBuilder().header("Authorization", Credentials.basic(username, password)).build()
            } else {
                null
            }
        val params = Regex("""([a-zA-Z]+)\s*=\s*(?:"([^"]*)"|([^,\s]+))""")
            .findAll(challenge.substringAfter(' ')).associate {
                it.groupValues[1].lowercase() to
                    (it.groups[2]?.value ?: it.groupValues[3])
            }
        val realm = params["realm"] ?: return null
        val nonce = params["nonce"] ?: return null
        val algorithm = params["algorithm"] ?: "MD5"
        val digest = when (algorithm.uppercase().removeSuffix("-SESS")) {
            "MD5" -> "MD5"
            "SHA-256" -> "SHA-256"
            else -> return null
        }
        val qop = params["qop"]?.split(',')?.map { it.trim() }?.let { if ("auth" in it) "auth" else return null }
        val cnonce = UUID.randomUUID().toString().replace("-", "")
        val uri = response.request.url.encodedPath + (response.request.url.encodedQuery?.let { "?$it" } ?: "")
        fun hash(value: String) = MessageDigest.getInstance(digest).digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        var a1 = hash("$username:$realm:$password")
        if (algorithm.endsWith("-sess", true)) a1 = hash("$a1:$nonce:$cnonce")
        val a2 = hash("${response.request.method}:$uri")
        val answer = hash(if (qop == null) "$a1:$nonce:$a2" else "$a1:$nonce:00000001:$cnonce:$qop:$a2")
        fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        val fields = mutableListOf(
            "username=${quoted(username)}",
            "realm=${quoted(realm)}",
            "nonce=${quoted(nonce)}",
            "uri=${quoted(uri)}",
            "response=${quoted(answer)}",
            "algorithm=$algorithm",
        )
        params["opaque"]?.let { fields += "opaque=${quoted(it)}" }
        if (qop != null) {
            fields += listOf("qop=auth", "nc=00000001", "cnonce=${quoted(cnonce)}")
        } else if (algorithm.endsWith("-sess", true)) {
            fields += "cnonce=${quoted(cnonce)}"
        }
        return response.request.newBuilder().header("Authorization", "Digest " + fields.joinToString(", ")).build()
    }
}
