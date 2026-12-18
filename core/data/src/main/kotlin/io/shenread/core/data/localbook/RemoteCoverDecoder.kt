package io.shenread.core.data.localbook

import android.app.ActivityManager
import android.content.*
import android.os.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** The 5s budget includes binding and decoding; timed-out generations are unbound, killed and replaced. */
internal class RemoteCoverDecoder(
    context: Context,
    private val component: ComponentName = ComponentName(context, CoverDecodeService::class.java),
    private val timeoutMillis: Long = 5_000,
) {
    private val context = context.applicationContext
    private val requests = AtomicInteger()
    private val lock = Mutex()

    @Volatile private var connection: Connection? = null

    suspend fun decode(source: File, pdf: Boolean): ByteArray? {
        if (!lock.tryLock()) return null
        var active: Connection? = null
        var output: File? = null
        var completed = false
        try {
            val target = File.createTempFile("cover-result-", ".jpg", context.cacheDir).also { output = it }
            val result = withTimeoutOrNull(timeoutMillis) {
                val current = connect().also { active = it }
                current.ready.await()
                val code = current.decode(source, target, pdf)
                if (code == CoverDecodeService.FAILED) throw IOException("封面解码进程提取失败")
                completed = true
                if (code == CoverDecodeService.SUCCESS) {
                    require(target.length() in 1..MAX_OUTPUT_BYTES) { "封面输出大小无效" }
                    target.readBytes()
                } else {
                    null
                }
            }
            if (!completed) reset(active, restart = true)
            return result
        } finally {
            // Cancellation/failure also reclaims the process, without waiting for decoder cleanup.
            try {
                if (!completed) reset(active, restart = false)
            } finally {
                output?.delete()
                lock.unlock()
            }
        }
    }

    internal suspend fun processId(): Int {
        val current = connect()
        current.ready.await()
        return current.pid
    }

    @Synchronized
    private fun connect(): Connection {
        connection?.takeUnless { it.dead }?.let { return it }
        connection?.takeIf { it.bound }?.let { context.unbindService(it) }
        return Connection().also {
            connection = it
            it.bound = context.bindService(Intent().setComponent(component), it, Context.BIND_AUTO_CREATE)
            if (!it.bound) it.fail(IOException("无法启动封面解码进程"))
        }
    }

    @Synchronized
    internal fun close() = reset(connection, restart = false)

    @Synchronized
    private fun reset(old: Connection?, restart: Boolean) {
        if (old == null || connection !== old) return
        connection = null
        old.fail(IOException("封面解码进程已回收"))
        if (old.bound) context.unbindService(old)
        val processName = context.packageManager.getServiceInfo(component, 0).processName
        val owned = context.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty().filter {
            it.uid == Process.myUid() && it.processName == processName && it.pid != Process.myPid()
        }
        val pids = owned.map { it.pid } + old.pid.takeIf { it > 0 && it != Process.myPid() }.let { listOfNotNull(it) }
        // The handshake PID comes only from this non-exported service and a same-UID Binder message.
        for (pid in pids.distinct()) Process.killProcess(pid)
        if (restart) connect()
    }

    private inner class Connection : ServiceConnection {
        val ready = CompletableDeferred<Unit>()
        val pending = ConcurrentHashMap<Int, CompletableDeferred<Int>>()
        var pid = 0
        var bound = false

        @Volatile var dead = false
        private var remote: Messenger? = null
        private val replies = Messenger(
            Handler(Looper.getMainLooper()) { message ->
                if (message.sendingUid == Process.myUid()) {
                    if (message.what == CoverDecodeService.HELLO) {
                        if (message.arg2 > 0 && message.arg2 != Process.myPid()) {
                            pid = message.arg2
                            ready.complete(Unit)
                        }
                    } else {
                        pending.remove(message.arg1)?.complete(message.what)
                    }
                }
                true
            },
        )

        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (dead) return
            remote = Messenger(binder)
            try {
                remote!!.send(Message.obtain(null, CoverDecodeService.HELLO).apply { replyTo = replies })
            } catch (failure: RemoteException) {
                fail(failure)
            }
        }

        override fun onServiceDisconnected(name: ComponentName) = fail(IOException("封面进程已退出"))
        override fun onBindingDied(name: ComponentName) = fail(IOException("封面进程连接已失效"))
        override fun onNullBinding(name: ComponentName) = fail(IOException("封面进程未返回连接"))

        fun fail(failure: Exception) {
            dead = true
            ready.completeExceptionally(failure)
            pending.values.forEach { it.completeExceptionally(failure) }
            pending.clear()
        }

        suspend fun decode(source: File, output: File, pdf: Boolean): Int {
            val id = requests.incrementAndGet()
            val result = CompletableDeferred<Int>()
            pending[id] = result
            try {
                ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY).use { input ->
                    ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_READ_WRITE).use { sink ->
                        remote!!.send(
                            Message.obtain(null, CoverDecodeService.DECODE, id, if (pdf) 1 else 0).apply {
                                replyTo = replies
                                data = Bundle().apply {
                                    putParcelable("input", input)
                                    putParcelable("output", sink)
                                }
                            },
                        )
                    }
                }
                return result.await()
            } finally {
                pending.remove(id)
                result.cancel()
            }
        }
    }

    private companion object {
        const val MAX_OUTPUT_BYTES = 5L * 1024 * 1024
    }
}
