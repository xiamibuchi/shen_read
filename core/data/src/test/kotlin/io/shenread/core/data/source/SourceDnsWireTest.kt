package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.UnknownHostException

class SourceDnsWireTest {
    private fun response(ip: ByteArray, ttl: Int = 60): ByteArray {
        val query = SourceDnsWire.query("books.example")
        query[2] = 0x81.toByte()
        query[3] = 0x80.toByte()
        query[7] = 1
        return query + byteArrayOf(0xc0.toByte(), 12, 0, 1, 0, 1, 0, 0, 0, ttl.toByte(), 0, 4) + ip
    }

    @Test fun `compressed public answer retains TTL and exact domain`() {
        val answer = SourceDnsWire.answer("Books.Example.", "doh.pub", response(byteArrayOf(8, 8, 8, 8)))
        assertThat(answer.domain).isEqualTo("books.example")
        assertThat(answer.addresses).containsExactly("8.8.8.8")
        assertThat(answer.ttlSeconds).isEqualTo(60)
    }

    @Test fun `null loopback private link local and multicast answers cannot become public candidates`() {
        listOf(
            byteArrayOf(0, 0, 0, 0),
            byteArrayOf(127, 0, 0, 1),
            byteArrayOf(10, 0, 0, 1),
            byteArrayOf(169.toByte(), 254.toByte(), 0, 1),
            byteArrayOf(224.toByte(), 0, 0, 1),
        ).forEach { address ->
            assertThrows(UnknownHostException::class.java) {
                SourceDnsWire.answer("books.example", "doh.pub", response(address))
            }
        }
        assertThat(publicDnsAddress(ByteArray(16).apply { this[15] = 1 })).isFalse()
        assertThat(publicDnsAddress(ByteArray(16).apply { this[0] = 0xfd.toByte() })).isFalse()
    }

    @Test fun `truncated invalid and failed responses are rejected`() {
        val good = response(byteArrayOf(8, 8, 8, 8))
        listOf(
            good.copyOf(10),
            good.copyOf(good.size - 1),
            good.copyOf().apply { this[3] = 0x83.toByte() },
            good.copyOf().apply { this[0] = 0 },
        ).forEach {
            assertThrows(IllegalArgumentException::class.java) { SourceDnsWire.answer("books.example", "doh.pub", it) }
        }
    }
}
