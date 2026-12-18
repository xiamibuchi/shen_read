package io.shenread.sync.work

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import io.shenread.core.contracts.source.RemoteSourceFetcher
import io.shenread.core.data.repository.RoomBookSourceRepository
import io.shenread.core.data.repository.SourceImportManager
import io.shenread.core.data.repository.SourceSubscriptionAutoMerger
import io.shenread.core.data.repository.SourceSubscriptionRepository
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.datastore.SourceSubscriptionStore
import io.shenread.core.model.source.SourceSubscriptionAutoSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SourceSubscriptionWorkerTest {
    @Test fun workerAppliesSafeUpdatesAndRuntimeRestoresOneScheduleThenCancelsIt() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
        val store = SourceSubscriptionStore(context)
        val previous = store.json.first()
        val previousSettings = store.autoSettings.first()
        val sources = RoomBookSourceRepository(db.bookSourceDao(), Dispatchers.IO)
        val remote = object : RemoteSourceFetcher {
            override suspend fun fetch(url: String) = """{
                "bookSourceUrl":"https://worker-source.test","bookSourceName":"后台工作验收",
                "ruleContent":{"content":"text"}
            }"""
        }
        val importer = SourceImportManager(db, sources, Dispatchers.IO)
        val repo = SourceSubscriptionRepository(
            store,
            sources,
            remote,
            SourceSubscriptionAutoMerger(sources, importer, db),
        )
        val factory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters,
            ): ListenableWorker? = if (workerClassName == SourceSubscriptionWorker::class.java.name) {
                SourceSubscriptionWorker(appContext, workerParameters, repo)
            } else {
                null
            }
        }
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setWorkerFactory(factory).setExecutor(SynchronousExecutor()).build(),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            store.update { "[]" }
            repo.save("后台工作验收", "https://subscription.test/worker.json")
            repo.saveAutoSettings(SourceSubscriptionAutoSettings(enabled = true, intervalHours = 12))
            val worker = TestListenableWorkerBuilder<SourceSubscriptionWorker>(context)
                .setWorkerFactory(factory).build()
            val outcome = worker.doWork()
            assertTrue(outcome is ListenableWorker.Result.Success)
            val output = (outcome as ListenableWorker.Result.Success).outputData
            assertEquals(1, output.getInt("checked", -1))
            assertEquals(0, output.getInt("failed", -1))
            assertEquals("text", sources.getSource("https://worker-source.test")!!.ruleContent!!.content)
            val restored = SourceSubscriptionRepository(
                SourceSubscriptionStore(context),
                sources,
                remote,
                SourceSubscriptionAutoMerger(sources, importer, db),
            )
            verifyRestoredSchedule(context, restored, scope)
        } finally {
            scope.cancel()
            WorkManager.getInstance(context).cancelUniqueWork(SourceSubscriptionRuntime.WORK_NAME).result.get()
            store.update { previous }
            store.saveAutoSettings(previousSettings)
            db.close()
        }
    }

    private suspend fun verifyRestoredSchedule(
        context: Context,
        repo: SourceSubscriptionRepository,
        scope: CoroutineScope,
    ) {
        SourceSubscriptionRuntime(context, repo, scope).start()
        val manager = WorkManager.getInstance(context)
        withTimeout(TEST_TIMEOUT_MS) {
            while (manager.getWorkInfosForUniqueWork(SourceSubscriptionRuntime.WORK_NAME).get()
                    .none { !it.state.isFinished }
            ) {
                delay(POLL_MS)
            }
        }
        val active = manager.getWorkInfosForUniqueWork(SourceSubscriptionRuntime.WORK_NAME).get()
            .single { !it.state.isFinished }
        assertEquals(NetworkType.UNMETERED, active.constraints.requiredNetworkType)
        assertEquals(java.util.concurrent.TimeUnit.HOURS.toMillis(12), active.periodicityInfo!!.repeatIntervalMillis)
        repo.saveAutoSettings(SourceSubscriptionAutoSettings(enabled = true, intervalHours = 6, wifiOnly = false))
        val updatedInterval = java.util.concurrent.TimeUnit.HOURS.toMillis(6)
        withTimeout(TEST_TIMEOUT_MS) {
            while (manager.getWorkInfosForUniqueWork(SourceSubscriptionRuntime.WORK_NAME).get().none {
                    !it.state.isFinished && it.periodicityInfo?.repeatIntervalMillis == updatedInterval &&
                        it.constraints.requiredNetworkType == NetworkType.CONNECTED
                }
            ) {
                delay(POLL_MS)
            }
        }
        val updated = manager.getWorkInfosForUniqueWork(SourceSubscriptionRuntime.WORK_NAME).get()
            .single { !it.state.isFinished }
        assertEquals(active.id, updated.id)
        repo.saveAutoSettings(SourceSubscriptionAutoSettings())
        withTimeout(TEST_TIMEOUT_MS) {
            while (manager.getWorkInfosForUniqueWork(SourceSubscriptionRuntime.WORK_NAME).get()
                    .any { !it.state.isFinished }
            ) {
                delay(POLL_MS)
            }
        }
    }
    private companion object {
        const val TEST_TIMEOUT_MS = 5000L
        const val POLL_MS = 20L
    }
}
