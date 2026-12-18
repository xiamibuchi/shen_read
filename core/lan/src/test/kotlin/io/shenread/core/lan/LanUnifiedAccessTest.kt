@file:Suppress("MagicNumber")

package io.shenread.core.lan

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.google.protobuf.MessageLite
import io.shenread.core.contracts.repository.LanGroup
import io.shenread.core.contracts.repository.LanManagedBook
import io.shenread.core.contracts.repository.LanManagementRepository
import io.shenread.core.contracts.repository.LanSourceDetail
import io.shenread.core.contracts.repository.LanSourceItem
import io.shenread.core.contracts.repository.LanSourcePage
import io.shenread.core.contracts.repository.WebBook
import io.shenread.core.contracts.repository.WebChapter
import io.shenread.core.contracts.repository.WebHandoff
import io.shenread.core.contracts.repository.WebReadingRepository
import io.shenread.core.model.book.ReadingLocator
import io.shenread.protocol.lan.v1.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Test
import java.lang.reflect.Proxy
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.UUID

/** Pairing is the only business capability; request origin, device identity and revocation still apply. */
class LanUnifiedAccessTest {
    private class Storage(var saved: LanIdentity? = null) : LanStateStorage {
        override fun read() = saved
        override fun write(value: LanIdentity) {
            saved = value
        }
    }
    private val library = object : WebReadingRepository {
        override suspend fun books() = emptyList<WebBook>()
        override suspend fun read(id: String, chapter: Int?, offset: Long?): WebChapter = error("unused")
        override suspend fun handoff(id: String, request: WebHandoff): ReadingLocator = error("unused")
    }

    @Test fun defaultApprovedPairingCanManageShelfSourcesAndEveryDeviceWithoutPermissionSelection() {
        val manager = Proxy.newProxyInstance(
            LanManagementRepository::class.java.classLoader,
            arrayOf(LanManagementRepository::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "groups" -> listOf(LanGroup(1, "测试分组"))
                "createGroup" -> LanGroup(2, "新分组")
                "updateBook" -> LanManagedBook("book", "已更新", "", "source", 0, "v2", true)
                "sources" -> LanSourcePage(listOf(LanSourceItem("source", "书源", "", true, "v1")), 1, 0, 30)
                "sourceDetail" -> LanSourceDetail("source", "{}", "v1")
                "exportSources" -> "[]"
                else -> Unit
            }
        } as LanManagementRepository
        val pairing = LanPairing(Storage())
        val port = ServerSocket(0).use { it.localPort }
        val server = LanHttpServer(pairing, library, { null }, setOf("127.0.0.1"), port, management = manager)
        val client = OkHttpClient()
        val origin = "http://127.0.0.1:$port"
        var token: String? = null
        fun request(path: String, body: MessageLite? = null): Pair<Int, ByteArray> {
            val builder = Request.Builder().url(origin + path).header("Origin", origin)
            token?.let { builder.header("Cookie", "${LanHttpServer.COOKIE}=$it") }
            body?.let { builder.post(it.toByteArray().toRequestBody("application/x-protobuf".toMediaType())) }
            return client.newCall(builder.build()).execute().use { it.code to it.body.bytes() }
        }
        try {
            server.start()
            assertThat(request("/api/v1/sources").first).isEqualTo(401)
            val group = CreateLibraryGroupRequest.newBuilder().setName("新分组").build()
            assertThat(request("/api/v1/library/groups/create", group).first).isEqualTo(401)
            val ticket = pairing.request(pairing.openPairing(), "电脑")
            pairing.decide(ticket.id, true)
            token = requireNotNull(pairing.result(ticket.id, ticket.proof).token)
            val other = pairing.request(pairing.openPairing(), "第二台电脑")
            pairing.decide(other.id, true)
            assertThat(request("/api/v1/library/groups/create", group).first).isEqualTo(200)
            val bookUpdate = UpdateLibraryBookRequest.newBuilder().setId("book").setVersion("v1").setName("新书名").build()
            assertThat(request("/api/v1/library/book/update", bookUpdate).first).isEqualTo(200)
            assertThat(request("/api/v1/sources").first).isEqualTo(200)
            assertThat(request("/api/v1/sources/detail?url=source").first).isEqualTo(200)
            assertThat(request("/api/v1/sources/export", SourceExportRequest.getDefaultInstance()).first).isEqualTo(200)
            assertThat(
                DeviceList.parseFrom(request("/api/v1/devices").second).itemsList.map {
                    it.name
                },
            ).contains("第二台电脑")
            val rename = DeviceRenameRequest.newBuilder().setId(other.id).setName("另一台电脑").build()
            assertThat(request("/api/v1/devices/rename", rename).first).isEqualTo(200)
            assertThat(
                request("/api/v1/devices/disconnect", DeviceIdRequest.newBuilder().setId(other.id).build()).first,
            ).isEqualTo(200)
            assertThat(LibrarySession.parseFrom(request("/api/v1/library/session").second).id).isEqualTo(ticket.id)
            assertThat(Capabilities.parseFrom(request("/api/v1/capabilities").second).protocol).isEqualTo(1)
            assertThat(
                request("/api/v1/devices/revoke-all", ConfirmRequest.newBuilder().setConfirm(true).build()).first,
            ).isEqualTo(200)
            assertThat(request("/api/v1/sources").first).isEqualTo(401)
        } finally {
            server.stop()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun anExistingReadOnlyPairingKeepsItsCredentialAndIdentityWithoutRePairing() {
        val token = "b".repeat(64)
        val digest = MessageDigest.getInstance("SHA-256").digest(token.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val peerId = UUID.randomUUID().toString()
        val id = UUID.randomUUID().toString()
        val old = """
            {"id":"$id","name":"书库","peers":[
              {"id":"$peerId","name":"电脑","tokenHash":"$digest","pairedAt":1,"permissions":["READ"]}
            ]}
        """.trimIndent()
        val storage = Storage(Gson().fromJson(old, LanIdentity::class.java))
        val pairing = LanPairing(storage)
        assertThat(pairing.authenticate(token)?.id).isEqualTo(peerId)
        assertThat(pairing.requests()).isEmpty()
        assertThat(pairing.snapshot().id).isEqualTo(id)
        val job = kotlinx.coroutines.Job()
        try {
            assertThat(pairing.authorizeRequest(token, job).id).isEqualTo(peerId)
            pairing.revoke(peerId)
            assertThat(job.isCancelled).isTrue()
            assertThat(pairing.authenticate(token)).isNull()
        } finally {
            job.cancel()
        }
    }
}
