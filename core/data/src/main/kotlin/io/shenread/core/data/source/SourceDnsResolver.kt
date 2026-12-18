package io.shenread.core.data.source

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.IDN
import java.net.InetAddress
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.util.Base64
import java.util.concurrent.TimeUnit

private const val IPV4_BYTES = 4
private const val IPV6_BYTES = 16
private const val IPV6_LOCAL_PREFIX = 0xfc
private const val IPV6_LOCAL_MASK = 0xfe
private const val DNS_HEADER_BYTES = 12
private const val DNS_ID = 0x5352
private const val DNS_MAX_BYTES = 65_535
private const val DNS_MAX_RECORDS = 128
private const val DNS_MAX_LABEL_BYTES = 63
private const val DNS_MAX_DOMAIN_BYTES = 253
private const val DNS_RESPONSE_FLAG = 0x8000
private const val DNS_TRUNCATED_FLAG = 0x0200
private const val DNS_RESPONSE_CODE_MASK = 0x0f
private const val DNS_POINTER_FLAG = 0xc0
private const val DNS_CLASS_IN = 1
private const val DNS_TYPE_A = 1
private const val DNS_TYPE_CNAME = 5
private const val DNS_TYPE_AAAA = 28

data class SourceDnsAnswer(val domain: String, val provider: String, val addresses: List<String>, val ttlSeconds: Long)

/** Public addresses only. Local sources continue to use the system resolver. */
internal fun publicDnsAddress(bytes: ByteArray): Boolean {
    val address = InetAddress.getByAddress(bytes)
    return !address.isAnyLocalAddress && !address.isLoopbackAddress && !address.isLinkLocalAddress &&
        !address.isSiteLocalAddress && !address.isMulticastAddress &&
        !(bytes.size == IPV6_BYTES && (bytes[0].toInt() and IPV6_LOCAL_MASK) == IPV6_LOCAL_PREFIX)
}

internal fun dnsDomain(value: String): String = IDN.toASCII(value.trim().trimEnd('.')).lowercase().also {
    require(
        it.length in 1..DNS_MAX_DOMAIN_BYTES && it.split('.').all { label ->
            label.length in 1..DNS_MAX_LABEL_BYTES && label.matches(Regex("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?"))
        },
    ) { "域名无效" }
}

/** Minimal bounded DNS wire codec. No platform DNS is used to interpret response addresses. */
internal object SourceDnsWire {
    fun query(domain: String, type: Int = DNS_TYPE_A): ByteArray {
        val output = ByteArrayOutputStream()
        output.write(byteArrayOf((DNS_ID shr Byte.SIZE_BITS).toByte(), DNS_ID.toByte(), 1, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        dnsDomain(domain).split('.').forEach { label ->
            output.write(label.length)
            output.write(label.toByteArray(Charsets.US_ASCII))
        }
        output.write(byteArrayOf(0, 0, type.toByte(), 0, 1))
        return output.toByteArray()
    }

    fun answer(domain: String, provider: String, data: ByteArray): SourceDnsAnswer {
        require(data.size in DNS_HEADER_BYTES..DNS_MAX_BYTES) { "备用解析返回无效数据" }
        val input = ByteBuffer.wrap(data)
        fun word(): Int {
            require(input.remaining() >= 2)
            return input.short.toUShort().toInt()
        }
        require(word() == DNS_ID) { "备用解析响应不匹配" }
        val flags = word()
        require(
            flags and DNS_RESPONSE_FLAG != 0 && flags and DNS_TRUNCATED_FLAG == 0 &&
                flags and DNS_RESPONSE_CODE_MASK == 0,
        ) { "备用解析无有效记录" }
        val questions = word()
        val answers = word()
        word()
        word()
        require(questions == 1 && answers <= DNS_MAX_RECORDS)
        fun skipName() {
            repeat(DNS_MAX_RECORDS) {
                require(input.hasRemaining())
                val size = input.get().toUByte().toInt()
                if (size == 0) return
                if (size and DNS_POINTER_FLAG == DNS_POINTER_FLAG) {
                    require(input.hasRemaining())
                    val pointer = ((size and DNS_MAX_LABEL_BYTES) shl Byte.SIZE_BITS) or input.get().toUByte().toInt()
                    require(pointer < data.size)
                    return
                }
                require(size in 1..DNS_MAX_LABEL_BYTES && input.remaining() >= size)
                input.position(input.position() + size)
            }
            error("备用解析域名过长")
        }
        skipName()
        require(word() in listOf(DNS_TYPE_A, DNS_TYPE_AAAA) && word() == DNS_CLASS_IN)
        val addresses = mutableListOf<String>()
        var ttl = 3600L
        repeat(answers) {
            skipName()
            val type = word()
            val cls = word()
            require(input.remaining() >= Int.SIZE_BYTES)
            val seconds = input.int.toUInt().toLong()
            val size = word()
            require(size <= input.remaining())
            val bytes = ByteArray(size)
            input.get(bytes)
            if (cls == DNS_CLASS_IN &&
                type in listOf(DNS_TYPE_A, DNS_TYPE_CNAME, DNS_TYPE_AAAA)
            ) {
                ttl = minOf(ttl, seconds)
            }
            val isAddress = (type == DNS_TYPE_A && size == IPV4_BYTES) || (type == DNS_TYPE_AAAA && size == IPV6_BYTES)
            if (cls == DNS_CLASS_IN && isAddress && publicDnsAddress(bytes)) {
                addresses += InetAddress.getByAddress(bytes).hostAddress!!
            }
        }
        if (addresses.isEmpty()) throw UnknownHostException("备用解析未找到可用公网地址（空记录或回环/空地址）")
        return SourceDnsAnswer(dnsDomain(domain), provider, addresses.distinct(), ttl)
    }
}

/** Strict HTTPS, pinned bootstrap only for the resolver's own hostname; no redirects. */
internal class SourceDnsResolver {
    private data class Provider(val host: String, val bootstrap: String)
    private val providers = listOf(Provider("doh.pub", "1.12.12.12"), Provider("dns.alidns.com", "223.5.5.5"))
    private val clients = providers.associate { provider ->
        provider.host to OkHttpClient.Builder().connectTimeout(2, TimeUnit.SECONDS).readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(3, TimeUnit.SECONDS).followRedirects(false)
            .dns { hostname ->
                if (hostname ==
                    provider.host
                ) {
                    listOf(InetAddress.getByName(provider.bootstrap))
                } else {
                    Dns.SYSTEM.lookup(hostname)
                }
            }.build()
    }

    fun resolve(domain: String, preferred: String? = null): SourceDnsAnswer {
        val normalized = dnsDomain(domain)
        require(normalized.contains('.') && normalized.any { it in 'a'..'z' }) { "仅支持公网域名的备用解析" }
        val failures = mutableListOf<String>()
        val causes = mutableListOf<Exception>()
        for (provider in providers.sortedByDescending { it.host == preferred }) {
            try {
                resolveProvider(normalized, provider)?.let { return it }
                failures += "${provider.host} 无可用公网地址"
            } catch (error: IOException) {
                failures += "${provider.host} 连接失败"
                causes += error
            } catch (error: IllegalArgumentException) {
                failures += "${provider.host} 返回无效数据"
                causes += error
            } catch (error: IllegalStateException) {
                failures += "${provider.host} 响应失败"
                causes += error
            }
        }
        throw UnknownHostException("备用解析失败：${failures.joinToString("；")}。请切换网络重试或检查书源域名")
            .apply { causes.forEach(::addSuppressed) }
    }

    private fun resolveProvider(domain: String, provider: Provider): SourceDnsAnswer? {
        // IPv4 first; IPv6 is useful on networks without an A record.
        for (type in listOf(DNS_TYPE_A, DNS_TYPE_AAAA)) {
            val wire = Base64.getUrlEncoder().withoutPadding().encodeToString(SourceDnsWire.query(domain, type))
            val request = Request.Builder().url("https://${provider.host}/dns-query?dns=$wire")
                .header("Accept", "application/dns-message").build()
            val bytes = clients.getValue(provider.host).newCall(request).execute().use { response ->
                check(response.isSuccessful) { "HTTP ${response.code}" }
                response.body.byteStream().use(::readWireResponse)
            }
            try {
                return SourceDnsWire.answer(domain, provider.host, bytes)
            } catch (_: UnknownHostException) {
                // An empty A response still permits an AAAA lookup on this resolver.
            }
        }
        return null
    }

    private fun readWireResponse(input: InputStream): ByteArray {
        val limit = DNS_MAX_BYTES + 1
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (output.size() < limit) {
            val count = input.read(buffer, 0, minOf(buffer.size, limit - output.size()))
            if (count < 0) break
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}
