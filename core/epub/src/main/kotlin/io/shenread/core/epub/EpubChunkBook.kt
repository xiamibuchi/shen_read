@file:OptIn(org.readium.r2.shared.InternalReadiumApi::class)

package io.shenread.core.epub

import io.shenread.core.model.book.EpubLocation
import org.readium.r2.shared.publication.Href
import org.readium.r2.shared.publication.Layout
import org.readium.r2.shared.publication.Manifest
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.data.Container
import org.readium.r2.shared.util.file.FileResource
import org.readium.r2.shared.util.resource.Resource
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.URI
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Disk-backed, replaceable render adapter. It never replaces the immutable original or app locators. */
internal const val EPUB_CHUNK_CACHE_VERSION = "epub-chunks-v3"
internal const val EPUB_CHUNK_INDEX_VERSION = 1

internal class EpubChunkBook(cacheRoot: File, private val source: File, private val check: () -> Unit) {
    private val root = File(cacheRoot, EPUB_CHUNK_CACHE_VERSION)
    private val directory =
        File(
            root,
            readingOwnerPrefix(requireNotNull(source.absoluteFile.parentFile).path) +
                digest(source.absolutePath + ":" + source.length() + ":" + source.lastModified()),
        )
    private val chapters = mutableMapOf<String, EpubChunkIndex>()
    private val rendered = mutableMapOf<String, Pair<EpubChunkIndex, Int>>()
    private var closed = false
    private var cachedBytes = 0L
    val active: Boolean get() = chapters.isNotEmpty()

    init {
        synchronized(LOCK) { leases[directory.absolutePath] = (leases[directory.absolutePath] ?: 0) + 1 }
    }

    fun transform(manifest: Manifest): Manifest = synchronized(LOCK) {
        if (manifest.readingOrder.any { it.href.toString() in rendered }) return@synchronized manifest
        if (manifest.metadata.layout == Layout.FIXED) return@synchronized manifest
        restorePlan(manifest)?.let {
            io.shenread.core.common.performance.ReaderPerformanceTrace.mark("epub.chunks.plan.hit")
            return@synchronized it
        }
        io.shenread.core.common.performance.ReaderPerformanceTrace.mark("epub.chunks.plan.miss")
        ZipFile(source).use { zip ->
            val styles = EpubChunkStyles(zip)
            val order = manifest.readingOrder.flatMapIndexed { index, link ->
                check()
                val href = link.href.toString()
                val path = runCatching { URI(href).path?.removePrefix("/") }.getOrNull()
                val entry = path?.let(zip::getEntry)
                if (entry == null || entry.size < MIN_RESOURCE_BYTES ||
                    link.mediaType?.toString() !in HTML_TYPES
                ) {
                    return@flatMapIndexed listOf(link)
                }
                val chunk = cached(index, href) { folder ->
                    zip.getInputStream(entry).use { input ->
                        EpubChunkDocument(
                            folder,
                            "part",
                            check,
                            allowHead = { styles.safeHead(it, href) },
                            maxWrittenBytes = (MAX_BOOK_BYTES - cachedBytes).coerceAtLeast(0),
                        )
                            .split(reader(input), href)
                    }
                } ?: return@flatMapIndexed listOf(link)
                chapters[href] = chunk
                chunk.renderHrefs.mapIndexed { part, target ->
                    rendered[target] = chunk to part
                    link.copy(href = Href(requireNotNull(Url(target))))
                }
            }
            directory.setLastModified(System.currentTimeMillis())
            EpubCacheMaintenance.shared.request(root, clean = { prune(root) })
            savePlan(manifest)
            manifest.copy(
                readingOrder = order,
                resources = manifest.resources + manifest.readingOrder.filter { it.href.toString() in chapters },
            )
        }
    }

    /** Small persisted plan also records books with no large resources, avoiding a second ZIP scan. */
    private fun planFingerprint(manifest: Manifest): String = digest(
        "$EPUB_CHUNK_INDEX_VERSION:" + manifest.readingOrder.joinToString("\u0000") {
            it.href.toString() + "\u0001" + it.mediaType.toString()
        },
    )

    private fun restorePlan(manifest: Manifest): Manifest? {
        val file = File(directory, "plan.bin")
        if (!file.isFile || file.length() > MAX_INDEX_BYTES) return null
        val restored = linkedMapOf<String, EpubChunkIndex>()
        var bytes = 0L
        try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                require(input.readInt() == 1 && input.readUTF() == planFingerprint(manifest))
                val count = input.readInt()
                require(count in 0..manifest.readingOrder.size)
                repeat(count) {
                    check()
                    val index = input.readInt()
                    require(index in manifest.readingOrder.indices)
                    val href = manifest.readingOrder[index].href.toString()
                    require(href !in restored)
                    val folder = File(directory, "resource-$index")
                    val chunk = requireNotNull(readIndex(folder, href))
                    bytes +=
                        chunk.parts.sumOf { File(folder, it.fileName).length() } + File(folder, "index.bin").length()
                    require(bytes <= MAX_BOOK_BYTES)
                    restored[href] = chunk
                }
                require(input.read() == -1)
            }
        } catch (_: IOException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
        cachedBytes = bytes
        chapters.putAll(restored)
        val order = manifest.readingOrder.flatMap { link ->
            val chunk = restored[link.href.toString()] ?: return@flatMap listOf(link)
            chunk.renderHrefs.mapIndexed { part, target ->
                rendered[target] = chunk to part
                link.copy(href = Href(requireNotNull(Url(target))))
            }
        }
        directory.setLastModified(System.currentTimeMillis())
        EpubCacheMaintenance.shared.request(root, clean = { prune(root) })
        return manifest.copy(
            readingOrder = order,
            resources = manifest.resources + manifest.readingOrder.filter { it.href.toString() in chapters },
        )
    }

    private fun savePlan(manifest: Manifest) {
        // Optional acceleration: the existing indices remain the source of truth if this write fails.
        try {
            if (!directory.isDirectory && !directory.mkdirs()) return
            val file = File(directory, "plan.tmp")
            DataOutputStream(file.outputStream().buffered()).use { output ->
                output.writeInt(1)
                output.writeUTF(planFingerprint(manifest))
                val indices = manifest.readingOrder.withIndex().filter { it.value.href.toString() in chapters }
                output.writeInt(indices.size)
                indices.forEach { output.writeInt(it.index) }
            }
            java.nio.file.Files.move(
                file.toPath(),
                File(directory, "plan.bin").toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: IOException) {
            // Reading proceeds with the freshly prepared plan.
        } catch (_: SecurityException) {
            // Same policy as other disposable caches.
        }
    }

    fun render(location: EpubLocation): EpubLocation {
        val normalized = location.copy(
            href = location.href.substringBefore('#'),
            fragments = location.fragments.ifEmpty {
                listOfNotNull(location.href.substringAfter('#', "").takeIf { it.isNotEmpty() })
            },
        )
        return chapters[normalized.href]?.render(normalized) ?: normalized
    }

    fun original(location: EpubLocation): EpubLocation =
        rendered[location.href.substringBefore('#')]?.let { (index, part) ->
            index.original(location, part)
        } ?: location

    fun originalHref(href: String): String {
        val fragment = href.substringAfter('#', "")
        val base = href.substringBefore('#').removePrefix(PACKAGE_BASE_HREF)
        val original = rendered[base]?.first?.href ?: base
        return original + if (fragment.isEmpty()) "" else "#" + fragment
    }

    fun noteHref(href: String): String {
        val original = originalHref(href)
        val base = original.substringBefore('#')
        val fragment = original.substringAfter('#', "")
        if (fragment.isEmpty()) return original
        return render(EpubLocation(base, fragments = listOf(fragment))).href + "#" + fragment
    }

    fun searchIndex(href: String): EpubChunkIndex? = chapters[href.substringBefore('#')]

    fun wrap(delegate: Container<Resource>): Container<Resource> = object : Container<Resource> {
        override val entries: Set<Url> get() = delegate.entries + rendered.keys.mapNotNull { Url(it) }
        override fun get(url: Url): Resource? {
            val path = url.toString().removePrefix(PACKAGE_BASE_HREF).removePrefix("/").substringBefore('#')
            return rendered[path]?.let { (index, part) ->
                FileResource(File(index.directory, index.parts[part].fileName))
            } ?: delegate[url]
        }
        override fun close() = delegate.close()
    }

    /** Caller schedules this on IO; leased caches are never evicted out from under an active navigator. */
    fun release() = synchronized(LOCK) {
        if (!closed) {
            closed = true
            val key = directory.absolutePath
            val remaining = (leases[key] ?: 1) - 1
            if (remaining > 0) leases[key] = remaining else leases.remove(key)
            if (remaining <= 0 && discarded.remove(key)) directory.deleteRecursively()
        }
    }

    private fun cached(index: Int, href: String, create: (File) -> EpubChunkIndex?): EpubChunkIndex? {
        val folder = File(directory, "resource-" + index)
        if (File(folder, "whole").isFile) return null
        readIndex(folder, href)?.let {
            val bytes =
                it.parts.sumOf { part -> File(folder, part.fileName).length() } + File(folder, "index.bin").length()
            if (bytes > MAX_BOOK_BYTES - cachedBytes) return null
            cachedBytes += bytes
            return it
        }
        if (cachedBytes >= MAX_BOOK_BYTES) return null
        folder.deleteRecursively()
        check(folder.mkdirs()) { "无法创建 EPUB 分块缓存，请清理空间后重试" }
        var complete = false
        try {
            var plan = try {
                create(folder)
            } catch (_: IllegalArgumentException) {
                // Oversized indivisible blocks retain the original renderer, rather than corrupting layout.
                null
            }
            if (plan != null) {
                writeIndex(plan)
                if (File(folder, "index.bin").length() > MAX_INDEX_BYTES ||
                    folderSize(folder) > MAX_BOOK_BYTES - cachedBytes
                ) {
                    plan = null
                }
            }
            if (plan == null) {
                folder.listFiles()?.forEach { it.delete() }
                File(folder, "whole").writeText("")
            }
            val bytes = folderSize(folder)
            cachedBytes += bytes
            EpubCacheMaintenance.shared.request(root, bytes, clean = { prune(root) })
            complete = true
            return plan
        } finally {
            if (!complete) folder.deleteRecursively()
        }
    }

    private fun writeIndex(index: EpubChunkIndex) {
        DataOutputStream(File(index.directory, "index.bin").outputStream().buffered()).use { output ->
            output.writeInt(EPUB_CHUNK_INDEX_VERSION)
            output.writeUTF(index.href)
            output.writeUTF(index.prefix)
            output.writeInt(index.nodes.size)
            index.nodes.forEach { node ->
                output.writeUTF(node.selector)
                output.writeUTF(node.id)
                output.writeInt(node.end)
                output.writeBoolean(node.generated)
            }
            output.writeInt(index.parts.size)
            index.parts.forEach { part ->
                output.writeUTF(part.fileName)
                output.writeInt(part.first)
                output.writeInt(part.last)
                output.writeInt(part.weight)
            }
        }
    }

    private fun readIndex(folder: File, href: String): EpubChunkIndex? {
        val file = File(folder, "index.bin")
        if (!file.isFile || file.length() > MAX_INDEX_BYTES) return null
        return try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                require(input.readInt() == EPUB_CHUNK_INDEX_VERSION && input.readUTF() == href)
                val prefix = input.readUTF()
                val count = input.readInt().also { require(it in 1..MAX_NODES) }
                val nodes = List(count) {
                    EpubChunkNode(input.readUTF(), input.readUTF(), input.readInt(), input.readBoolean())
                        .also { require(it.end in 0 until count) }
                }
                val parts = List(input.readInt().also { require(it in 2..MAX_PARTS) }) {
                    EpubChunkPart(input.readUTF(), input.readInt(), input.readInt(), input.readInt()).also { part ->
                        require(part.fileName.matches(PART_FILE) && File(folder, part.fileName).isFile)
                        require(part.first in nodes.indices && part.last in part.first until count && part.weight > 0)
                    }
                }
                EpubChunkIndex(href, prefix, nodes, parts, folder)
            }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    companion object {
        /** Active renderers retain their leased chunks until close; no deleted book is reopened to clean them. */
        internal fun removeOwner(cacheRoot: File, owner: String) = synchronized(LOCK) {
            val prefix = readingOwnerPrefix(owner)
            chunkFolders(cacheRoot)
                .filter { it.isDirectory && (it.name.startsWith(prefix) || it.name.matches(Regex("[a-f0-9]{64}"))) }
                .forEach { folder ->
                    if (folder.absolutePath in leases) {
                        discarded += folder.absolutePath
                    } else {
                        check(folder.deleteRecursively()) { "部分图书分块缓存未能清理，请稍后重试" }
                    }
                }
        }
        internal fun retainOwners(cacheRoot: File, owners: Set<String>) = synchronized(LOCK) {
            val prefixes = owners.map(::readingOwnerPrefix).toSet()
            chunkFolders(cacheRoot)
                .filter {
                    it.isDirectory && !it.name.startsWith(".evict-") &&
                        it.name.substringBefore('-') + "-" !in prefixes
                }
                .forEach { folder ->
                    if (folder.absolutePath in leases) {
                        discarded += folder.absolutePath
                    } else {
                        check(folder.deleteRecursively()) { "部分孤立分块缓存未能清理，请稍后重试" }
                    }
                }
        }

        private fun chunkFolders(cacheRoot: File) =
            sequenceOf("epub-chunks-v2", EPUB_CHUNK_CACHE_VERSION).flatMap { version ->
                File(cacheRoot, version).listFiles().orEmpty().asSequence()
            }
        const val MIN_RESOURCE_BYTES = 256L * 1024
        const val MAX_INDEX_BYTES = 24L * 1024 * 1024
        const val MAX_NODES = 200_000
        const val MAX_PARTS = 2048
        const val HEADER_BYTES = 4096
        const val CACHE_TARGET_BYTES = 256L * 1024 * 1024
        const val MAX_BOOK_BYTES = 64L * 1024 * 1024
        val PART_FILE = Regex("""part-[0-9]+\.xhtml""")
        val HTML_TYPES = setOf("text/html", "application/xhtml+xml")
        val LOCK = Any()
        val leases = mutableMapOf<String, Int>()
        private val discarded = mutableSetOf<String>()

        fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

        fun reader(input: InputStream): InputStreamReader {
            val buffered = BufferedInputStream(input)
            buffered.mark(HEADER_BYTES)
            val prefix = buffered.readEpubPrefix(HEADER_BYTES)
            buffered.reset()
            val charset = when {
                prefix.size >= 2 && prefix[0] == 0xff.toByte() && prefix[1] == 0xfe.toByte() -> Charsets.UTF_16LE

                prefix.size >= 2 && prefix[0] == 0xfe.toByte() && prefix[1] == 0xff.toByte() -> Charsets.UTF_16BE

                else -> Regex("""(?:encoding|charset)\s*=\s*['"]?([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)
                    .find(prefix.toString(Charsets.ISO_8859_1))?.groupValues?.get(1)?.let {
                        runCatching { Charset.forName(it) }.getOrNull()
                    } ?: Charsets.UTF_8
            }
            return InputStreamReader(buffered, charset)
        }

        private fun folderSize(folder: File): Long = folder.walkTopDown().filter { it.isFile }.sumOf { it.length() }

        fun prune(root: File) {
            // Expensive enumeration stays outside the lease lock and off the open/close path.
            root.listFiles().orEmpty().filter { it.name.startsWith(".evict-") }.forEach { it.deleteRecursively() }
            val folders = root.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".evict-") }
                ?.sortedBy { it.lastModified() }.orEmpty()
            val modified = folders.associateWith { it.lastModified() }
            val sizes = folders.associateWith { folder ->
                folderSize(folder)
            }
            var total = sizes.values.sum()
            for (folder in folders) {
                if (total <= CACHE_TARGET_BYTES) break
                val trash = synchronized(LOCK) {
                    if (folder.absolutePath in leases || folder.lastModified() != modified[folder]) {
                        null
                    } else {
                        File(root, ".evict-${java.util.UUID.randomUUID()}").takeIf { folder.renameTo(it) }
                    }
                }
                if (trash != null) {
                    trash.deleteRecursively()
                    total -= sizes.getValue(folder)
                }
            }
        }
    }
}

private const val PACKAGE_BASE_HREF = "https://readium_package/"
