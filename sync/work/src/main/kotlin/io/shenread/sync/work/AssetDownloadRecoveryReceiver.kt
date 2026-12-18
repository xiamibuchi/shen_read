package io.shenread.sync.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import io.shenread.core.contracts.repository.AssetDownloadScheduler
import io.shenread.core.database.dao.DownloadTaskDao
import kotlinx.coroutines.*
import javax.inject.Inject

@AndroidEntryPoint
class AssetDownloadRecoveryReceiver : BroadcastReceiver() {
    @Inject lateinit var records: DownloadTaskDao

    @Inject lateinit var scheduler: AssetDownloadScheduler
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                records.pending().forEach { task ->
                    records.state(task.id, "WAITING", "设备重启，等待网络与后台调度恢复")
                    scheduler.schedule(task.id, userInitiated = false)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
