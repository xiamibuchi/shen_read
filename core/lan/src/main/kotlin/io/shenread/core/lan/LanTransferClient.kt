package io.shenread.core.lan

import io.shenread.core.common.di.IoDispatcher
import io.shenread.protocol.lan.v1.ErrorResponse
import io.shenread.protocol.lan.v1.TransferReceiveRequest
import io.shenread.protocol.lan.v1.TransferTask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class LanTransferSendStatus(
    val peerId: String,
    val taskId: String,
    val sending: Boolean,
    val sentBytes: Long,
    val totalBytes: Long,
    val message: String,
)

/** Android-to-Android push. Pairing credentials come from the host's encrypted remote-device store. */
@Singleton
class LanTransferClient @Inject constructor(
    private val transfers: LanTransferEngine,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(CONNECT_SECONDS, TimeUnit.SECONDS).readTimeout(REQUEST_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(REQUEST_SECONDS, TimeUnit.SECONDS).build()
    private data class Sending(val peerId: String, val job: Job)
    private val running = ConcurrentHashMap<String, Sending>()
    private val lifecycle = Any()
    private val pausedPeers = mutableSetOf<String>()
    private var active = true
    private val scope = CoroutineScope(SupervisorJob() + io)
    private val state = MutableStateFlow<List<LanTransferSendStatus>>(emptyList())
    val status = state.asStateFlow()

    /** Callers may await this or launch it from the foreground host. Retrying reuses the exact task UUID. */
    // Network boundary: preserve resumable tasks and expose one user-facing failure.
    @Suppress("TooGenericExceptionCaught")
    suspend fun push(peerId: String, endpoint: String, token: String, taskId: String): LanTransferTask =
        withContext(io) {
            val base = checkedEndpoint(endpoint, token)
            val job = currentCoroutineContext().job
            val sending = Sending(peerId, job)
            synchronized(lifecycle) {
                check(active) { "局域网服务已停止，请先开启服务" }
                check(peerId !in pausedPeers) { "设备连接已撤销，请重新配对" }
                require(running.putIfAbsent(taskId, sending) == null) { "该任务正在发送" }
            }
            var total = 0L
            var sent = 0L
            try {
                val remote = performPush(peerId, base, token, taskId) { done, expected, message ->
                    sent = done
                    total = expected
                    update(peerId, taskId, true, done, expected, message)
                }
                val message = if (remote.state == LanTransferState.COMPLETED) "对方已导入" else "已送达，等待对方预览并确认导入"
                update(peerId, taskId, false, remote.bytes, remote.bytes, message)
                remote
            } catch (error: CancellationException) {
                update(peerId, taskId, false, sent, total, "发送已暂停，重新连接后可继续")
                throw error
            } catch (error: Exception) {
                update(peerId, taskId, false, sent, total, "发送未完成，可重试：${error.message.orEmpty().take(MAX_ERROR)}")
                throw error
            } finally {
                running.remove(taskId, sending)
            }
        }

    private suspend fun performPush(
        peerId: String,
        base: HttpUrl,
        token: String,
        taskId: String,
        progress: (Long, Long, String) -> Unit,
    ): LanTransferTask {
        var local = transfers.status(peerId, taskId)
        progress(0, local.bytes, "正在准备发送文件")
        while (local.state == LanTransferState.PREPARING) {
            delay(POLL_MS)
            local = transfers.status(peerId, taskId)
        }
        require(
            local.direction == LanTransferDirection.EXPORT &&
                local.state in setOf(LanTransferState.READY, LanTransferState.DELIVERED),
        ) {
            local.error ?: "导出尚未准备好，请先开启服务并恢复任务"
        }
        val manifest = requireNotNull(local.manifest)
        val receive = TransferReceiveRequest.newBuilder().setManifest(manifest.toProto()).build().toByteArray()
        var remote = json(base, token, "receive", receive.toRequestBody(PROTOBUF))
        require(remote.id == taskId && remote.kind == manifest.kind && remote.bytes == manifest.bytes) {
            "对方返回了不匹配的任务"
        }
        require(remote.manifest == manifest) { "对方传输清单与本机不一致" }
        while (remote.state == LanTransferState.WAITING_APPROVAL) {
            progress(0, manifest.bytes, "等待对方手机确认接收；确认后才会发送文件")
            delay(APPROVAL_POLL_MS)
            remote = json(base, token, taskId, null, "GET")
            require(remote.id == taskId && remote.manifest == manifest) { "对方接收请求已变化，请重新发送" }
        }
        if (remote.state == LanTransferState.CANCELLED) {
            transfers.cancel(peerId, taskId)
            error(remote.error ?: "对方已拒绝接收，未导入任何内容")
        }
        if (remote.state in RECEIVED_STATES) {
            transfers.markDelivered(peerId, taskId)
            return remote
        }
        require(remote.state == LanTransferState.RECEIVING) { "对方任务已暂停或取消，请核对后重新发送" }
        for (index in remote.missingChunks) {
            currentCoroutineContext().ensureActive()
            require(index in manifest.chunkHashes.indices) { "对方分块序号无效" }
            val bytes = transfers.readChunk(peerId, taskId, index)
            remote = json(base, token, "$taskId/chunks/$index", bytes.toRequestBody(BINARY), "PUT")
            val message = "正在发送 ${remote.receivedBytes / KIB} / ${manifest.bytes / KIB} KiB"
            progress(remote.receivedBytes, manifest.bytes, message)
        }
        remote = json(base, token, "$taskId/verify", ByteArray(0).toRequestBody(PROTOBUF))
        require(remote.state in RECEIVED_STATES) { "对方尚未完成文件校验，请重试" }
        transfers.markDelivered(peerId, taskId)
        return remote
    }

    /** Durable export rows are the outbox; a successful delivery is never automatically imported remotely. */
    // Background retries retain their own visible progress and durable task record.
    @Suppress("TooGenericExceptionCaught")
    suspend fun resume(peerId: String, endpoint: String, token: String) {
        if (!synchronized(lifecycle) { active && peerId !in pausedPeers }) return
        val tasks = transfers.list(peerId).filter {
            it.direction == LanTransferDirection.EXPORT &&
                it.state in setOf(LanTransferState.PREPARING, LanTransferState.READY)
        }
        tasks.forEach { task ->
            if (!running.containsKey(task.id)) {
                scope.launch {
                    try {
                        push(peerId, endpoint, token, task.id)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        // Preserve durable sender/receiver records and visible progress for the next connection.
                    }
                }
            }
        }
    }

    suspend fun pause() {
        val current = currentCoroutineContext().job
        val jobs = synchronized(lifecycle) {
            active = false
            running.values.map { it.job }.filter { it !== current }.distinct()
        }
        jobs.forEach { it.cancel() }
        jobs.joinAll()
    }

    /** Revocation closes registration before cancelling in-flight requests for this peer. */
    suspend fun pausePeer(peerId: String) {
        val current = currentCoroutineContext().job
        val jobs = synchronized(lifecycle) {
            pausedPeers.add(peerId)
            running.values.filter { it.peerId == peerId }.map { it.job }.filter { it !== current }.distinct()
        }
        jobs.forEach { it.cancel() }
        jobs.joinAll()
    }

    /** Call only after a fresh authenticated connection confirms the paired device is online. */
    fun allowPeer(peerId: String) {
        synchronized(lifecycle) { pausedPeers.remove(peerId) }
    }

    /** Foreground host ownership must be established before allowing new sends after a stop. */
    fun activate() {
        synchronized(lifecycle) { active = true }
    }

    private fun update(peerId: String, taskId: String, active: Boolean, sent: Long, total: Long, message: String) {
        val value = LanTransferSendStatus(peerId, taskId, active, sent, total, message)
        state.update { (it.filterNot { previous -> previous.taskId == taskId } + value).takeLast(MAX_HISTORY) }
    }

    private fun checkedEndpoint(endpoint: String, token: String): HttpUrl {
        val url = requireNotNull(endpoint.toHttpUrlOrNull()) { "设备地址无效" }
        require(
            url.scheme == "http" && url.username.isEmpty() && url.password.isEmpty() &&
                url.query == null && url.fragment == null && url.encodedPath == "/",
        ) { "请使用已配对设备的 HTTP 地址" }
        require(TOKEN.matches(token)) { "设备配对凭证无效，请重新配对" }
        return url
    }

    private suspend fun json(
        base: HttpUrl,
        token: String,
        path: String,
        body: RequestBody?,
        method: String = "POST",
    ): LanTransferTask {
        val url = base.newBuilder().addPathSegments("api/v1/transfers/$path").build()
        val request = Request.Builder().url(url).header("Origin", base.toString().trimEnd('/'))
            .header("Cookie", "${LanHttpServer.COOKIE}=$token").method(method, body).build()
        val reply = client.newCall(request).await()
        if (reply.code !in SUCCESS_CODES) {
            val message = runCatching {
                ErrorResponse.parseFrom(reply.bytes).error
            }.getOrNull()
            error(message?.take(MAX_ERROR) ?: "对方返回错误 ${reply.code}")
        }
        return TransferTask.parseFrom(reply.bytes).toModel()
    }

    private data class Reply(val code: Int, val bytes: ByteArray)

    // Keep the cancellation hook alive through response-body reads, not just until headers arrive.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun Call.await(): Reply = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                if (continuation.isActive) continuation.resumeWithException(error)
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val reply = response.use {
                        val output = ByteArrayOutputStream()
                        val input = it.body.byteStream()
                        val buffer = ByteArray(BUFFER_BYTES)
                        while (output.size() <= MAX_RESPONSE_BYTES) {
                            val remaining = minOf(buffer.size, MAX_RESPONSE_BYTES + 1 - output.size())
                            val count = input.read(buffer, 0, remaining)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                        require(output.size() <= MAX_RESPONSE_BYTES) { "对方响应过大" }
                        Reply(it.code, output.toByteArray())
                    }
                    if (continuation.isActive) continuation.resume(reply)
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        })
    }

    private companion object {
        const val CONNECT_SECONDS = 10L
        const val REQUEST_SECONDS = 30L
        const val POLL_MS = 200L
        const val APPROVAL_POLL_MS = 1500L
        const val KIB = 1024
        const val MAX_ERROR = 180
        const val MAX_HISTORY = 128
        const val MAX_RESPONSE_BYTES = 1024 * 1024
        const val BUFFER_BYTES = 8192
        val PROTOBUF = "application/x-protobuf".toMediaType()
        val BINARY = "application/octet-stream".toMediaType()
        val TOKEN = Regex("[a-f0-9]{64}")
        val SUCCESS_CODES = 200..299
        val RECEIVED_STATES = setOf(
            LanTransferState.VERIFIED,
            LanTransferState.PREVIEW,
            LanTransferState.COMPLETED,
            LanTransferState.NEEDS_REVIEW,
        )
    }
}
