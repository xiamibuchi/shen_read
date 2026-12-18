package io.shenread.core.data.localbook

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.os.Process
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch

/** Native-style blocking work exists only in the test APK and a separate process. */
class BlockingCoverDecodeService : CoverDecodeService() {
    override suspend fun artwork(source: File, pdf: Boolean): ByteArray? = when (source.readText()) {
        "hang" -> {
            CountDownLatch(1).await()
            null
        }

        "crash" -> {
            Process.killProcess(Process.myPid())
            null
        }

        else -> "cover".toByteArray()
    }
}

class RemoteCoverDecoderTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun decoder() = RemoteCoverDecoder(context, ComponentName(context, BlockingCoverDecodeService::class.java))

    @Test fun fiveSecondTimeoutKillsAndRestartsProcessAndNextImportStillGetsCover() = runBlocking {
        val client = decoder()
        val directory = File(context.cacheDir, "remote-cover-${UUID.randomUUID()}").apply { mkdirs() }
        val source = File(directory, "source").apply { writeText("hang") }
        try {
            val oldPid = withTimeout(10_000) { client.processId() }
            assertNotEquals(Process.myPid(), oldPid)
            val started = SystemClock.elapsedRealtime()
            withTimeout(10_000) { LocalPublicationCovers.attempt(directory, source, false, client) }
            assertTrue(SystemClock.elapsedRealtime() - started >= 4_500)
            assertEquals("absent", File(directory, "cover-v1.state").readText())
            val newPid = withTimeout(10_000) { client.processId() }
            assertNotEquals(oldPid, newPid)
            withTimeout(5_000) {
                while (context.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty()
                        .any { it.pid == oldPid }
                ) {
                    delay(20)
                }
            }
            source.writeText("normal")
            assertArrayEquals("cover".toByteArray(), withTimeout(10_000) { client.decode(source, false) })
            assertEquals(newPid, client.processId())
            assertFalse(LocalPublicationCovers.file(directory).exists())
            assertTrue(context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("cover-result-") })
        } finally {
            client.close()
            directory.deleteRecursively()
        }
    }

    @Test fun processCrashReleasesRequestAndNextDecodeRestartsNormally() = runBlocking {
        val client = decoder()
        val source = File(context.cacheDir, "crash-cover-${UUID.randomUUID()}").apply { writeText("crash") }
        try {
            val pid = withTimeout(10_000) { client.processId() }
            val failure = runCatching { withTimeout(10_000) { client.decode(source, true) } }.exceptionOrNull()
            assertTrue(failure is IOException)
            source.writeText("normal")
            assertArrayEquals("cover".toByteArray(), withTimeout(10_000) { client.decode(source, true) })
            assertNotEquals(pid, client.processId())
        } finally {
            client.close()
            source.delete()
        }
    }

    @Test fun cancellingImportKillsWorkerWithoutWaitingForBlockedDecode() = runBlocking {
        val client = decoder()
        val source = File(context.cacheDir, "cancel-cover-${UUID.randomUUID()}").apply { writeText("hang") }
        try {
            val pid = withTimeout(10_000) { client.processId() }
            val importing = async(Dispatchers.IO) { client.decode(source, false) }
            delay(200)
            withTimeout(2_000) { importing.cancelAndJoin() }
            assertTrue(importing.isCancelled)
            source.writeText("normal")
            assertArrayEquals("cover".toByteArray(), withTimeout(10_000) { client.decode(source, false) })
            assertNotEquals(pid, client.processId())
        } finally {
            client.close()
            source.delete()
        }
    }
}
