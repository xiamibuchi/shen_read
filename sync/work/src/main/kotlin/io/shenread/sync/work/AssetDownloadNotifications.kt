package io.shenread.sync.work

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import io.shenread.core.database.entity.DownloadTaskEntity

internal object AssetDownloadNotifications {
    private const val CHANNEL = "asset_downloads"
    fun notification(context: Context, task: DownloadTaskEntity?): Notification {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "下载与导入", NotificationManager.IMPORTANCE_LOW),
        )
        val launch = checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val content = PendingIntent.getActivity(
            context,
            task?.id?.toInt() ?: 0,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(task?.title ?: "下载管理")
            .setContentText(
                task?.message ?: when (task?.state) {
                    "COMPLETED" -> "下载完成"
                    "FAILED" -> "下载失败，打开下载管理重试"
                    "PAUSED" -> "下载已暂停"
                    "WAITING" -> "下载已中断，等待系统调度或打开应用继续"
                    "WAITING_INPUT" -> "下载完成，请打开下载管理确认导入"
                    else -> "正在下载，进度已保存"
                },
            ).setContentIntent(content).setOnlyAlertOnce(true)
            .setOngoing(task?.state == "RUNNING")
            .apply {
                if (task?.state == "RUNNING") {
                    val percent = if (task.total >
                        0
                    ) {
                        (task.downloaded * 100.0 / task.total).toInt()
                    } else {
                        task.percent.toInt()
                    }
                    setProgress(100, percent.coerceIn(0, 100), percent < 0)
                    val pause = Intent(context, AssetDownloadActionReceiver::class.java)
                        .putExtra(AssetTransferScheduler.EXTRA_TASK, task.id)
                    addAction(
                        0,
                        "暂停",
                        PendingIntent.getBroadcast(
                            context,
                            task.id.toInt(),
                            pause,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                        ),
                    )
                } else if (task != null && task.state in setOf("WAITING", "PAUSED", "FAILED")) {
                    val resume = Intent(launch).putExtra("resume_asset_download", task.id)
                    addAction(
                        0,
                        "继续 / 重试",
                        PendingIntent.getActivity(
                            context,
                            task.id.toInt() + RESUME_REQUEST_OFFSET,
                            resume,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                        ),
                    )
                }
                if (task != null && task.state in setOf("RUNNING", "WAITING", "PAUSED", "WAITING_INPUT")) {
                    val cancel = Intent(context, AssetDownloadActionReceiver::class.java)
                        .putExtra(AssetTransferScheduler.EXTRA_TASK, task.id).putExtra("cancel_download", true)
                    val action = PendingIntent.getBroadcast(
                        context,
                        task.id.toInt() + CANCEL_REQUEST_OFFSET,
                        cancel,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )
                    addAction(0, "取消", action)
                }
            }.build()
    }

    @Suppress("MissingPermission") // Notification denial must not discard or fail the stored download.
    fun post(context: Context, task: DownloadTaskEntity) {
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                .notify(task.id.toInt() + ASSET_NOTIFICATION_OFFSET, notification(context, task))
        }
    }
}

private const val RESUME_REQUEST_OFFSET = 100_000
private const val CANCEL_REQUEST_OFFSET = 200_000
private const val ASSET_NOTIFICATION_OFFSET = 600_000
internal const val ASSET_SERVICE_NOTIFICATION = 610_000
