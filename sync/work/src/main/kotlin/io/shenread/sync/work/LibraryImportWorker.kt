package io.shenread.sync.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.Binds
import dagger.Module
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.AssetDownloadScheduler
import io.shenread.core.contracts.repository.LibraryBookResolver
import io.shenread.core.data.repository.BookAssetDownloads
import io.shenread.core.data.repository.RemoteLibraryRepository
import io.shenread.core.domain.usecase.AddSearchHitToShelfUseCase
import io.shenread.core.domain.usecase.FindBookByUrlUseCase
import io.shenread.core.model.book.BookId
import javax.inject.Inject
import javax.inject.Singleton

/** Compatibility shim for WorkManager requests persisted by older versions. */
@HiltWorker
class LibraryImportWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val library: RemoteLibraryRepository,
    private val scheduler: AssetDownloadScheduler,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString(KEY) ?: return Result.failure()
        scheduler.schedule(library.transferId(id), userInitiated = false)
        return Result.success()
    }
    companion object {
        const val KEY = "library-task"
    }
}

class SourceLibraryBookResolver @Inject constructor(
    private val find: FindBookByUrlUseCase,
    private val add: AddSearchHitToShelfUseCase,
) : LibraryBookResolver {
    override suspend fun resolve(url: String): BookId = add(find(url).first(), interactive = false)
    override suspend fun resolveInteractive(url: String): BookId = add(find(url).first())
}

@Module
@InstallIn(SingletonComponent::class)
abstract class LibraryResolverModule {
    @Binds
    abstract fun resolver(impl: SourceLibraryBookResolver): LibraryBookResolver
}

/** Import inputs stay here; the common queue owns execution and persisted controls. */
@Singleton
class LibraryWorkQueue @Inject constructor(
    @ApplicationContext context: Context,
    private val library: RemoteLibraryRepository,
    private val assets: BookAssetDownloads,
    private val scheduler: AssetDownloadScheduler,
) {
    private val work = WorkManager.getInstance(context)
    suspend fun schedule(ids: List<String>) {
        ids.forEach { scheduler.schedule(library.transferId(it)) }
    }
    suspend fun recover() {
        library.allTaskIds().forEach {
            work.cancelUniqueWork("library-$it")
            library.transferId(it)
        }
        assets.recover(userInitiated = false)
    }
    suspend fun cancel(id: String) = assets.cancel(setOf(library.transferId(id)))
    suspend fun pause(id: String) = assets.pause(library.transferId(id))
    suspend fun retry(id: String, encoding: String? = null) {
        library.retry(id, encoding)
        scheduler.schedule(library.transferId(id))
    }
}
