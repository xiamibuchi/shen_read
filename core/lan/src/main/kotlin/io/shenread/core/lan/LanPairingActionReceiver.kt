package io.shenread.core.lan

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Notification actions for a pending pairing prompt; the request id is never persisted here. */
@AndroidEntryPoint
class LanPairingActionReceiver : BroadcastReceiver() {
    @Inject lateinit var host: LanHost

    @Suppress("TooGenericExceptionCaught") // A stale prompt must not crash the process.
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_REQUEST)?.takeIf { LanPairing.validDeviceId(it) } ?: return
        val approve = when (intent.action) {
            ACTION_APPROVE -> true
            ACTION_DENY -> false
            else -> return
        }
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                host.decide(id, approve)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                host.report(error.message ?: "配对请求已处理或已过期")
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_APPROVE = "io.shenread.lan.PAIR_APPROVE"
        const val ACTION_DENY = "io.shenread.lan.PAIR_DENY"
        const val EXTRA_REQUEST = "io.shenread.lan.PAIR_REQUEST"
    }
}
