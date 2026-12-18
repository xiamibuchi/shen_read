package io.shenread.sync.work

import android.app.Service
import android.content.Intent
import android.os.IBinder
import dagger.hilt.android.AndroidEntryPoint
import io.shenread.core.data.download.AssetDownloadRunner
import io.shenread.core.database.dao.DownloadTaskDao
import kotlinx.coroutines.*
import javax.inject.Inject

/** Android 12/13 fallback. Newer devices use UIDT/JobScheduler instead of an unbounded dataSync service. */
@AndroidEntryPoint
class AssetTransferService : Service() {
    @Inject lateinit var runner: AssetDownloadRunner

    @Inject lateinit var records: DownloadTaskDao
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val jobs = mutableMapOf<Long, Job>()
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        startForeground(ASSET_SERVICE_NOTIFICATION, AssetDownloadNotifications.notification(this, null))
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getLongExtra(AssetTransferScheduler.EXTRA_TASK, -1) ?: -1
        scope.launch {
            val ids = if (id > 0) listOf(id) else records.pending().map { it.id }
            ids.forEach { taskId ->
                if (jobs[taskId]?.isActive == true) return@forEach
                jobs[taskId] = scope.launch {
                    val updates = launch {
                        records.observe().collect { tasks ->
                            tasks.firstOrNull { it.id == taskId }?.let {
                                @Suppress("MissingPermission")
                                getSystemService(android.app.NotificationManager::class.java).notify(
                                    ASSET_SERVICE_NOTIFICATION,
                                    AssetDownloadNotifications.notification(this@AssetTransferService, it),
                                )
                            }
                        }
                    }
                    try {
                        runner.run(taskId)
                    } finally {
                        withContext(NonCancellable) {
                            updates.cancel()
                            jobs.remove(taskId)
                            records.get(taskId)?.let { AssetDownloadNotifications.post(this@AssetTransferService, it) }
                            if (jobs.isEmpty()) stopSelf()
                        }
                    }
                }
            }
            if (ids.isEmpty()) stopSelf()
        }
        return START_STICKY
    }
    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
