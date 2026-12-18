package io.shenread.core.data.localbook

import io.shenread.core.archive.ArchiveFormat
import java.util.Locale

internal object LocalPublicationSniffer {
    const val PREFIX_BYTES = 128
    private const val PALM_TYPE_OFFSET = 60
    enum class Kind { TEXT, ZIP, RAR, SEVEN_ZIP, PDF, MOBI, MEDIA }
    private val mediaExtensions =
        setOf("mp3", "mp4", "m4a", "m4v", "wav", "flac", "aac", "ogg", "opus", "mkv", "webm", "mov", "avi", "3gp")
    private val unsupported = setOf("kfx")
    private val binarySignatures = listOf(
        0 to "TPZ",
        0 to ("CONT" + 1.toChar() + 0.toChar()),
        0 to ("CONT" + 2.toChar() + 0.toChar()),
        0 to "MZ",
        PALM_TYPE_OFFSET to "TEXtREAd",
    )

    fun detect(fileName: String, prefix: ByteArray): Kind {
        val extension = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (extension in mediaExtensions) return Kind.MEDIA
        require(extension !in setOf("kfx", "kfx-zip")) { "暂不支持 KFX，请使用无 DRM 的 MOBI／AZW3 文件" }
        if (prefix.matches(PALM_TYPE_OFFSET, "BOOKMOBI")) return Kind.MOBI
        require(extension !in setOf("mobi", "azw", "azw3", "azw4")) { "Kindle 文件头无效，请检查原件" }
        if (prefix.matches(0, "%PDF-")) return Kind.PDF
        require(extension != "pdf") { "PDF 文件头无效，请检查原文件是否损坏" }
        return archiveOrText(extension, prefix)
    }

    private fun archiveOrText(extension: String, prefix: ByteArray): Kind {
        val archive = ArchiveFormat.detect(prefix)
        if (archive == ArchiveFormat.RAR) return Kind.RAR
        if (archive == ArchiveFormat.SEVEN_ZIP) return Kind.SEVEN_ZIP
        require(extension !in setOf("cbr", "rar", "7z", "cb7")) { "RAR／7z 文件头无效，请检查原件" }
        val binary = binarySignatures.any { (offset, signature) -> prefix.matches(offset, signature) }
        require(extension !in unsupported && !binary) {
            "此格式尚未接入，目前支持 TXT、EPUB、PDF、无 DRM 的 Kindle 图书及 ZIP／RAR／7z 图片包"
        }
        if (prefix.matches(0, "PK")) return Kind.ZIP
        require(extension !in setOf("cbz", "zip", "epub")) { "压缩包文件头无效，请检查文件是否损坏" }
        require(extension in setOf("txt", "text", "")) { "无法识别此格式，请选择支持的图书或图片压缩包" }
        return Kind.TEXT
    }

    private fun ByteArray.matches(offset: Int, signature: String): Boolean = size >= offset + signature.length &&
        signature.indices.all { this[offset + it] == signature[it].code.toByte() }
}
