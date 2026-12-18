package io.shenread.core.data.source

import java.io.File
import java.nio.charset.Charset
import java.security.MessageDigest

/** Paths returned to scripts are virtual paths within this source's private directory. */
internal class SourcePageFiles(private val root: File, private val download: (String) -> ByteArray) {
    private fun resolve(path: String): File {
        require(!path.contains(':') && !path.contains('\\')) { "网页文件路径无效" }
        val directory = root.canonicalFile
        val target = File(directory, path.trimStart('/')).canonicalFile
        require(target.toPath().startsWith(directory.toPath())) { "网页文件路径越界" }
        return target
    }

    fun read(path: String): ByteArray? = resolve(path).takeIf(File::isFile)?.readBytes()
    internal fun localFile(path: String): File = resolve(path)
    fun text(path: String, charset: String = "UTF-8"): String = read(path)?.toString(Charset.forName(charset)).orEmpty()

    fun save(path: String, bytes: ByteArray): String {
        val target = resolve(path)
        require(target != root.canonicalFile) { "不能覆盖网页文件根目录" }
        target.parentFile?.mkdirs()
        val temporary = File(target.parentFile, ".${target.name}.${java.util.UUID.randomUUID()}.tmp")
        try {
            temporary.writeBytes(bytes)
            java.nio.file.Files.move(
                temporary.toPath(),
                target.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            temporary.delete()
        }
        return "/" + target.relativeTo(root.canonicalFile).invariantSeparatorsPath
    }

    fun download(url: String, hex: String? = null): String {
        val rule = io.shenread.engine.url.UrlRuleParser.parse(url)
        val suffix = (rule.options.type ?: java.net.URI(rule.url).path.orEmpty().substringAfterLast('.', "bin"))
            .takeIf { it.matches(Regex("[a-zA-Z0-9]{1,10}")) } ?: "bin"
        val path = "/downloads/${digest(url)}.$suffix"
        val bytes = if (hex == null) {
            download.invoke(url)
        } else {
            require(hex.length % 2 == 0) { "十六进制内容长度无效" }
            ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(HEX_RADIX).toByte() }
        }
        return save(path, bytes)
    }

    fun cache(url: String, seconds: Long): String {
        val path = "/cache/${digest(url)}.txt"
        val file = resolve(path)
        if (!file.isFile || (seconds > 0 && System.currentTimeMillis() - file.lastModified() >= seconds * SECOND_MS)) {
            save(path, download.invoke(url))
        }
        return text(path)
    }

    fun delete(path: String): Boolean {
        val target = resolve(path)
        require(target != root.canonicalFile) { "不能删除网页文件根目录" }
        return deleteWithinRoot(File(root.canonicalFile, path.trimStart('/')).normalize())
    }

    private fun deleteWithinRoot(file: File): Boolean {
        if (java.nio.file.Files.isSymbolicLink(file.toPath())) return file.delete()
        val target = file.canonicalFile
        require(target.toPath().startsWith(root.canonicalFile.toPath()) && target != root.canonicalFile) {
            "网页文件路径越界"
        }
        if (!target.exists()) return false
        if (target.isDirectory) {
            requireNotNull(target.listFiles()) { "无法读取待删除目录" }.forEach {
                check(deleteWithinRoot(it)) { "无法删除网页临时文件" }
            }
        }
        return target.delete()
    }

    fun folderText(path: String): String = resolve(path).listFiles().orEmpty().filter(File::isFile)
        .sortedBy(File::getName).joinToString("\n") { it.readText() }
    fun fileValue(path: String): PageFileValue = PageFileValue(this, path)
    fun exists(path: String): Boolean = resolve(path).exists()
    fun length(path: String): Long = resolve(path).length()
    private fun digest(url: String): String = MessageDigest.getInstance("SHA-256")
        .digest(url.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val HEX_RADIX = 16
        const val SECOND_MS = 1000L
    }
}

/** A small file value, never a java.io.File or unrestricted native object. */
internal class PageFileValue(private val files: SourcePageFiles, private val path: String) {
    fun exists(): Boolean = files.exists(path)
    fun getPath(): String = path
    fun getName(): String = path.substringAfterLast('/')
    fun length(): Long = files.length(path)
    fun delete(): Boolean = files.delete(path)
}
