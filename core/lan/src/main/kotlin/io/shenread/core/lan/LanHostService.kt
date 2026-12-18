package io.shenread.core.lan

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

@AndroidEntryPoint
class LanHostService : Service() {
    @Inject lateinit var host: LanHost
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lease = UUID.randomUUID().toString()
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                "局域网与网页阅读",
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        notifications.createNotificationChannel(
            NotificationChannel(
                PROMPT_CHANNEL,
                "局域网配对请求",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { description = "有新设备请求配对时弹出，可直接允许或拒绝" },
        )
        val stop = PendingIntent.getService(
            this,
            0,
            Intent(this, LanHostService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val launch = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 1, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload).setContentTitle("神羊阅读 · 局域网服务")
            .setContentText("已配对设备可连接；点击停止可关闭服务").setOngoing(true)
            .setContentIntent(launch).addAction(0, "停止", stop).build()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        scope.launch {
            host.status.map { state ->
                val active = state.tasks.count { it.task.state in ACTIVE_TASKS }
                val pending = state.requests.size
                "已连接 ${state.connectedDevices} 台设备 · $active 个进行中的任务" +
                    if (pending > 0) " · $pending 个配对请求待确认" else ""
            }.distinctUntilChanged().collect { text ->
                notifications.notify(
                    NOTIFICATION,
                    NotificationCompat.Builder(this@LanHostService, CHANNEL)
                        .setSmallIcon(android.R.drawable.stat_sys_upload).setContentTitle("神羊阅读 · 局域网服务")
                        .setContentText(text).setOngoing(true).setOnlyAlertOnce(true)
                        .setContentIntent(launch).addAction(0, "停止", stop).build(),
                )
            }
        }
        scope.launch {
            host.status.map { it.requests }.distinctUntilChanged().collect { requests ->
                if (requests.isEmpty()) {
                    notifications.cancel(PROMPT_NOTIFICATION)
                } else {
                    notifications.notify(PROMPT_NOTIFICATION, prompt(requests, launch))
                }
            }
        }
    }

    private fun prompt(requests: List<LanPairingRequest>, content: PendingIntent?): android.app.Notification {
        val request = requests.first()
        return NotificationCompat.Builder(this, PROMPT_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("${request.name} 请求配对")
            .setContentText(
                if (requests.size > 1) {
                    "另有 ${requests.size - 1} 个请求等待确认"
                } else {
                    "允许后可与本机互传图书并接续阅读"
                },
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(content)
            .addAction(0, "允许", decision(request.id, LanPairingActionReceiver.ACTION_APPROVE))
            .addAction(0, "拒绝", decision(request.id, LanPairingActionReceiver.ACTION_DENY))
            .build()
    }

    private fun decision(id: String, action: String): PendingIntent = PendingIntent.getBroadcast(
        this,
        (id + action).hashCode(),
        Intent(this, LanPairingActionReceiver::class.java).setAction(action)
            .putExtra(LanPairingActionReceiver.EXTRA_REQUEST, id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    @Suppress("TooGenericExceptionCaught") // Service boundary: show failures and stop; cancellation still propagates.
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        scope.launch {
            try {
                if (intent?.action == STOP) {
                    host.stop(lease)
                    stopSelf()
                } else {
                    host.start(lease)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                host.report(error.message ?: "局域网服务启动失败，请重试")
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }
    override fun onDestroy() {
        // Shutdown runs on the service scope before releasing its resources.
        scope.launch {
            try {
                host.stop(lease)
            } finally {
                scope.cancel()
            }
        }
        super.onDestroy()
    }
    companion object {
        const val STOP = "io.shenread.lan.STOP"
        private const val CHANNEL = "shenread-lan"
        private const val PROMPT_CHANNEL = "shenread-lan-pairing"
        private const val NOTIFICATION = 18765
        private const val PROMPT_NOTIFICATION = 18766
        private val ACTIVE_TASKS = setOf(
            LanTransferState.PREPARING,
            LanTransferState.RECEIVING,
            LanTransferState.COMMITTING,
            LanTransferState.PREVIEW,
            LanTransferState.VERIFIED,
        )
    }
}
