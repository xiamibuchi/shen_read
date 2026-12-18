package io.shenread.core.data.repository

import android.content.Context
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.database.ShenReadDatabase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Installs an optional packaged source collection once, without replacing local rules or undoing deletions. */
@Singleton
class BundledSourceInstaller @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: ShenReadDatabase,
    private val imports: SourceImportManager,
    @IoDispatcher private val dispatcher: CoroutineDispatcher,
) {
    suspend fun installIfPresent() = withContext(dispatcher) {
        val installed = File(context.noBackupFilesDir, "bundled-sources/installed")
        if (installed.exists() || "bundled-sources.json" !in context.assets.list("sources").orEmpty()) {
            return@withContext
        }
        val json = context.assets.open("sources/bundled-sources.json")
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        install(json)
        check(installed.parentFile?.mkdirs() == true || installed.parentFile?.isDirectory == true)
        installed.writeText("1", Charsets.UTF_8)
    }

    internal suspend fun install(json: String) = database.withTransaction {
        val items = imports.preview(json)
        require(items.none { it.error != null }) { "内置书源包含无效条目" }
        val missing = items.filter { it.original == null }.map { it.index }.toSet()
        if (missing.isNotEmpty()) {
            val result = imports.commit(items, missing, SourceImportOptions())
            check(result.failures.isEmpty() && result.skipped == 0 && result.imported == missing.size) {
                "内置书源导入不完整"
            }
        }
    }
}
