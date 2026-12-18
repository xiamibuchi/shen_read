package io.shenread.sync.work

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.work.*
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.ApplicationScope
import io.shenread.core.contracts.repository.ProgressSyncRepository
import io.shenread.core.data.sync.ProgressSyncJournal
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** WorkManager retains retries across process death. Foreground pulls never move the reader. */
@Singleton
class ProgressSyncRuntime @Inject constructor(
    @ApplicationContext context: Context,
    private val repository: ProgressSyncRepository,
    private val journal: ProgressSyncJournal,
    @ApplicationScope private val scope: CoroutineScope,
) : Application.ActivityLifecycleCallbacks {
    private val manager by lazy { WorkManager.getInstance(context) }
    private var resumed = 0
    private var polling: Job? = null
    private var started = false

    fun start(application: Application) {
        if (started) return
        started = true
        application.registerActivityLifecycleCallbacks(this)
        scope.launch {
            journal.requests.conflate().collect {
                delay(FOREGROUND_INTERVAL_MS)
                enqueue()
            }
        }
        scope.launch {
            runCatching { repository.loadSettings() }
            repository.settings.collectLatest { settings ->
                if (settings.enabled) {
                    manager.enqueueUniquePeriodicWork(
                        PERIODIC,
                        ExistingPeriodicWorkPolicy.KEEP,
                        PeriodicWorkRequestBuilder<ProgressSyncWorker>(PERIODIC_MINUTES, TimeUnit.MINUTES)
                            .setConstraints(network()).build(),
                    )
                    enqueue()
                } else {
                    manager.cancelUniqueWork(PERIODIC)
                    manager.cancelUniqueWork(UPLOAD)
                }
            }
        }
    }

    private fun network() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    private fun enqueue() {
        // One durable request covers offline page turns; the worker retries if more are pending.
        manager.enqueueUniqueWork(
            UPLOAD,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<ProgressSyncWorker>().setConstraints(network())
                .setInitialDelay(BATCH_SECONDS, TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BATCH_SECONDS, TimeUnit.SECONDS).build(),
        )
    }

    override fun onActivityResumed(activity: Activity) {
        resumed++
        if (polling != null) return
        polling = scope.launch {
            while (isActive) {
                runCatching { repository.synchronize() }
                delay(FOREGROUND_INTERVAL_MS)
            }
        }
    }

    override fun onActivityPaused(activity: Activity) {
        resumed = (resumed - 1).coerceAtLeast(0)
        if (resumed == 0) {
            polling?.cancel()
            polling = null
            enqueue()
        }
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    private companion object {
        const val UPLOAD = "reading-progress-upload"
        const val PERIODIC = "reading-progress-periodic"
        const val FOREGROUND_INTERVAL_MS = 30_000L
        const val PERIODIC_MINUTES = 15L
        const val BATCH_SECONDS = 30L
    }
}
