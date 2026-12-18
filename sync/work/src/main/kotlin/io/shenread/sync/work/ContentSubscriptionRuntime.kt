package io.shenread.sync.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.shenread.core.common.di.ApplicationScope
import io.shenread.core.contracts.repository.ContentSubscriptions
import io.shenread.core.contracts.repository.DownloadSubscriptions
import io.shenread.core.contracts.repository.SubscriptionScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ContentSubscriptionRuntime @Inject constructor(
    @ApplicationContext private val context: Context,
    private val contents: ContentSubscriptions,
    private val downloads: DownloadSubscriptions,
    private val offline: io.shenread.core.data.repository.ContentOfflineQueue,
    private val contentSync: io.shenread.core.data.sync.ContentSubscriptionSync,
    @ApplicationScope private val scope: CoroutineScope,
) : SubscriptionScheduler {
    private var started = false

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    @Synchronized
    fun start() {
        if (started) return
        started = true
        scope.launch { offline.recover().forEach { enqueueArticle(it) } }
        scope.launch {
            combine(contentSync.changes, contentSync.status) { version, status -> version to status.enabled }
                .distinctUntilChanged().debounce(SYNC_DEBOUNCE_MS).collect { (_, enabled) ->
                    if (enabled) {
                        WorkManager.getInstance(context).enqueueUniqueWork(
                            "content-state-sync",
                            ExistingWorkPolicy.APPEND_OR_REPLACE,
                            OneTimeWorkRequestBuilder<ContentStateSyncWorker>().setConstraints(constraints()).build(),
                        )
                    }
                }
        }
        scope.launch {
            combine(contents.observeSources(), downloads.observe(), contentSync.status) { sources, books, sync ->
                sources.any { it.enabled && it.autoUpdate } || books.any { it.enabled } || sync.enabled
            }.distinctUntilChanged().collect { enabled ->
                val manager = WorkManager.getInstance(context)
                if (!enabled) {
                    manager.cancelUniqueWork(NAME)
                } else {
                    manager.enqueueUniquePeriodicWork(
                        NAME,
                        ExistingPeriodicWorkPolicy.UPDATE,
                        PeriodicWorkRequestBuilder<ContentSubscriptionWorker>(1, TimeUnit.HOURS)
                            .setConstraints(constraints()).build(),
                    )
                }
            }
        }
    }
    override fun checkNow() {
        WorkManager.getInstance(context).enqueueUniqueWork(
            NAME + "-manual",
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<ContentSubscriptionWorker>()
                .setInputData(androidx.work.workDataOf("manual" to true)).setConstraints(constraints()).build(),
        )
    }
    override fun downloadArticles(ids: List<String>, mode: String) {
        scope.launch {
            offline.enqueue(ids, mode)
            ids.forEach { enqueueArticle(it) }
        }
    }
    override fun pauseArticle(id: String) {
        scope.launch {
            offline.pause(id)
            WorkManager.getInstance(context).cancelUniqueWork("article-offline-$id")
        }
    }
    override fun resumeArticle(id: String) {
        scope.launch {
            offline.resume(id)
            enqueueArticle(id)
        }
    }
    override fun retryArticles() {
        scope.launch {
            offline.failed().forEach {
                offline.resume(it)
                enqueueArticle(it)
            }
        }
    }
    private suspend fun enqueueArticle(id: String) {
        val sourceUrl = contents.article(id)?.sourceUrl
        val wifiOnly = contents.observeSources().first().find { it.sourceUrl == sourceUrl }?.wifiOnly ?: false
        WorkManager.getInstance(context).enqueueUniqueWork(
            "article-offline-$id",
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<ContentOfflineWorker>()
                .setInputData(androidx.work.workDataOf("article" to id))
                .setConstraints(constraints(wifiOnly)).build(),
        )
    }
    private fun constraints(wifiOnly: Boolean = false) =
        Constraints.Builder().setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true).build()
    companion object {
        const val NAME = "content-and-download-subscriptions"
        private const val SYNC_DEBOUNCE_MS = 10_000L
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ContentSubscriptionModule {
    @Binds
    abstract fun scheduler(impl: ContentSubscriptionRuntime): SubscriptionScheduler
}
