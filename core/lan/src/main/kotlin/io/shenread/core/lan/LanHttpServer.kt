package io.shenread.core.lan

import com.google.protobuf.InvalidProtocolBufferException
import io.ktor.http.ContentType
import io.ktor.http.Cookie
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.shenread.core.contracts.repository.LanEpubResourcesRepository
import io.shenread.core.contracts.repository.LanErrorCode
import io.shenread.core.contracts.repository.LanFailure
import io.shenread.core.contracts.repository.LanManagementRepository
import io.shenread.core.contracts.repository.WebHandoff
import io.shenread.core.contracts.repository.WebReadingRepository
import io.shenread.protocol.lan.v1.Capabilities
import io.shenread.protocol.lan.v1.CapabilityLimits
import io.shenread.protocol.lan.v1.ConfirmRequest
import io.shenread.protocol.lan.v1.DeviceIdRequest
import io.shenread.protocol.lan.v1.DeviceInfo
import io.shenread.protocol.lan.v1.DeviceList
import io.shenread.protocol.lan.v1.DeviceOperationResult
import io.shenread.protocol.lan.v1.DeviceRenameRequest
import io.shenread.protocol.lan.v1.DeviceView
import io.shenread.protocol.lan.v1.ErrorResponse
import io.shenread.protocol.lan.v1.LibraryBookPage
import io.shenread.protocol.lan.v1.LibrarySession
import io.shenread.protocol.lan.v1.PairingRequest
import io.shenread.protocol.lan.v1.PairingResult
import io.shenread.protocol.lan.v1.PairingTicket
import io.shenread.protocol.lan.v1.RestoreResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal class LanHttpServer(
    private val pairing: LanPairing,
    private val library: WebReadingRepository,
    private val asset: (String) -> ByteArray?,
    private val addresses: Set<String>,
    val port: Int = DEFAULT_PORT,
    private val management: LanManagementRepository? = null,
    private val transfers: LanTransferEngine? = null,
    private val acceptReciprocal: (suspend (LanPeer, LanReciprocalGrant) -> LanRemoteDeviceView)? = null,
    private val revokeDevice: (suspend (String) -> Unit)? = null,
    private val disconnectDevice: (suspend (String) -> Unit)? = null,
    private val revokeAllDevices: (suspend () -> Unit)? = null,
    private val searchBook: (suspend (String, String, Int?) -> Map<String, Any?>)? = null,
    private val notes: LanReadingNotesService? = null,
    private val catalog: io.shenread.core.contracts.repository.LanCatalogRepository? = null,
    private val progress: io.shenread.core.contracts.repository.WebProgressRepository? = null,
    private val deviceProgress: io.shenread.core.contracts.repository.LanReadingProgressRepository? = null,
    private val events: io.shenread.core.contracts.repository.LanEventsRepository? = null,
    private val epubResources: LanEpubResourcesRepository? = null,
) {
    private val server = embeddedServer(CIO, configure = {
        connectionGroupSize = 1
        workerGroupSize = 2
        callGroupSize = 2
        addresses.forEach { address ->
            connector {
                host = address
                port = this@LanHttpServer.port
            }
        }
    }) { configureRoutes() }

    fun start() {
        catalog?.activate()
        management?.activateTasks()
        events?.activate()
        server.start(wait = false)
    }
    fun stop() {
        management?.cancelTasks()
        catalog?.cancelAll()
        events?.deactivate()
        server.stop(STOP_GRACE_MS, STOP_TIMEOUT_MS)
    }

    private fun Application.configureRoutes() {
        install(WebSockets) { maxFrameSize = MAX_BODY.toLong() }
        installErrors()
        installGuard()
        routing {
            pairingRoutes()
            capabilitiesRoutes()
            libraryRoutes()
            assetRoutes()
            deviceRoutes()
            management?.let { lanManagementRoutes(pairing, it) }
            transfers?.let { lanTransferRoutes(pairing, it) }
            notes?.let { lanReadingNotesRoutes(pairing, it) }
            catalog?.let { lanCatalogRoutes(pairing, it) }
            progress?.let { lanProgressRoutes(pairing, it) }
            deviceProgress?.let { lanReadingProgressRoutes(pairing, it) }
            events?.let { lanEventsRoutes(pairing, it) }
            epubResources?.let { lanEpubResourcesRoutes(pairing, it) }
        }
    }

    private fun Application.installErrors() {
        install(StatusPages) {
            exception<Exception> { call, error -> call.respondFailure(error) }
        }
    }

    private suspend fun ApplicationCall.respondFailure(error: Exception) {
        if (error is CancellationException) throw error
        if (error is LanAuthorizationException) {
            failure(error.message.orEmpty(), "DEVICE_UNAUTHORIZED", HttpStatusCode.Unauthorized)
            return
        }
        val code = when (error) {
            is LanFailure -> error.code
            is IllegalArgumentException -> LanErrorCode.INVALID_REQUEST
            is IllegalStateException -> LanErrorCode.OPERATION_CONFLICT
            else -> LanErrorCode.INTERNAL_ERROR
        }
        val status = HttpStatusCode.fromValue(code.status)
        val message = if (code != LanErrorCode.INTERNAL_ERROR) {
            error.message.orEmpty().take(MAX_ERROR)
        } else {
            "操作失败，请重试；手机上的原有数据仍保留"
        }
        failure(message, code.name, status)
    }

    private suspend fun ApplicationCall.failure(message: String, code: String, status: HttpStatusCode) {
        proto(ErrorResponse.newBuilder().setError(message).setCode(code).build().toByteArray(), status)
    }

    private suspend fun ApplicationCall.proto(bytes: ByteArray, status: HttpStatusCode = HttpStatusCode.OK) =
        respondBytes(bytes, ContentType.parse("application/x-protobuf"), status)

    private suspend fun ApplicationCall.protoBody(): ByteArray {
        require(request.headers["Content-Type"]?.substringBefore(';') == "application/x-protobuf") { "请求格式应为 Protobuf" }
        return lanBytes(MAX_BODY)
    }

    private fun <T> parseProto(bytes: ByteArray, parse: (ByteArray) -> T): T = try {
        parse(bytes)
    } catch (error: InvalidProtocolBufferException) {
        throw IllegalArgumentException("请求内容格式无效", error)
    }

    private fun Route.capabilitiesRoutes() {
        get("/api/v1/capabilities") {
            call.lanPeer(pairing) ?: return@get
            val limits = CapabilityLimits.newBuilder().setChunkBytes(CAPABILITY_CHUNK_BYTES.toLong())
                .setTransferBytes(CAPABILITY_TRANSFER_BYTES).setStagingBytes(CAPABILITY_STAGING_BYTES)
                .setPageSize(MAX_PAGE_SIZE).setBatchItems(MAX_BATCH_ITEMS)
            call.lanProto(
                Capabilities.newBuilder().setProtocol(1).setTransport("http-pairing")
                    .addAllReadingFormats(listOf("txt", "epub", "network"))
                    .setEpubResources(epubResources != null).setManagement(management != null)
                    .setTransfers(transfers != null).setProgress(progress != null).setEvents(events != null)
                    .setLimits(limits).build(),
            )
        }
    }

    private fun Application.installGuard() {
        intercept(io.ktor.server.application.ApplicationCallPipeline.Call) {
            val host = call.request.headers["Host"].orEmpty()
            val names = addresses + pairing.snapshot().hostname + "localhost"
            if (names.none { host == "$it:$port" }) {
                call.failure("访问地址不受信任", "INVALID_REQUEST", HttpStatusCode.Forbidden)
                finish()
                return@intercept
            }
            val origin = call.request.headers["Origin"]
            val renderer = call.request.local.method.value == "GET" &&
                call.request.local.uri == "/reader-frame.js"
            if (!renderer && (
                    (origin != null && origin != "http://$host") ||
                        call.request.headers["Sec-Fetch-Site"] == "cross-site"
                    )
            ) {
                call.failure("请从神羊阅读网页发起请求", "INVALID_REQUEST", HttpStatusCode.Forbidden)
                finish()
                return@intercept
            }
            if (call.request.local.method.value in MUTATING_METHODS && origin != "http://$host") {
                call.failure("请求来源无效", "INVALID_REQUEST", HttpStatusCode.Forbidden)
                finish()
                return@intercept
            }
            call.response.headers.append("Cache-Control", "no-store")
            call.response.headers.append("X-Content-Type-Options", "nosniff")
            call.response.headers.append("Referrer-Policy", "no-referrer")
            call.response.headers.append(
                "Content-Security-Policy",
                "default-src 'none'; script-src http://$host; style-src 'self' 'unsafe-inline' blob:; " +
                    "connect-src 'self' ws://$host; img-src 'self' data: blob:; font-src 'self' blob:; " +
                    "frame-src 'self' blob:; " +
                    "frame-ancestors 'none'; base-uri 'none'; form-action 'self'",
            )
        }
    }

    private fun Route.pairingRoutes() {
        get("/api/v1/info") {
            val identity = pairing.snapshot()
            call.proto(
                DeviceInfo.newBuilder().setApp("shenread").setId(identity.id).setName(identity.name)
                    .setProtocol(1).setPlatform("android")
                    .setPairingPassword(pairing.pairingPasswordConfigured()).build().toByteArray(),
            )
        }
        post("/api/v1/pairing/request") {
            val request = parseProto(call.protoBody(), PairingRequest::parseFrom)
            val ticket = pairing.request(
                request.code,
                request.name,
                if (request.hasDeviceId()) request.deviceId else null,
                if (request.hasPlatform()) request.platform else "browser",
            )
            call.proto(PairingTicket.newBuilder().setId(ticket.id).setProof(ticket.proof).build().toByteArray())
        }
        post("/api/v1/pairing/result") {
            val ticket = parseProto(call.protoBody(), PairingTicket::parseFrom)
            val result = pairing.result(ticket.id, ticket.proof)
            if (result.status == "approved") {
                val browser = pairing.browserResult(ticket.id, ticket.proof)
                if (browser == null) {
                    call.lanCookie(COOKIE, requireNotNull(result.token), COOKIE_SECONDS)
                } else {
                    call.browserCookies(browser)
                }
            }
            call.proto(PairingResult.newBuilder().setStatus(result.status).build().toByteArray())
        }
        browserConnectionRoutes()
    }

    private fun Route.browserConnectionRoutes() {
        post("/api/v1/auth/restore") {
            val request = parseProto(call.protoBody(), io.shenread.protocol.lan.v1.RestoreRequest::parseFrom)
            val result = pairing.restoreBrowser(
                call.request.cookies[RECOVERY_A],
                call.request.cookies[RECOVERY_B],
                request.resume,
                call.request.cookies[RECOVERY_OWNER].orEmpty(),
            )
            val credentials = result.credentials
            if (credentials == null) {
                val disconnected = result.status == "disconnected"
                call.failure(
                    if (disconnected) {
                        "此浏览器已在手机断开，请点击重新连接；配对仍保留"
                    } else {
                        "浏览器尚未配对或授权已撤销，请在手机重新配对"
                    },
                    if (disconnected) "SESSION_DISCONNECTED" else "DEVICE_UNAUTHORIZED",
                    HttpStatusCode.Unauthorized,
                )
            } else {
                call.browserCookies(credentials)
                pairing.authenticate(credentials.session)?.let { peer ->
                    management?.activateTasks(peer.id)
                    catalog?.activate(peer.id)
                }
                call.proto(RestoreResponse.newBuilder().setRestored(true).build().toByteArray())
            }
        }
        post("/api/v1/pairing/reciprocal") {
            val peer = call.lanPeer(pairing) ?: return@post
            val handler = requireNotNull(acceptReciprocal) { "当前服务不支持设备回程授权" }
            val request = call.lanProtoBody(parse = io.shenread.protocol.lan.v1.ReciprocalGrant::parseFrom)
            val device =
                handler(
                    peer,
                    LanReciprocalGrant(request.id, request.name, request.endpoint, request.token, request.peerId),
                )
            val result = io.shenread.protocol.lan.v1.RemoteDevice.newBuilder()
                .setId(device.id).setName(device.name).setEndpoint(device.endpoint)
                .setConnection(device.connection).setMessage(device.message)
            device.lastConnectedAt?.let(result::setLastConnectedAt)
            call.lanProto(result.build())
        }
    }

    private fun Route.libraryRoutes() {
        route("/api/v1/library") {
            get("/session") {
                val peer = call.lanPeer(pairing) ?: return@get
                val identity = pairing.snapshot()
                call.proto(
                    LibrarySession.newBuilder().setDevice(peer.name).setHost(identity.name)
                        .setHostId(identity.id).setId(peer.id).build().toByteArray(),
                )
            }
            get("/books") {
                call.authorize() ?: return@get
                val manager = management
                if (manager == null) {
                    val books = library.books()
                    val page = LibraryBookPage.newBuilder().addAllItems(books.map { it.toProto() })
                        .setTotal(books.size).setPageSize(books.size).build()
                    call.lanProto(page.withSnapshotVersion(call.request.queryParameters["version"]))
                } else {
                    val query = call.request.queryParameters
                    val page = manager.books(
                        query["q"].orEmpty(),
                        query["group"]?.toLongOrNull() ?: 0,
                        query["page"]?.toIntOrNull() ?: 0,
                        query["pageSize"]?.toIntOrNull() ?: DEFAULT_PAGE_SIZE,
                        query["sort"] ?: "recent",
                    )
                    val snapshot = LibraryBookPage.newBuilder().addAllItems(page.items.map { it.toProto() })
                        .setTotal(page.total).setPage(page.page).setPageSize(page.pageSize).build()
                    call.lanProto(snapshot.withSnapshotVersion(query["version"]))
                }
            }
            get("/read") {
                call.authorize() ?: return@get
                val params = call.request.queryParameters
                val id = requireNotNull(params["id"]) { "缺少图书标识" }
                require(id.length <= MAX_ID) { "图书标识过长" }
                val chapter = params["chapter"]?.let { requireNotNull(it.toIntOrNull()) { "章节无效" } }
                val offset = params["offset"]?.let { requireNotNull(it.toLongOrNull()) { "阅读位置无效" } }
                require(chapter == null || chapter >= 0)
                require(offset == null || offset >= 0)
                call.lanProto(library.read(id, chapter, offset).toProto())
            }
            get("/page-image") {
                call.authorize() ?: return@get
                val params = call.request.queryParameters
                val id = requireNotNull(params["id"]) { "缺少图书标识" }
                val revision = requireNotNull(params["revision"]) { "缺少页面版本" }
                val page = requireNotNull(params["page"]?.toIntOrNull()) { "页码无效" }
                require(id.length <= MAX_ID && revision.length == PAGE_REVISION_LENGTH && page >= 0) {
                    "图书标识、页面版本或页码无效"
                }
                val image = library.pageImage(id, page, revision)
                call.respondBytes(image.bytes, ContentType.parse(image.mediaType))
            }
            get("/search") {
                call.authorize() ?: return@get
                val params = call.request.queryParameters
                val id = requireNotNull(params["id"]) { "缺少图书标识" }
                require(id.length <= MAX_ID) { "图书标识过长" }
                val chapter = params["chapter"]?.let { requireNotNull(it.toIntOrNull()) { "章节无效" } }
                val result = requireNotNull(searchBook) { "当前服务不支持书内搜索" }(id, params["q"].orEmpty(), chapter)
                call.lanProto(result.searchToProto())
            }
            post("/handoff") {
                call.authorize() ?: return@post
                val request = call.lanProtoBody(parse = io.shenread.protocol.lan.v1.HandoffRequest::parseFrom)
                require(request.hasPosition()) { "缺少阅读位置" }
                val value = request.position
                val position = WebHandoff(
                    value.chapter,
                    value.offset,
                    value.revision,
                    if (value.hasBasePosition()) value.basePosition.toModel() else null,
                )
                call.lanProto(library.handoff(request.id, position).toProto())
            }
        }
    }

    private fun Route.deviceRoutes() {
        get("/api/v1/devices") {
            call.lanPeer(pairing) ?: return@get
            val devices = pairing.devices().map { device ->
                val value = DeviceView.newBuilder().setId(device.id).setName(device.name).setPlatform(device.platform)
                    .setPairedAt(device.pairedAt).setConnection(device.connection)
                device.deviceId?.let(value::setDeviceId)
                device.lastConnectedAt?.let(value::setLastConnectedAt)
                value.build()
            }
            call.lanProto(DeviceList.newBuilder().addAllItems(devices).build())
        }
        post("/api/v1/devices/rename") {
            call.lanPeer(pairing) ?: return@post
            val request = call.lanProtoBody(parse = DeviceRenameRequest::parseFrom)
            pairing.renamePeer(request.id, request.name)
            call.lanProto(DeviceOperationResult.newBuilder().setUpdated(true).build())
        }
        deviceConnectionRoutes()
        deviceRevokeAllRoutes()
    }

    private fun Route.deviceConnectionRoutes() {
        post("/api/v1/devices/revoke") {
            call.lanPeer(pairing) ?: return@post
            val request = call.lanProtoBody(parse = DeviceIdRequest::parseFrom)
            withContext(NonCancellable) {
                val revoke = revokeDevice
                if (revoke == null) pairing.revoke(request.id) else revoke(request.id)
                management?.cancelTasks(request.id)
                catalog?.cancelAll(request.id)
                call.lanProto(DeviceOperationResult.newBuilder().setRevoked(true).build())
            }
        }
        post("/api/v1/devices/disconnect") {
            call.lanPeer(pairing) ?: return@post
            val request = call.lanProtoBody(parse = DeviceIdRequest::parseFrom)
            withContext(NonCancellable) {
                val disconnect = disconnectDevice
                if (disconnect == null) pairing.disconnect(request.id) else disconnect(request.id)
                call.lanProto(DeviceOperationResult.newBuilder().setDisconnected(true).build())
            }
        }
    }

    private fun Route.deviceRevokeAllRoutes() {
        post("/api/v1/devices/revoke-all") {
            call.lanPeer(pairing) ?: return@post
            call.lanProtoBody(parse = ConfirmRequest::parseFrom).also { require(it.confirm) { "请明确确认撤销全部设备" } }
            withContext(NonCancellable) {
                val revoke = revokeAllDevices
                if (revoke == null) {
                    val owners = pairing.snapshot().peers.map { it.id }
                    pairing.revokeAll()
                    owners.forEach { owner ->
                        management?.cancelTasks(owner)
                        catalog?.cancelAll(owner)
                        transfers?.pausePeer(owner)
                    }
                } else {
                    revoke()
                }
                call.lanProto(DeviceOperationResult.newBuilder().setRevoked(true).build())
            }
        }
    }

    private fun Route.assetRoutes() {
        get("/{path...}") {
            val path = call.parameters.getAll("path")?.joinToString("/").orEmpty().ifEmpty { "index.html" }
            if (!ASSET_PATH.matches(path) || path.contains("..")) {
                call.respondText("未找到页面", status = HttpStatusCode.NotFound)
                return@get
            }
            val bytes = asset(path)
            if (bytes == null) {
                call.respondText("未找到页面", status = HttpStatusCode.NotFound)
            } else {
                val type = when (path.substringAfterLast('.')) {
                    "js" -> ContentType.Application.JavaScript
                    "css" -> ContentType.Text.CSS
                    "html" -> ContentType.Text.Html
                    else -> ContentType.Application.OctetStream
                }
                call.respondBytes(bytes, type)
            }
        }
    }

    private suspend fun ApplicationCall.authorize(): LanPeer? = lanPeer(pairing)

    private fun ApplicationCall.lanCookie(name: String, value: String, seconds: Int) {
        response.cookies.append(
            Cookie(
                name,
                value,
                path = "/",
                maxAge = seconds,
                secure = false,
                httpOnly = true,
                extensions = mapOf("SameSite" to "Strict"),
            ),
        )
    }
    private fun ApplicationCall.browserCookies(credentials: LanBrowserCredentials) {
        lanCookie(COOKIE, credentials.session, credentials.sessionSeconds)
        lanCookie(RECOVERY_OWNER, credentials.peerId, LanBrowserSessions.RECOVERY_SECONDS)
        lanCookie(
            if (credentials.slot == 0) RECOVERY_A else RECOVERY_B,
            credentials.recovery,
            LanBrowserSessions.RECOVERY_SECONDS,
        )
    }

    companion object {
        const val DEFAULT_PORT = 18765
        const val COOKIE = "shenread_lan_http"
        const val RECOVERY_A = "shenread_lan_recovery_a"
        const val RECOVERY_B = "shenread_lan_recovery_b"
        const val RECOVERY_OWNER = "shenread_lan_recovery_owner"
        private const val COOKIE_SECONDS = 365 * 24 * 60 * 60
        private const val MAX_BODY = 16 * 1024
        private const val MAX_ID = 4096
        private const val PAGE_REVISION_LENGTH = 64
        private const val MAX_ERROR = 240
        private const val DEFAULT_PAGE_SIZE = 30
        private const val MAX_PAGE_SIZE = 100
        private const val MAX_BATCH_ITEMS = 500
        private const val CAPABILITY_CHUNK_BYTES = 1_048_576
        private const val CAPABILITY_TRANSFER_BYTES = 2_147_483_648L
        private const val CAPABILITY_STAGING_BYTES = 4_294_967_296L
        private const val STOP_GRACE_MS = 250L
        private const val STOP_TIMEOUT_MS = 1500L
        private val ASSET_PATH = Regex("[A-Za-z0-9_./-]+")
        private val MUTATING_METHODS = setOf("POST", "PUT", "PATCH", "DELETE")
    }
}
