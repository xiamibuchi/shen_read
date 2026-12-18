package io.shenread.core.lan

import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI

/** Only local HTTP service roots are accepted; never forward a pairing token through a redirect. */
object LanEndpoint {
    fun normalize(value: String): String {
        val uri = try {
            URI(value.trim())
        } catch (_: java.net.URISyntaxException) {
            error("设备地址无效，请填写 http://局域网地址:端口")
        }
        require(
            uri.scheme == "http" && uri.host != null && uri.rawUserInfo == null &&
                uri.rawQuery == null && uri.rawFragment == null && uri.rawPath.orEmpty() in setOf("", "/"),
        ) {
            "设备地址必须是 HTTP 局域网服务地址，不能包含账号、路径或参数"
        }
        require(uri.port in 1..MAX_PORT) { "请填写设备显示的完整地址和端口" }
        val host = uri.host.lowercase()
        require(host == "localhost" || host.endsWith(".local") || isPrivateV4(host)) { "只能连接本机或局域网设备" }
        return "http://$host:${uri.port}"
    }

    fun validateResolved(endpoint: String): List<InetAddress> {
        val host = URI(normalize(endpoint)).host
        val addresses = InetAddress.getAllByName(host).toList()
        require(
            addresses.isNotEmpty() && addresses.all {
                it is Inet4Address && isPrivateV4(it.hostAddress.orEmpty())
            },
        ) {
            "设备地址没有解析到可用的局域网 IPv4 地址"
        }
        return addresses
    }

    @Suppress("MagicNumber") // Literal RFC 1918, loopback and RFC 3927 IPv4 ranges are clearer than named octets.
    fun isPrivateV4(value: String): Boolean {
        val parts = value.split('.').takeIf { it.size == 4 }?.map { it.toIntOrNull() ?: return false } ?: return false
        if (parts.any { it !in OCTET_RANGE }) return false
        return parts[0] == 10 || parts[0] == 127 || (parts[0] == 192 && parts[1] == 168) ||
            (parts[0] == 172 && parts[1] in 16..31) || (parts[0] == 169 && parts[1] == 254)
    }

    fun inSubnet(remote: String, local: String, prefix: Int): Boolean {
        if (prefix !in 1..IPV4_BITS || !isPrivateV4(remote) || !isPrivateV4(local)) return false
        fun value(ip: String): Long = ip.split('.').fold(0L) { bits, octet -> (bits shl OCTET_BITS) or octet.toLong() }
        val mask = (IPV4_MASK shl (IPV4_BITS - prefix)) and IPV4_MASK
        return (value(remote) and mask) == (value(local) and mask)
    }

    private const val MAX_PORT = 65535
    private const val IPV4_BITS = 32
    private const val OCTET_BITS = 8
    private const val IPV4_MASK = 0xffffffffL
    private val OCTET_RANGE = 0..255
}
