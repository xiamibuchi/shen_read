package io.shenread.app

import android.provider.Settings
import androidx.test.platform.app.InstrumentationRegistry
import java.io.FileInputStream

/** Test-only setting, always restored even when a rendering assertion fails. */
internal fun withReaderSystemAnimations(action: () -> Unit) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val key = "animator_duration_scale"
    val original = Settings.Global.getString(instrumentation.targetContext.contentResolver, key)
    fun set(value: String) {
        instrumentation.uiAutomation.executeShellCommand("settings put global " + key + " " + value).use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { it.readBytes() }
        }
    }
    set("1")
    try {
        action()
    } finally {
        set(original)
    }
}
