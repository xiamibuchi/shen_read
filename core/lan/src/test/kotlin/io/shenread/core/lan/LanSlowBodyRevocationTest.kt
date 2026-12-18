@file:Suppress("MagicNumber")

package io.shenread.core.lan

import com.google.common.truth.Truth.assertThat
import io.shenread.core.contracts.repository.LanManagedBook
import io.shenread.core.contracts.repository.LanManagementRepository
import io.shenread.core.contracts.repository.WebBook
import io.shenread.core.contracts.repository.WebChapter
import io.shenread.core.contracts.repository.WebHandoff
import io.shenread.core.contracts.repository.WebReadingRepository
import io.shenread.core.model.book.ReadingLocator
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Test
import java.lang.reflect.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

/** Send headers and a partial JSON body, withdraw access, then finish the same HTTP request. */
class LanSlowBodyRevocationTest {
    private class Storage : LanStateStorage {
        var identity: LanIdentity? = null
        override fun read() = identity
        override fun write(value: LanIdentity) {
            identity = value
        }
    }
    private val library = object : WebReadingRepository {
        override suspend fun books(): List<WebBook> = emptyList()
        override suspend fun read(id: String, chapter: Int?, offset: Long?): WebChapter = error("unused")
        override suspend fun handoff(id: String, request: WebHandoff): ReadingLocator = error("unused")
    }

    @Test fun revokingDuringBodyUploadCannotEditBooks() = verifySlowBody(revoke = true)

    @Test fun disconnectingDuringBodyUploadCannotEditBooks() = verifySlowBody(revoke = false)

    // This fixture distinguishes carriage returns and line feeds explicitly.
    @Suppress("StringShouldBeRawString")
    private fun verifySlowBody(revoke: Boolean) = runBlocking {
        val writes = AtomicInteger()
        val manager = Proxy.newProxyInstance(
            LanManagementRepository::class.java.classLoader,
            arrayOf(LanManagementRepository::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "updateBook" -> {
                    writes.incrementAndGet()
                    LanManagedBook("book", "changed", "", "source", 0, "next", true)
                }

                else -> Unit
            }
        } as LanManagementRepository
        val pairing = LanPairing(Storage())
        val ticket = pairing.request(pairing.openPairing(), "电脑")
        pairing.decide(ticket.id, true)
        val token = requireNotNull(pairing.result(ticket.id, ticket.proof).token)
        val port = ServerSocket(0).use { it.localPort }
        val server = LanHttpServer(pairing, library, { null }, setOf("127.0.0.1"), port = port, management = manager)
        val body = io.shenread.protocol.lan.v1.UpdateLibraryBookRequest.newBuilder()
            .setId("book").setVersion("old").setName("changed").build().toByteArray()
        val client = OkHttpClient()
        try {
            server.start()
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 2000
                val output = socket.getOutputStream()
                output.write(
                    (
                        "POST /api/v1/library/book/update HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n" +
                            "Origin: http://127.0.0.1:$port\r\nCookie: ${LanHttpServer.COOKIE}=$token\r\n" +
                            "Content-Type: application/x-protobuf\r\nContent-Length: ${body.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(),
                )
                output.write(body, 0, 1)
                output.flush()
                withTimeout(3000) { while (pairing.activeRequestCount(ticket.id) == 0) delay(10) }
                if (revoke) pairing.revoke(ticket.id) else pairing.disconnect(ticket.id)
                runCatching {
                    output.write(body, 1, body.size - 1)
                    output.flush()
                }
                runCatching { socket.getInputStream().readBytes() }
                withTimeout(3000) { while (pairing.activeRequestCount(ticket.id) != 0) delay(10) }
                assertThat(writes.get()).isEqualTo(0)
            }
            // A fresh paired request proves this fixture really reaches the production write route.
            val fresh = pairing.request(pairing.openPairing(), "新电脑")
            pairing.decide(fresh.id, true)
            val credential = requireNotNull(pairing.result(fresh.id, fresh.proof).token)
            client.newCall(
                Request.Builder().url("http://127.0.0.1:$port/api/v1/library/book/update")
                    .header("Origin", "http://127.0.0.1:$port")
                    .header("Cookie", "${LanHttpServer.COOKIE}=$credential")
                    .post(body.toRequestBody("application/x-protobuf".toMediaType())).build(),
            ).execute().use {
                assertThat(it.code).isEqualTo(200)
            }
            assertThat(writes.get()).isEqualTo(1)
        } finally {
            server.stop()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }
}
