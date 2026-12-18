package io.shenread.core.data.localbook

import io.shenread.core.model.book.LocalChapterIndex
import io.shenread.core.model.book.TextBlockIndex
import io.shenread.core.model.book.TxtChapterDetector
import org.mozilla.universalchardet.UniversalDetector
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

internal data class TxtManifest(
    val format: Int = 1,
    val revision: String,
    val charset: String,
    val bytes: Long,
    val length: Long,
    val chapters: List<LocalChapterIndex>,
    val blocks: List<TextBlockIndex>,
    val tocRule: String = "AUTO",
    val originalAvailable: Boolean = true,
)

/** No Android dependency: the same streaming path is exercised by JVM large-file tests. */
internal object TxtFileCodec {
    private const val SAMPLE_SIZE = 65536
    private const val BLOCK_SIZE = 65536
    private const val SOFT_BLOCK_SIZE = 49152
    private const val PREVIEW_SIZE = 2400
    private const val COMMON =
        "的一是不了在人有我他这中大来上个国到说们为子和你地出道也时年得就那要下以生会自着去之过家学对可她里后小么心多天而能好都然没日于起还发成事只作当想看文无" +
            "开手十用主行方又如前所本见经头面公同三已老从动两长知民样现分将外但身些与高意进把法此实回二理美点月明其种声全工己话儿者向情部正名定女问力机给等几很业最" +
            "间新什打便位因重被走电书字章窗清晨雨灯夜故读鸟"

    fun detect(file: File): String {
        val sample = file.inputStream().use { input ->
            val buffer = ByteArray(SAMPLE_SIZE)
            var size = 0
            while (size < buffer.size) {
                val count = input.read(buffer, size, buffer.size - size)
                if (count < 0) break
                if (count > 0) size += count
            }
            buffer.copyOf(size)
        }
        require(sample.isNotEmpty()) { "文件为空" }
        require(!isBinaryHeader(sample)) { "所选文件不是 TXT 文本，请选择文本文件" }
        bom(sample)?.let { return it }
        val detector = UniversalDetector(null)
        detector.handleData(sample, 0, sample.size)
        detector.dataEnd()
        val candidates = listOf("UTF-8", detector.detectedCharset, "GB18030", "Big5", "UTF-16LE", "UTF-16BE")
            .filterNotNull().filter { Charset.isSupported(it) }.distinct()
        val scored = candidates.mapNotNull { name ->
            runCatching { name to sampleScore(file, name) }.getOrNull()
        }
        val utf8 = scored.firstOrNull { it.first == "UTF-8" }
        if (utf8 != null && utf8.second >= 0 && !sample.contains(0)) return "UTF-8"
        return scored.maxByOrNull { it.second }?.takeIf { it.second >= 0 }?.first
            ?: error("无法可靠识别编码，请手动选择文本编码")
    }

    private fun sampleScore(file: File, encoding: String): Int {
        var total = score(preview(file, encoding))
        if (file.length() <= SAMPLE_SIZE) return total
        val size = 8192
        for (offset in listOf(file.length() / 2, maxOf(0, file.length() - size))) {
            val bytes = RandomAccessFile(file, "r").use { input ->
                val alignment = if (encoding.startsWith("UTF-16")) 2 else 1
                input.seek(offset - offset % alignment)
                ByteArray(minOf(size.toLong(), input.length() - input.filePointer).toInt()).also { input.readFully(it) }
            }
            var decoded: String? = null
            val starts = if (encoding.startsWith("UTF-16")) 0..0 else 0..3
            for (start in starts) {
                for (tail in 0..3) {
                    if (decoded != null || start + tail >= bytes.size) continue
                    decoded = runCatching {
                        Charset.forName(encoding).newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(java.nio.ByteBuffer.wrap(bytes, start, bytes.size - start - tail)).toString()
                    }.getOrNull()
                }
            }
            total += score(requireNotNull(decoded) { "编码样本无法解码" })
        }
        return total / 3
    }

    fun preview(file: File, encoding: String): String = reader(file, encoding).use { reader ->
        val chars = CharArray(PREVIEW_SIZE)
        var size = 0
        while (size < chars.size) {
            val count = reader.read(chars, size, chars.size - size)
            if (count < 0) break
            size += count
        }
        String(chars, 0, size).removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
    }

    fun normalize(
        original: File,
        output: File,
        encoding: String,
        tocRule: String = "AUTO",
        check: () -> Unit = {
        },
    ): TxtManifest {
        val header = ByteArray(UTF8_MAX_BYTES)
        original.inputStream().use { it.read(header) }
        require(!isBinaryHeader(header)) { "所选文件不是 TXT 文本" }
        val scan = TextScan(TxtChapterDetector(tocRule), check)
        val digest = MessageDigest.getInstance("SHA-256")
        FileOutputStream(output).use { stream ->
            java.security.DigestOutputStream(stream, digest).bufferedWriter(Charsets.UTF_8).use { writer ->
                reader(original, encoding).use { input ->
                    var first = true
                    var previousCr = false
                    var cp = input.readCodePoint()
                    while (cp >= 0) {
                        val skip = (first && cp == BYTE_ORDER_MARK) || (previousCr && cp == LF)
                        first = false
                        previousCr = cp == CR
                        if (!skip) {
                            if (cp == CR) cp = LF
                            require(cp != 0 && (cp >= SPACE || cp == TAB || cp == LF)) {
                                "文本包含二进制控制字符，请检查编码"
                            }
                            writer.writeCodePoint(cp)
                            scan.accept(cp)
                        }
                        cp = input.readCodePoint()
                    }
                }
                scan.finish()
                require(scan.anyText) { "文件没有可阅读的正文" }
                writer.flush()
                stream.fd.sync()
            }
        }
        return TxtManifest(
            revision = digest.digest().joinToString("") { "%02x".format(it) },
            charset = encoding,
            bytes = scan.bytes,
            length = scan.length,
            chapters = scan.chapters(),
            blocks = scan.blocks,
            tocRule = tocRule,
        )
    }

    /** Reads at most one checkpoint plus the requested bounded window. */
    fun read(file: File, manifest: TxtManifest, start: Long, end: Long): String {
        require(start in 0..manifest.length && end in start..manifest.length)
        require(end - start <= MAX_WINDOW) { "读取窗口过大" }
        if (start == end) return ""
        val block = blockAt(manifest.blocks, start)
        return RandomAccessFile(file, "r").use { random ->
            random.seek(block.byteStart)
            FileInputStream(random.fd).bufferedReader(Charsets.UTF_8).use { reader ->
                var skip = start - block.start
                val scratch = CharArray(CANCEL_INTERVAL.toInt())
                while (skip > 0) {
                    val count = reader.read(scratch, 0, minOf(skip, scratch.size.toLong()).toInt())
                    check(count > 0) { "本地正文已损坏，请重新导入" }
                    skip -= count
                }
                val result = CharArray((end - start).toInt())
                var size = 0
                while (size < result.size) {
                    val count = reader.read(result, size, result.size - size)
                    check(count > 0) { "本地正文已损坏，请重新导入" }
                    size += count
                }
                String(result)
            }
        }
    }

    fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun blockAt(blocks: List<TextBlockIndex>, offset: Long): TextBlockIndex = blocks[blockIndexAt(blocks, offset)]

    fun blockIndexAt(blocks: List<TextBlockIndex>, offset: Long): Int {
        var low = 0
        var high = blocks.lastIndex
        while (low < high) {
            val middle = (low + high + 1) ushr 1
            if (blocks[middle].start <= offset) low = middle else high = middle - 1
        }
        return low
    }

    fun reindex(file: File, manifest: TxtManifest, rule: String, check: () -> Unit): TxtManifest {
        require(rule in listOf("AUTO", "WHOLE", "CHINESE", "ENGLISH", "NUMBERED")) { "未知目录规则" }
        val scan = TextScan(TxtChapterDetector(rule), check)
        reader(file, "UTF-8").use { input ->
            var cp = input.readCodePoint()
            while (cp >= 0) {
                scan.accept(cp)
                cp = input.readCodePoint()
            }
        }
        scan.finish()
        check(scan.bytes == manifest.bytes && scan.length == manifest.length) { "正文索引校验失败" }
        return manifest.copy(chapters = scan.chapters(), tocRule = rule)
    }

    fun indexLegacy(file: File, chapterBytes: List<Pair<String, Long>>, check: () -> Unit): TxtManifest {
        var bytes = 0L
        var length = 0L
        var blockBytes = 0L
        var blockStart = 0L
        var nextChapter = 0
        val positions = mutableListOf<Long>()
        val blocks = mutableListOf<TextBlockIndex>()
        reader(file, "UTF-8").use { input ->
            while (true) {
                while (nextChapter < chapterBytes.size &&
                    chapterBytes[nextChapter].second == bytes
                ) {
                    positions += length
                    nextChapter++
                }
                var cp = input.read()
                if (cp < 0) break
                if (Character.isHighSurrogate(cp.toChar())) {
                    cp =
                        Character.toCodePoint(cp.toChar(), input.read().toChar())
                }
                if (length % CANCEL_INTERVAL == 0L) check()
                bytes += utf8Length(cp)
                length += Character.charCount(cp)
                if (bytes - blockBytes >= BLOCK_SIZE) {
                    blocks += TextBlockIndex(blockBytes, bytes, blockStart, length)
                    blockBytes = bytes
                    blockStart =
                        length
                }
            }
        }
        require(length > 0 && positions.size == chapterBytes.size) { "旧 TXT 正文不完整，请重新选择原文件" }
        if (bytes > blockBytes) blocks += TextBlockIndex(blockBytes, bytes, blockStart, length)
        val chapters = chapterBytes.mapIndexed { i, (title, start) ->
            LocalChapterIndex(
                title,
                start,
                chapterBytes.getOrNull(i + 1)?.second ?: bytes,
                positions[i],
                positions.getOrNull(i + 1) ?: length,
            )
        }
        return TxtManifest(
            revision = hash(file),
            charset = "UTF-8",
            bytes = bytes,
            length = length,
            chapters = chapters,
            blocks = blocks,
            tocRule = "LEGACY",
            originalAvailable = false,
        )
    }

    private fun reader(file: File, name: String): BufferedReader = InputStreamReader(
        file.inputStream(),
        Charset.forName(name).newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT),
    ).buffered()

    private fun score(text: String): Int {
        if (text.isBlank()) return SCORE_EMPTY
        var score = 0
        for (c in text) {
            score += when {
                c == '\u0000' || c == '\uFFFD' || (c.isISOControl() && c !in "\r\n\t") -> SCORE_CONTROL
                c in COMMON -> SCORE_COMMON
                c in '\u4E00'..'\u9FFF' -> 1
                c.code <= ASCII_MAX -> 1
                c in "，。！？：“”‘’、（）《》" -> 2
                else -> SCORE_OTHER
            }
        }
        return score * 100 / text.length
    }

    private fun bom(bytes: ByteArray): String? {
        fun starts(vararg values: Int): Boolean =
            bytes.size >= values.size && values.indices.all { bytes[it].toInt() and UNSIGNED_BYTE == values[it] }
        return when {
            starts(*BOM_UTF32BE) -> "UTF-32BE"
            starts(*BOM_UTF32LE) -> "UTF-32LE"
            starts(*BOM_UTF8) -> "UTF-8"
            starts(*BOM_UTF16LE) -> "UTF-16LE"
            starts(*BOM_UTF16BE) -> "UTF-16BE"
            else -> null
        }
    }

    private fun isBinaryHeader(bytes: ByteArray): Boolean =
        bytes.take(UTF8_MAX_BYTES).map { it.toInt() and UNSIGNED_BYTE } in BINARY_HEADERS

    private class TextScan(private val detector: TxtChapterDetector, private val check: () -> Unit) {
        var bytes = 0L
            private set
        var length = 0L
            private set
        var anyText = false
            private set
        val blocks = mutableListOf<TextBlockIndex>()
        private var blockBytes = 0L
        private var blockStart = 0L
        private var lineBytes = 0L
        private var lineStart = 0L
        private val line = StringBuilder()
        private var longLine = false

        fun accept(cp: Int) {
            if (length % CANCEL_INTERVAL == 0L) check()
            if (!Character.isWhitespace(cp) && cp != IDEOGRAPHIC_SPACE) anyText = true
            bytes += utf8Length(cp)
            length += Character.charCount(cp)
            if (cp == LF || cp == CR) {
                emitLine()
            } else if (!longLine) {
                line.appendCodePoint(cp)
                if (line.length > TxtChapterDetector.MAX_TITLE) {
                    longLine = true
                    line.setLength(0)
                }
            }
            val blockSize = bytes - blockBytes
            val sentenceEnd = cp == LF || cp == '。'.code || cp == '！'.code || cp == '？'.code
            if (blockSize >= BLOCK_SIZE || (blockSize >= SOFT_BLOCK_SIZE && sentenceEnd)) {
                emitBlock()
            }
        }
        private fun emitLine() {
            if (!longLine) detector.line(line.toString(), lineBytes, lineStart)
            line.setLength(0)
            longLine = false
            lineBytes = bytes
            lineStart = length
        }
        private fun emitBlock() {
            blocks += TextBlockIndex(blockBytes, bytes, blockStart, length)
            blockBytes = bytes
            blockStart = length
        }
        fun finish() {
            emitLine()
            if (bytes > blockBytes) emitBlock()
        }
        fun chapters() = detector.finish(bytes, length)
    }

    private fun BufferedReader.readCodePoint(): Int {
        val first = read()
        if (first < 0 || !Character.isHighSurrogate(first.toChar())) return first
        val low = read()
        require(low >= 0 && Character.isLowSurrogate(low.toChar())) { "文本包含不完整字符" }
        return Character.toCodePoint(first.toChar(), low.toChar())
    }

    private fun java.io.Writer.writeCodePoint(cp: Int) {
        if (cp <= BMP_MAX) {
            write(cp)
        } else {
            write(Character.highSurrogate(cp).code)
            write(Character.lowSurrogate(cp).code)
        }
    }

    private fun utf8Length(cp: Int): Int = when {
        cp <= ASCII_MAX -> 1
        cp <= TWO_BYTE_MAX -> 2
        cp <= BMP_MAX -> 3
        else -> UTF8_MAX_BYTES
    }

    private const val CANCEL_INTERVAL = 4096L
    private const val BYTE_ORDER_MARK = 0xFEFF
    private const val IDEOGRAPHIC_SPACE = 0x3000
    private const val ASCII_MAX = 0x7F
    private const val TWO_BYTE_MAX = 0x7FF
    private const val BMP_MAX = 0xFFFF
    private const val UTF8_MAX_BYTES = 4
    private const val SPACE = 32
    private const val TAB = 9
    private const val LF = 10
    private const val CR = 13
    private const val SCORE_EMPTY = -1000
    private const val SCORE_CONTROL = -100
    private const val SCORE_COMMON = 5
    private const val SCORE_OTHER = -2
    private const val UNSIGNED_BYTE = 255
    private val BOM_UTF32BE = intArrayOf(0, 0, 254, 255)
    private val BOM_UTF32LE = intArrayOf(255, 254, 0, 0)
    private val BOM_UTF8 = intArrayOf(239, 187, 191)
    private val BOM_UTF16LE = intArrayOf(255, 254)
    private val BOM_UTF16BE = intArrayOf(254, 255)
    private val BINARY_HEADERS = listOf(listOf(80, 75, 3, 4), listOf(37, 80, 68, 70), listOf(137, 80, 78, 71))

    const val MAX_WINDOW = 131072L
}
