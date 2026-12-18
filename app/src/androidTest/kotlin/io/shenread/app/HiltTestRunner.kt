package io.shenread.app

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import androidx.hilt.work.HiltWorkerFactory
import androidx.test.runner.AndroidJUnitRunner
import androidx.work.Configuration
import androidx.work.WorkManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.components.SingletonComponent

class HiltTestRunner : AndroidJUnitRunner() {
    override fun newApplication(cl: ClassLoader, className: String, context: Context): Application =
        super.newApplication(cl, HiltTestApplication::class.java.name, context)

    override fun onException(obj: Any, e: Throwable): Boolean {
        // Android may send BOOT_COMPLETED when instrumentation unstops the package, before
        // HiltAndroidRule owns a component. This system broadcast is outside the test lifecycle.
        val earlyRecovery = obj.javaClass.name == "io.shenread.sync.work.AssetDownloadRecoveryReceiver" &&
            e is IllegalStateException &&
            e.message == "The component was not created. Check that you have added the HiltAndroidRule."
        if (earlyRecovery && targetContext.applicationContext is HiltTestApplication) {
            // ActivityThread has already acknowledged this failed broadcast before calling us.
            // Detach the pending result so its normal completion path cannot acknowledge it twice.
            (obj as BroadcastReceiver).goAsync()
            android.util.Log.i(
                "HiltTestRunner",
                "Ignoring recovery broadcast outside the Hilt test component lifecycle",
            )
            return true
        }
        return super.onException(obj, e)
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface TestWorkDependencies {
    fun workers(): HiltWorkerFactory
}

/** HiltTestApplication replaces the production Application and its WorkManager configuration. */
fun initializeTestWorkManager(context: Context) {
    try {
        WorkManager.getInstance(context)
    } catch (_: IllegalStateException) {
        val factory = EntryPointAccessors.fromApplication(context, TestWorkDependencies::class.java).workers()
        WorkManager.initialize(context, Configuration.Builder().setWorkerFactory(factory).build())
    }
}
