package io.shenread.app

import android.app.Application
import android.content.Context
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.SingletonImageLoader
import dagger.hilt.android.HiltAndroidApp
import io.shenread.core.contracts.repository.BookImageRepository
import io.shenread.core.data.repository.BookReadingBackupRepository
import io.shenread.core.data.repository.BundledSourceInstaller
import io.shenread.core.data.translation.TranslationServiceSettingsStore
import io.shenread.core.ui.component.bookImages
import kotlinx.coroutines.*
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Provider

/**
 * 应用入口。
 *
 * 实现 [Configuration.Provider] 是为了让 WorkManager 用 Hilt 构造 Worker ——
 * 后台下载需要注入 Repository，默认的反射构造拿不到依赖。
 */
@HiltAndroidApp
class ShenReadApplication :
    Application(),
    Configuration.Provider,
    SingletonImageLoader.Factory {

    // Application is instantiated by Android; Hilt supplies fields before onCreate.
    @Suppress("LateinitUsage")
    @Inject
    lateinit var bookImages: Provider<BookImageRepository>

    override fun newImageLoader(context: Context): ImageLoader = ImageLoader.Builder(context)
        .bookImages(bookImages.get()).build()

    // Hilt 在 onCreate 之前完成注入；这里无法用构造注入（Application 由系统实例化）
    @Suppress("LateinitUsage")
    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Suppress("LateinitUsage")
    @Inject
    lateinit var readingBackups: Provider<BookReadingBackupRepository>

    @Suppress("LateinitUsage")
    @Inject
    lateinit var progressSync: Provider<io.shenread.sync.work.ProgressSyncRuntime>

    @Suppress("LateinitUsage")
    @Inject
    lateinit var sourceSubscriptions: Provider<io.shenread.sync.work.SourceSubscriptionRuntime>

    @Suppress("LateinitUsage")
    @Inject
    lateinit var bundledSources: Provider<BundledSourceInstaller>

    @Suppress("LateinitUsage")
    @Inject
    lateinit var contentSubscriptions: Provider<io.shenread.sync.work.ContentSubscriptionRuntime>

    @Suppress("LateinitUsage")
    @Inject
    lateinit var libraryQueue: Provider<io.shenread.sync.work.LibraryWorkQueue>

    @Suppress("LateinitUsage")
    @Inject
    lateinit var translationSettings: Provider<TranslationServiceSettingsStore>

    override fun getWorkManagerConfiguration(): Configuration = Configuration.Builder()
        .setWorkerFactory(workerFactory)
        .build()

    override fun onCreate() {
        super.onCreate()
        // The cover service has its own process and must never recover or initialize the reading database.
        if (getProcessName() != packageName) return
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }
        progressSync.get().start(this)
        sourceSubscriptions.get().start()
        contentSubscriptions.get().start()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching { translationSettings.get().migrateRetiredModels() }
                .onFailure { Timber.e(it, "Translation model cleanup failed") }
            runCatching { libraryQueue.get().recover() }.onFailure { Timber.e(it, "Library task recovery failed") }
            runCatching { readingBackups.get().recover() }.onFailure { Timber.e(it, "Reading backup recovery failed") }
            runCatching { bundledSources.get().installIfPresent() }
                .onFailure { Timber.e(it, "Bundled source installation failed; will retry next launch") }
        }
    }
}
