package io.shenread.core.data.dictionary

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.data.BuildConfig
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class OfficialDictionary(val id: String, val name: String)

data class DictionaryOffer(
    val id: String,
    val version: Int,
    val bytes: Long,
    val sha256: String,
    val url: String,
    val fallbackUrl: String? = null,
)

sealed interface DictionaryDownloadProgress {
    data class Receiving(val bytes: Long) : DictionaryDownloadProgress
    data object Installing : DictionaryDownloadProgress
}

data class InstalledDictionary(val id: String, val name: String, val sha256: String, val version: Int? = null) {
    val official get() = version != null
}

@Singleton
class DictionaryStore internal constructor(
    private val context: Context,
    private val client: OkHttpClient,
    mirrorBaseUrl: String = "",
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        context,
        httpClient(),
        BuildConfig.DICTIONARY_MIRROR_BASE_URL,
    )

    private val mirrorBaseUrl = mirrorBaseUrl.trimEnd('/').takeIf(String::isNotBlank)
    private val mirrorCatalogUrl = this.mirrorBaseUrl?.let { "$it/index.json" }
    private val root = File(context.filesDir, "mdict")
    private val registry = AtomicFile(File(root, "installed.json"))
    private val catalog = AtomicFile(File(root, "catalog.json"))
    private val mutex = Mutex()

    suspend fun installed(): List<InstalledDictionary> = onDisk { installedOnDisk() }

    suspend fun offers(refresh: Boolean): List<DictionaryOffer> = withContext(Dispatchers.IO) {
        if (refresh) {
            val (text, offers) = fromSources(mirrorCatalogUrl, CATALOG_URL, ::fetchCatalog)
            mutex.withLock {
                catalog.write(text)
                reconcile(offers)
            }
            offers
        } else {
            mutex.withLock { savedOffers().values.flatten() }
        }
    }

    suspend fun download(
        offer: DictionaryOffer,
        onProgress: (DictionaryDownloadProgress) -> Unit = {},
    ): InstalledDictionary = withContext(Dispatchers.IO) {
        val current = mutex.withLock { savedOffers()[offer.id]?.maxByOrNull { it.version } }
        require(
            current != null && current.version == offer.version && current.sha256 == offer.sha256 &&
                current.bytes == offer.bytes,
        ) {
            "请刷新词典列表后重试"
        }
        val githubAsset = current.url.removePrefix("$RELEASE_URL/")
            .takeIf { it != current.url && '/' !in it }
        val mirrorUrl = mirrorBaseUrl?.let { base -> githubAsset?.let { "$base/$it" } }
        val primary = mirrorUrl ?: current.url
        val fallback = if (mirrorUrl == null) current.fallbackUrl else current.url
        stage { source ->
            val digest = fromSources(primary, fallback) { url ->
                onProgress(DictionaryDownloadProgress.Receiving(0))
                request(url) { body ->
                    val received = copy(body.byteStream(), source, current.bytes) {
                        onProgress(DictionaryDownloadProgress.Receiving(it))
                    }
                    require(received == current.sha256) { "词典下载校验失败" }
                    received
                }
            }
            onProgress(DictionaryDownloadProgress.Installing)
            install(source, digest, current, "")
        }
    }

    suspend fun import(uri: Uri): InstalledDictionary = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val filename = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment?.takeIf { uri.scheme == "file" }.orEmpty()
        require(filename.isEmpty() || filename.endsWith(".mdx", true)) { "请选择 .mdx 词典文件" }
        stage { source ->
            val digest = resolver.openInputStream(uri)?.use { copy(it, source, null) }
                ?: error("无法打开词典文件")
            val official = mutex.withLock {
                savedOffers().values.flatten().firstOrNull { it.sha256 == digest }
            }
            install(source, digest, official, filename.substringBeforeLast('.').take(MAX_NAME))
        }
    }

    suspend fun remove(id: String) = onDisk {
        val installed = readInstalled()
        val selected = installed.firstOrNull { it.id == id }
        if (selected != null) {
            removeLegacy(id)
            writeInstalled(installed.filterNot { it.id == id })
            database(selected.sha256).delete()
        } else {
            removeLegacy(id)
        }
    }

    internal suspend fun <T> withInstalled(query: (List<Pair<InstalledDictionary, File>>) -> T): T = onDisk {
        query(installedOnDisk().map { it to if (it.sha256.isEmpty()) legacy(it.id) else database(it.sha256) })
    }

    private suspend fun install(
        source: File,
        digest: String,
        offer: DictionaryOffer?,
        fallbackName: String,
    ): InstalledDictionary {
        val existing = mutex.withLock { installedOnDisk().firstOrNull { it.sha256 == digest } }
        if (offer == null && existing != null) return existing
        val temporary = File(source.parentFile, "index.sqlite")
        val title = MdxDatabase.build(source, temporary, currentCoroutineContext())
        return mutex.withLock {
            val items = readInstalled()
            val matched = offer ?: savedOffers().values.flatten().firstOrNull { it.sha256 == digest }
            val current = installedOnDisk().firstOrNull { it.id == matched?.id }
            val same = items.firstOrNull { it.sha256 == digest }
            if (matched == null && same != null) return@withLock same
            if (matched != null && current != null) {
                existingVersion(current, matched)?.let { return@withLock it }
            }
            val result = if (matched == null) {
                InstalledDictionary(digest, title.ifBlank { fallbackName.ifBlank { "MDict 词典" } }, digest)
            } else {
                InstalledDictionary(matched.id, officialName(matched.id), digest, matched.version)
            }
            val target = database(digest)
            if (!target.exists()) check(temporary.renameTo(target)) { "无法安装词典" }
            writeInstalled(items.filterNot { it.id == result.id || it.sha256 == digest } + result)
            current?.sha256?.takeIf { it.isNotEmpty() && it != digest }?.let { database(it).delete() }
            result
        }
    }

    private fun existingVersion(current: InstalledDictionary, offer: DictionaryOffer): InstalledDictionary? {
        val installedVersion = checkNotNull(current.version)
        if (installedVersion > offer.version) return current
        if (installedVersion < offer.version || current.sha256.isEmpty()) return null
        require(current.sha256 == offer.sha256) { "相同版本的词典内容不一致" }
        return current
    }

    private fun reconcile(offers: List<DictionaryOffer>) {
        val previous = readInstalled()
        var items = previous
        for ((id, versions) in offers.groupBy { it.id }) {
            val imports = items.filter { !it.official }.associateBy { it.sha256 }
            val matching = versions.filter { imports.containsKey(it.sha256) }
            val candidate = matching.maxByOrNull { it.version } ?: continue
            val current = items.firstOrNull { it.id == id }
            val minimumVersion = current?.version ?: if (legacy(id).isFile) LEGACY_VERSION else 0
            val promoted = if (candidate.version > minimumVersion ||
                (current == null && candidate.version == minimumVersion)
            ) {
                InstalledDictionary(id, officialName(id), candidate.sha256, candidate.version)
            } else {
                current
            }
            val hashes = matching.map { it.sha256 }.toSet()
            items = items.filterNot { it.id == id || it.sha256 in hashes } + listOfNotNull(promoted)
        }
        if (items != previous) {
            writeInstalled(items)
            val kept = items.map { it.sha256 }.toSet()
            previous.filterNot { it.sha256 in kept }.forEach { database(it.sha256).delete() }
        }
    }

    private suspend fun <T> stage(action: suspend (File) -> T): T {
        makeRoot()
        val directory = java.nio.file.Files.createTempDirectory(root.toPath(), ".incoming-").toFile()
        return try {
            action(File(directory, "source.mdx"))
        } finally {
            directory.deleteRecursively()
        }
    }

    private suspend fun copy(
        input: InputStream,
        target: File,
        expected: Long?,
        onBytesCopied: (Long) -> Unit = {},
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val cancellation = currentCoroutineContext()
        DigestInputStream(input, digest).use { stream ->
            target.outputStream().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var size = 0L
                while (true) {
                    cancellation.ensureActive()
                    val count = stream.read(buffer)
                    if (count < 0) break
                    size += count
                    require(size <= (expected ?: MAX_FILE)) { "词典文件过大或长度不符" }
                    output.write(buffer, 0, count)
                    onBytesCopied(size)
                }
                require(size > 0 && (expected == null || size == expected)) { "词典文件长度不符" }
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private suspend fun <T> request(url: String, block: suspend (ResponseBody) -> T): T = coroutineScope {
        val request = Request.Builder().url(url).build()
        require(request.url.isHttps)
        val call = client.newCall(request)
        val cancellation = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            ensureActive()
            call.execute().use { response ->
                if (!response.isSuccessful) throw httpFailure(response.code)
                block(response.body)
            }
        } catch (error: IOException) {
            ensureActive()
            throw error
        } finally {
            cancellation.cancel()
        }
    }

    private suspend fun fetchCatalog(url: String): Pair<String, List<DictionaryOffer>> = request(url) { body ->
        val text = body.source().use { source ->
            require(!source.request(MAX_CATALOG.toLong() + 1))
            source.readUtf8()
        }
        text to parseCatalog(text)
    }

    private suspend fun <T> fromSources(primary: String?, fallback: String?, read: suspend (String) -> T): T {
        val alternative = fallback?.takeUnless { it == primary }
        if (primary == null) return read(checkNotNull(alternative))
        val failure = try {
            return read(primary)
        } catch (error: IOException) {
            error
        } catch (error: IllegalArgumentException) {
            error
        } catch (error: JSONException) {
            error
        }
        currentCoroutineContext().ensureActive()
        if (alternative == null) throw failure
        return read(alternative)
    }

    private fun installedOnDisk(): List<InstalledDictionary> {
        val entries = readInstalled()
        return entries + OFFICIAL.filter { dictionary ->
            entries.none { it.id == dictionary.id } && legacy(dictionary.id).isFile
        }.map { InstalledDictionary(it.id, it.name, "", LEGACY_VERSION) }
    }

    private fun readInstalled(): List<InstalledDictionary> {
        val array = JSONArray(registry.readOrNull() ?: "[]")
        return List(array.length()) { index ->
            val item = array.getJSONObject(index)
            InstalledDictionary(
                item.getString("id"),
                item.getString("name"),
                item.getString("sha256"),
                item.optInt("version").takeIf { it > 0 },
            )
        }
    }

    private fun writeInstalled(entries: List<InstalledDictionary>) {
        val array = JSONArray()
        entries.forEach { item ->
            array.put(
                JSONObject().put("id", item.id).put("name", item.name)
                    .put("sha256", item.sha256).put("version", item.version),
            )
        }
        registry.write(array.toString())
    }

    private fun savedOffers() = catalog.readOrNull()?.let(::parseCatalog).orEmpty().groupBy { it.id }

    private fun database(digest: String): File {
        require(SHA256.matches(digest))
        return File(root, "$digest.sqlite")
    }

    private fun legacy(id: String) = File(context.filesDir, "dictionaries/$id/$LEGACY_VERSION/dictionary.sqlite")

    private fun removeLegacy(id: String) {
        if (OFFICIAL.none { it.id == id }) return
        val file = legacy(id)
        check(!file.exists() || file.delete()) { "无法移除旧词典" }
        File(file.parentFile, "dictionary.sha256").delete()
    }

    private suspend inline fun <T> onDisk(crossinline block: () -> T): T =
        withContext(Dispatchers.IO) { mutex.withLock { block() } }

    private fun makeRoot() = check(root.isDirectory || root.mkdirs() || root.isDirectory)

    private fun AtomicFile.readOrNull(): String? = try {
        openRead().bufferedReader().use { it.readText() }
    } catch (_: java.io.FileNotFoundException) {
        null
    }

    private fun AtomicFile.write(text: String) {
        makeRoot()
        val stream = startWrite()
        try {
            stream.write(text.toByteArray(Charsets.UTF_8))
            finishWrite(stream)
        } catch (error: java.io.IOException) {
            failWrite(stream)
            throw error
        }
    }

    companion object {
        val OFFICIAL = listOf(
            OfficialDictionary("zh-zh", "汉汉"),
            OfficialDictionary("zh-en", "汉英"),
            OfficialDictionary("en-zh", "英汉"),
        )
        private const val RELEASE_URL = "https://github.com/xiamibuchi/shen_read/releases/download/dictionaries"
        private const val CATALOG_URL = "$RELEASE_URL/index.json"
        private const val MAX_CATALOG = 64 * 1024
        private const val MAX_CATALOG_ENTRIES = 150
        private const val MAX_FILE = 512L * 1024 * 1024
        private const val MAX_NAME = 200
        private const val LEGACY_VERSION = 4
        private val SHA256 = Regex("[0-9a-f]{64}")

        internal fun httpClient(): OkHttpClient = OkHttpClient.Builder()
            .retryOnConnectionFailure(false)
            .followSslRedirects(false)
            .callTimeout(3, TimeUnit.MINUTES)
            .addNetworkInterceptor { chain ->
                val response = chain.proceed(chain.request())
                if (!response.isSuccessful && !response.isRedirect) {
                    // OkHttp can resend some non-success responses even with connection retries disabled.
                    response.use { throw httpFailure(it.code) }
                }
                response
            }
            .build()

        private fun httpFailure(code: Int) = IOException("词典服务器返回 HTTP $code")

        internal fun parseCatalog(text: String): List<DictionaryOffer> {
            val index = JSONObject(text)
            require(index.getInt("formatVersion") == 1)
            val entries = index.getJSONArray("dictionaries")
            require(entries.length() in OFFICIAL.size..MAX_CATALOG_ENTRIES)
            val offers = List(entries.length()) { i ->
                val row = entries.getJSONObject(i)
                DictionaryOffer(
                    row.getString("id"),
                    row.getInt("version"),
                    row.getLong("bytes"),
                    row.getString("sha256"),
                    row.getString("url"),
                    row.optString("fallbackUrl").takeIf(String::isNotBlank),
                ).also {
                    require(it.version > 0 && it.bytes in 1..MAX_FILE && SHA256.matches(it.sha256))
                    require(isHttps(it.url) && (it.fallbackUrl == null || isHttps(it.fallbackUrl)))
                }
            }
            require(offers.map { it.id to it.version }.distinct().size == offers.size)
            require(offers.map { it.sha256 }.distinct().size == offers.size)
            require(offers.map { it.id }.toSet() == OFFICIAL.map { it.id }.toSet())
            return offers
        }

        private fun officialName(id: String) = OFFICIAL.first { it.id == id }.name

        private fun isHttps(url: String): Boolean = url.toHttpUrlOrNull()?.let {
            it.isHttps && it.username.isEmpty() && it.password.isEmpty()
        } == true
    }
}
