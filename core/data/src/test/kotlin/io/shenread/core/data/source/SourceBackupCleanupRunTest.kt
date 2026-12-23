package io.shenread.core.data.source

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.mockk.mockk
import io.shenread.core.data.repository.RoomBookSourceRepository
import io.shenread.core.data.repository.SourceDiagnosticsRepository
import io.shenread.core.model.source.BookSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicInteger

/** Opt-in entry point for tools/clean-book-sources.ps1. */
class SourceBackupCleanupRunTest {
    private val gson = Gson()
    private val pretty = GsonBuilder().setPrettyPrinting().create()

    private data class Candidate(val node: JsonObject, val source: BookSource, val fingerprint: String)

    @Test
    fun cleanup() = runBlocking {
        val input = System.getenv("SOURCE_CLEANUP_INPUT")?.let(Path::of) ?: return@runBlocking
        val directory = Path.of(requireNotNull(System.getenv("SOURCE_CLEANUP_OUTPUT")))
        val cleaned = directory.resolve("cleaned-sources.json")
        val addresses = directory.resolve("checked-addresses.txt")
        val report = directory.resolve("validation.jsonl")
        val summary = directory.resolve("summary.json")
        val outputPaths = listOf(cleaned, addresses, report, summary)
        val prior = System.getenv("SOURCE_CLEANUP_SKIP_FROM")?.let(Path::of)
        require(outputPaths.none { sameFile(it, input) || (prior != null && sameFile(it, prior)) }) {
            "输出文件不能覆盖原备份或用于排除的地址清单"
        }
        val excluded = prior?.let {
            Files.readAllLines(it).map(String::trim).filter(String::isNotBlank).toSet()
        }.orEmpty()
        val inputRows = inputRows(input)
        val candidates = inputRows.mapNotNull(::candidate).groupBy { it.source.url }
        require(candidates.isNotEmpty() || inputRows.isEmpty) { "没有找到带地址和名称的书源" }
        Files.createDirectories(directory)
        val done = readReport(report)
        val workers = System.getenv("SOURCE_CLEANUP_WORKERS")?.toIntOrNull()?.coerceIn(1, 32) ?: 12
        val seconds = System.getenv("SOURCE_CLEANUP_TIMEOUT")?.toLongOrNull()?.coerceIn(3, 120) ?: 8L
        val options = SourceCheckOptions(timeoutSeconds = seconds, cleanup = true)
        val diagnostics = SourceDiagnosticsRepository(
            mockk(),
            OkHttpHostServices(seconds, null),
            null,
            SourceRateLimiter(),
            Dispatchers.IO,
        )
        val selected = mutableListOf<Pair<Candidate, SourceCheckResult>>()
        val counter = AtomicInteger()
        val targets = candidates.filterKeys { it !in excluded }
        Files.newBufferedWriter(
            report,
            java.nio.file.StandardOpenOption.CREATE,
            java.nio.file.StandardOpenOption.APPEND,
        )
            .use { journal ->
                val dispatcher = Dispatchers.IO.limitedParallelism(workers)
                targets.values.chunked(workers * 2).forEach { batch ->
                    selected += batch.map { copies ->
                        async(dispatcher) {
                            val checked = choose(copies, done) { candidate ->
                                val result = diagnostics.checkDefinition(candidate.source, options)
                                synchronized(journal) {
                                    journal.newLine()
                                    journal.write(gson.toJson(result))
                                    journal.flush()
                                }
                                result
                            }
                            val count = counter.incrementAndGet()
                            if (count % 25 == 0 || count == targets.size) println("CLEANUP $count/${targets.size}")
                            checked
                        }
                    }.awaitAll()
                }
            }
        val passed = JsonArray()
        selected.filter { (_, result) -> result.verdict == SourceCleanupVerdict.USABLE }
            .forEach { (entry, _) -> passed.add(entry.node) }
        publish(cleaned, pretty.toJson(passed) + "\n")
        val checkedUrls = (excluded + selected.map { it.first.source.url }).sorted()
        publish(addresses, checkedUrls.joinToString("\n", postfix = if (checkedUrls.isEmpty()) "" else "\n"))
        val countsByType = selected.groupBy { it.first.source.type }
            .mapValues { (_, row) -> row.groupingBy { it.second.verdict }.eachCount() }
        val stats = mapOf(
            "input" to inputRows.size(),
            "addresses" to candidates.size,
            "duplicates" to candidates.values.sumOf { it.size - 1 },
            "malformed" to inputRows.size() - candidates.values.sumOf { it.size },
            "skippedPreviouslyChecked" to candidates.keys.count { it in excluded },
            "valid" to passed.size(),
            "invalid" to selected.count { it.second.verdict == SourceCleanupVerdict.UNUSABLE },
            "review" to selected.count { it.second.verdict == SourceCleanupVerdict.REVIEW },
            "byType" to countsByType,
        )
        publish(summary, pretty.toJson(stats) + "\n")
        println("CLEANUP ${gson.toJson(stats)}")
    }

    private suspend fun choose(
        copies: List<Candidate>,
        done: Map<Pair<String, String?>, SourceCheckResult>,
        inspect: suspend (Candidate) -> SourceCheckResult,
    ): Pair<Candidate, SourceCheckResult> {
        var selected: Pair<Candidate, SourceCheckResult>? = null
        for (copy in copies.distinctBy { it.fingerprint }) {
            val result = done[copy.source.url to copy.fingerprint] ?: inspect(copy)
            if (result.verdict == SourceCleanupVerdict.USABLE) return copy to result
            if (selected == null || selected.second.verdict == SourceCleanupVerdict.UNUSABLE) selected = copy to result
        }
        return requireNotNull(selected)
    }

    private fun inputRows(path: Path): JsonArray {
        val root = Files.newBufferedReader(path).use { reader ->
            reader.mark(1)
            if (reader.read() != BYTE_ORDER_MARK) reader.reset()
            JsonParser.parseReader(reader)
        }
        return when {
            root.isJsonArray -> root.asJsonArray

            root.isJsonObject && root.asJsonObject["bookSources"]?.isJsonArray == true ->
                root.asJsonObject.getAsJsonArray("bookSources")

            else -> error("请输入书源 JSON 数组或含 bookSources 数组的备份")
        }
    }

    private fun candidate(value: com.google.gson.JsonElement): Candidate? {
        if (!value.isJsonObject) return null
        val copy = value.asJsonObject.deepCopy()
        val url = copy["bookSourceUrl"]?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
        if (url.isEmpty()) return null
        copy.addProperty("bookSourceUrl", url)
        return runCatching {
            val source = RoomBookSourceRepository.parseSourceDefinition(copy.toString())
            Candidate(copy, source, sourceCheckFingerprint(source))
        }.getOrNull()
    }

    private fun readReport(path: Path): Map<Pair<String, String?>, SourceCheckResult> {
        if (!Files.isRegularFile(path)) return emptyMap()
        return Files.newBufferedReader(path).useLines { rows ->
            rows.filter(String::isNotBlank).mapNotNull { line ->
                runCatching { gson.fromJson(line, SourceCheckResult::class.java) }.getOrNull()
            }.filter { it.verdict != null && it.sourceFingerprint != null }
                .associateBy { it.url to it.sourceFingerprint }
        }
    }

    private fun sameFile(first: Path, second: Path): Boolean =
        first.toAbsolutePath().normalize() == second.toAbsolutePath().normalize() ||
            (Files.exists(first) && Files.exists(second) && Files.isSameFile(first, second))

    private fun publish(path: Path, content: String) {
        val pending = Files.createTempFile(path.parent, path.fileName.toString(), ".pending")
        try {
            Files.writeString(pending, content)
            Files.move(pending, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(pending)
        }
    }

    private companion object {
        const val BYTE_ORDER_MARK = 0xFEFF
    }
}

