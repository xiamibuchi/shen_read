package io.shenread.sync.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.ApplicationScope
import io.shenread.core.data.repository.SourceSubscriptionRepository
import io.shenread.core.model.source.SourceSubscriptionAutoSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Settings are observed without a screen; WorkManager persists the single periodic schedule. */
@Singleton
class SourceSubscriptionRuntime @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: SourceSubscriptionRepository,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private var observation: Job? = null

    @Synchronized
    fun start() {
        if (observation != null) return
        observation = scope.launch {
            combine(repository.autoSettings, repository.subscriptions) { settings, entries ->
                settings.copy(enabled = settings.enabled && entries.any { it.autoEnabled })
            }.distinctUntilChanged().collect { settings -> applySchedule(settings) }
        }
    }

    private fun applySchedule(settings: SourceSubscriptionAutoSettings) {
        val manager = WorkManager.getInstance(context)
        if (!settings.enabled) {
            manager.cancelUniqueWork(WORK_NAME)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (settings.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true).build()
        manager.enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<SourceSubscriptionWorker>(settings.intervalHours, TimeUnit.HOURS)
                .setConstraints(constraints).build(),
        )
    }

    companion object {
        const val WORK_NAME = "source-subscriptions-auto-update"
    }
}
