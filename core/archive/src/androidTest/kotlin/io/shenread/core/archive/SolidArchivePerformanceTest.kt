@file:Suppress("MagicNumber")

package io.shenread.core.archive

import android.os.Debug
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.OutputStream

class SolidArchivePerformanceTest {
    @Test fun randomAndAdjacentJumpsThrough32MiBSolidBlock() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("readerPerformance") == "true")
        val file = File(instrumentation.targetContext.cacheDir, "reader-stress-solid.7z")
        try {
            val external = InstrumentationRegistry.getArguments().getString("stressArchivePath")
            val source = if (external == null) {
                instrumentation.context.assets.open("archive-fixtures/stress-solid.7z")
            } else {
                File(external).inputStream()
            }
            source.use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            val engine = ArchiveEngines.create()
            val entries = engine.inspect(file) {}
            assertEquals(128, entries.size)
            val sequence = listOf(120, 121, 2, 3, 124, 125, 0, 1, 126, 127)
            val rows = JSONArray()
            for (reuse in listOf(false, true)) {
                engine.openExtraction(file).use { cursor ->
                    val timings = JSONArray()
                    val memories = JSONArray()
                    for (index in sequence) {
                        var written = 0L
                        val sink = object : OutputStream() {
                            override fun write(value: Int) {
                                written++
                            }
                            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                                written += length
                            }
                        }
                        val start = SystemClock.elapsedRealtime()
                        if (reuse) {
                            cursor.extract(entries[index], sink) {
                            }
                        } else {
                            engine.extract(file, entries[index], sink) {}
                        }
                        timings.put(SystemClock.elapsedRealtime() - start)
                        assertEquals(entries[index].size, written)
                        memories.put(Debug.getPss() / 1024.0)
                    }
                    rows.put(JSONObject().put("reuseCursor", reuse).put("jumpMs", timings).put("appPssMiB", memories))
                }
            }
            val result = JSONObject().put("compressedBytes", file.length()).put(
                "expandedBytes",
                entries.sumOf {
                    it.size
                },
            )
                .put("sequence", JSONArray(sequence)).put("measurements", rows)
            engine.openExtraction(file).use { cursor ->
                var checks = 0
                org.junit.Assert.assertThrows(java.util.concurrent.CancellationException::class.java) {
                    cursor.extract(
                        entries.last(),
                        object : OutputStream() {
                            override fun write(value: Int) {}
                        },
                    ) {
                        if (++checks > 20) throw java.util.concurrent.CancellationException()
                    }
                }
                var recovered = 0L
                cursor.extract(
                    entries.first(),
                    object : OutputStream() {
                        override fun write(value: Int) {
                            recovered++
                        }
                        override fun write(bytes: ByteArray, offset: Int, length: Int) {
                            recovered += length
                        }
                    },
                ) {}
                assertEquals(entries.first().size, recovered)
            }
            File(instrumentation.targetContext.cacheDir, "reader-solid-archive.json").writeText(result.toString(2))
        } finally {
            file.delete()
        }
    }
}
