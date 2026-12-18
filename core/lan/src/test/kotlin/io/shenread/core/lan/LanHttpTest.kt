package io.shenread.core.lan

import com.google.common.truth.Truth.assertThat
import io.shenread.core.contracts.repository.LanErrorCode
import io.shenread.core.contracts.repository.LanEventBatch
import io.shenread.core.contracts.repository.LanEventChange
import io.shenread.core.contracts.repository.LanEventsRepository
import io.shenread.core.contracts.repository.LanFailure
import io.shenread.core.contracts.repository.WebBook
import io.shenread.core.contracts.repository.WebChapter
import io.shenread.core.contracts.repository.WebHandoff
import io.shenread.core.contracts.repository.WebReadingRepository
import io.shenread.core.model.book.ReadingLocator
import io.shenread.protocol.lan.v1.Capabilities
import io.shenread.protocol.lan.v1.ErrorResponse
import io.shenread.protocol.lan.v1.EventBatch
import io.shenread.protocol.lan.v1.EventSubscription
import io.shenread.protocol.lan.v1.LibraryBookPage
import io.shenread.protocol.lan.v1.LibrarySession
import io.shenread.protocol.lan.v1.PairingRequest
import io.shenread.protocol.lan.v1.PairingResult
import io.shenread.protocol.lan.v1.PairingTicket
import io.shenread.protocol.lan.v1.RestoreRequest
import io.shenread.protocol.lan.v1.RestoreResponse
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LanHttpTest {
    private class Memory : LanStateStorage {
        var saved: LanIdentity? = null
        override fun read() = saved
        override fun write(value: LanIdentity) {
            saved = value
        }
    }
    private class Cookies : CookieJar {
        var saved: List<Cookie> = emptyList()
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            saved = saved.filterNot { old -> cookies.any { it.name == old.name } } + cookies
        }
        override fun loadForRequest(url: HttpUrl) = saved.filter {
            it.matches(url) &&
                it.expiresAt > System.currentTimeMillis()
        }
    }
    private val library = object : WebReadingRepository {
        override suspend fun books() = listOf(WebBook("id", "私人图书", "作者", "loc_book"))
        override suspend fun read(id: String, chapter: Int?, offset: Long?): WebChapter =
            throw LanFailure(LanErrorCode.VERSION_MISMATCH, "正文版本已变化，请重新打开图书")
        override suspend fun handoff(id: String, request: WebHandoff): ReadingLocator = error("not used")
    }

    @Test fun httpPairingSetsUsableCookieAndEnforcesRevocationAndOrigin() = withServer { fixture ->
        val (pairing, server, client) = fixture
        val base = "http://${pairing.snapshot().hostname}:${server.port}"
        fun get(path: String, origin: String? = null): Pair<Int, ByteArray> {
            val request = Request.Builder().url(base + path)
            origin?.let { request.header("Origin", it) }
            return client.newCall(request.build()).execute().use { it.code to it.body.bytes() }
        }
        assertThat(get("/api/v1/library/books").first).isEqualTo(401)
        assertThat(get("/api/v1/capabilities").first).isEqualTo(401)
        val ticket = pairing.request(pairing.openPairing(), "电脑")
        pairing.decide(ticket.id, true)
        client.newCall(
            Request.Builder().url("$base/api/v1/pairing/result").header("Origin", base)
                .post(ticketBody(ticket)).build(),
        ).execute().use {
            assertThat(it.code).isEqualTo(200)
            assertThat(PairingResult.parseFrom(it.body.bytes()).status).isEqualTo("approved")
            val header = requireNotNull(it.header("Set-Cookie"))
            assertThat(header).contains("HttpOnly")
            assertThat(header).doesNotContain("Secure")
            assertThat(header).contains("SameSite=Strict")
        }
        // Use the cookie jar instead of forging a Cookie header: Secure cookies fail on this HTTP .local origin.
        assertThat(
            LibraryBookPage.parseFrom(get("/api/v1/library/books").second).itemsList.single().name,
        ).isEqualTo("私人图书")
        val firstPage = LibraryBookPage.parseFrom(get("/api/v1/library/books").second)
        assertThat(firstPage.snapshotVersion).isNotEmpty()
        val unchangedPage = LibraryBookPage.parseFrom(
            get("/api/v1/library/books?version=${firstPage.snapshotVersion}").second,
        )
        assertThat(unchangedPage.unchanged).isTrue()
        assertThat(unchangedPage.itemsCount).isEqualTo(0)
        val capabilities = get("/api/v1/capabilities")
        assertThat(capabilities.first).isEqualTo(200)
        val decodedCapabilities = Capabilities.parseFrom(capabilities.second)
        assertThat(decodedCapabilities.transport).isEqualTo("http-pairing")
        assertThat(decodedCapabilities.limits.transferBytes).isEqualTo(2147483648L)
        val obsolete = get("/api/v1/library/read?id=obsolete")
        assertThat(obsolete.first).isEqualTo(409)
        assertThat(ErrorResponse.parseFrom(obsolete.second).code).isEqualTo("VERSION_MISMATCH")
        assertThat(get("/api/v1/library/books", "http://evil.example").first).isEqualTo(403)
        pairing.rename("书房手机")
        client.newCall(Request.Builder().url("$base/api/v1/library/session").build()).execute().use {
            assertThat(LibrarySession.parseFrom(it.body.bytes()).host).isEqualTo("书房手机")
        }
        pairing.revoke(ticket.id)
        assertThat(get("/api/v1/library/books").first).isEqualTo(401)
    }

    @Test fun pairingRequestUsesProtobufAndReturnsTicket() = withServer { fixture ->
        val (pairing, server, client) = fixture
        val base = "http://${pairing.snapshot().hostname}:${server.port}"
        val request = PairingRequest.newBuilder().setCode(pairing.openPairing()).setName("电脑").build()
        client.newCall(
            Request.Builder().url("$base/api/v1/pairing/request").header("Origin", base)
                .post(request.toByteArray().toRequestBody(PROTOBUF)).build(),
        ).execute().use {
            assertThat(it.code).isEqualTo(200)
            assertThat(it.header("Content-Type")).contains("application/x-protobuf")
            val ticket = PairingTicket.parseFrom(it.body.bytes())
            assertThat(ticket.id).isNotEmpty()
            assertThat(ticket.proof).isNotEmpty()
        }
    }

    @Test fun eventWebSocketDeliversProtobufWithSubscriptionCursor() {
        val pairing = LanPairing(Memory())
        val ticket = pairing.request(pairing.openPairing(), "电脑")
        pairing.decide(ticket.id, true)
        val token = requireNotNull(pairing.result(ticket.id, ticket.proof).token)
        val received = CountDownLatch(1)
        var batch: EventBatch? = null
        val events = object : LanEventsRepository {
            override fun activate() = Unit
            override fun deactivate() = Unit
            override suspend fun poll(
                cursor: String?,
                topics: Set<String>,
                bookId: String?,
                waitMillis: Long,
            ): LanEventBatch {
                if (cursor == "old") return LanEventBatch("next", false, listOf(LanEventChange("books")))
                kotlinx.coroutines.awaitCancellation()
            }
        }
        val port = ServerSocket(0).use { it.localPort }
        val server = LanHttpServer(pairing, library, { null }, setOf("127.0.0.1"), port = port, events = events)
        val client = OkHttpClient()
        try {
            server.start()
            val origin = "http://127.0.0.1:$port"
            val request = Request.Builder().url("$origin/api/v1/events/ws").header("Origin", origin)
                .header("Cookie", "${LanHttpServer.COOKIE}=$token").build()
            val socket = client.newWebSocket(
                request,
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        val subscription = EventSubscription.newBuilder().setCursor("old").addTopics("books").build()
                        webSocket.send(subscription.toByteArray().toByteString())
                    }
                    override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
                        batch = EventBatch.parseFrom(bytes.toByteArray())
                        received.countDown()
                    }
                },
            )
            assertThat(received.await(10, TimeUnit.SECONDS)).isTrue()
            assertThat(batch?.cursor).isEqualTo("next")
            assertThat(batch?.changesList?.single()?.topic).isEqualTo("books")
            socket.cancel()
        } finally {
            server.stop()
            close(client)
        }
    }

    @Test fun rejectsCrossSiteWriteWrongSchemeInvalidHostOversizedBodyAndAssetTraversal() = withServer { fixture ->
        val (pairing, server, client) = fixture
        val base = "http://${pairing.snapshot().hostname}:${server.port}"
        fun post(body: String, origin: String?): Int {
            val builder = Request.Builder().url("$base/api/v1/pairing/request").post(body.toRequestBody(JSON))
            origin?.let { builder.header("Origin", it) }
            return client.newCall(builder.build()).execute().use { it.code }
        }
        assertThat(post("{}", null)).isEqualTo(403)
        assertThat(post("{}", "http://evil.example")).isEqualTo(403)
        assertThat(post("{}", base.replace("http://", "https://"))).isEqualTo(403)
        assertThat(post("x".repeat(20 * 1024), base)).isEqualTo(400)
        client.newCall(Request.Builder().url("$base/api/v1/info").header("Host", "evil.example").build())
            .execute().use { assertThat(it.code).isEqualTo(403) }
        client.newCall(Request.Builder().url("$base/assets/../private.key").build()).execute()
            .use { assertThat(it.code).isEqualTo(404) }
        client.newCall(Request.Builder().url("$base/").build()).execute()
            .use { assertThat(it.body.string()).contains("fixture") }
    }

    @Test fun savedHttpCookieSurvivesRecreatedServerAndClient() {
        val memory = Memory()
        val pairing = LanPairing(memory)
        val port = ServerSocket(0).use { it.localPort }
        val cookies = Cookies()
        val first = server(pairing, port)
        val client = client(cookies)
        val base = "http://${pairing.snapshot().hostname}:$port"
        try {
            first.start()
            val ticket = pairing.request(pairing.openPairing(), "电脑")
            pairing.decide(ticket.id, true)
            client.newCall(
                Request.Builder().url("$base/api/v1/pairing/result").header("Origin", base)
                    .post(ticketBody(ticket)).build(),
            ).execute().use {
                assertThat(it.code).isEqualTo(200)
            }
        } finally {
            first.stop()
            close(client)
        }
        val second = server(LanPairing(memory), port)
        val reopened = client(cookies)
        try {
            second.start()
            reopened.newCall(
                Request.Builder().url("$base/api/v1/auth/restore").header("Origin", base)
                    .post(RestoreRequest.getDefaultInstance().toByteArray().toRequestBody(PROTOBUF)).build(),
            ).execute().use {
                assertThat(it.code).isEqualTo(200)
                assertThat(RestoreResponse.parseFrom(it.body.bytes()).restored).isTrue()
            }
            reopened.newCall(Request.Builder().url("$base/api/v1/library/session").build()).execute().use {
                assertThat(it.code).isEqualTo(200)
                assertThat(LibrarySession.parseFrom(it.body.bytes()).device).isEqualTo("电脑")
            }
        } finally {
            second.stop()
            close(reopened)
        }
    }

    private data class Fixture(val pairing: LanPairing, val server: LanHttpServer, val client: OkHttpClient)
    private fun ticketBody(ticket: LanPairingTicket) = PairingTicket.newBuilder()
        .setId(ticket.id).setProof(ticket.proof).build().toByteArray().toRequestBody(PROTOBUF)
    private fun withServer(action: (Fixture) -> Unit) {
        val pairing = LanPairing(Memory())
        val server = server(pairing, ServerSocket(0).use { it.localPort })
        val client = client(Cookies())
        try {
            server.start()
            action(Fixture(pairing, server, client))
        } finally {
            server.stop()
            close(client)
        }
    }
    private fun server(pairing: LanPairing, port: Int) = LanHttpServer(
        pairing,
        library,
        { if (it == "index.html") "fixture".toByteArray() else null },
        setOf("127.0.0.1"),
        port = port,
    )
    private fun client(cookies: Cookies) = OkHttpClient.Builder().cookieJar(cookies)
        .dns(Dns { listOf(InetAddress.getByName("127.0.0.1")) }).build()
    private fun close(client: OkHttpClient) {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }
    private companion object {
        val JSON = "application/json".toMediaType()
        val PROTOBUF = "application/x-protobuf".toMediaType()
    }
}
