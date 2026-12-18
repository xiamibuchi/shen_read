package io.shenread.sync.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import io.shenread.core.data.repository.BookAssetDownloads
import kotlinx.coroutines.*
import javax.inject.Inject

@AndroidEntryPoint
class AssetDownloadActionReceiver : BroadcastReceiver() {
    @Inject lateinit var downloads: BookAssetDownloads
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(AssetTransferScheduler.EXTRA_TASK, -1)
        if (id < 0) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                if (intent.getBooleanExtra(
                        "cancel_download",
                        false,
                    )
                ) {
                    downloads.cancel(setOf(id))
                } else {
                    downloads.pause(id)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
