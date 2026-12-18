package io.shenread.engine.font

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * TrueType 字体反混淆解析器。
 *
 * 移植自旧项目 `io.shenread.app.model.analyzeRule.QueryTTF`。
 * 这是兼容性移植：cmap 各 format 的解析、glyph->unicode 映射、空白字符判定
 * 均与旧实现逐行对应，不做“优化”或“简化”。
 */
class QueryTrueTypeFont(data: ByteArray) {

    /**
     * 文件头
     *
     * @url <a href="https://learn.microsoft.com/zh-cn/typography/opentype/spec/otff">Microsoft opentype 字体文档</a>
     */
    private class Header {
        /**
         * uint32   字体版本 0x00010000 (ttf)
         */
        var sfntVersion: Long = 0

        /**
         * uint16   Number of tables.
         */
        var numTables: Int = 0

        /**
         * uint16
         */
        var searchRange: Int = 0

        /**
         * uint16
         */
        var entrySelector: Int = 0

        /**
         * uint16
         */
        var rangeShift: Int = 0
    }

    /**
     * 数据表目录
     */
    private class Directory {
        /**
         * uint32 (表标识符)
         */
        var tableTag: String = ""

        /**
         * uint32 (该表的校验和)
         */
        var checkSum: Int = 0

        /**
         * uint32 (TTF文件 Bytes 数据索引 0 开始的偏移地址)
         */
        var offset: Int = 0

        /**
         * uint32 (该表的长度)
         */
        var length: Int = 0
    }

    private class NameLayout {
        var format = 0
        var count = 0
        var stringOffset = 0
        val records = ArrayList<NameRecord>()
    }

    private class NameRecord {
        var platformID = 0 // 平台标识符<0:Unicode, 1:Mac, 2:ISO, 3:Windows, 4:Custom>
        var encodingID = 0 // 编码标识符
        var languageID = 0 // 语言标识符
        var nameID = 0 // 名称标识符
        var length = 0 // 名称字符串的长度
        var offset = 0 // 名称字符串相对于stringOffset的字节偏移量
    }

    /**
     * Font Header Table
     */
    private class HeadLayout {
        /**
         * uint16
         */
        var majorVersion = 0

        /**
         * uint16
         */
        var minorVersion = 0

        /**
         * uint16
         */
        var fontRevision = 0

        /**
         * uint32
         */
        var checkSumAdjustment = 0

        /**
         * uint32
         */
        var magicNumber = 0

        /**
         * uint16
         */
        var flags = 0

        /**
         * uint16
         */
        var unitsPerEm = 0

        /**
         * long
         */
        var created: Long = 0

        /**
         * long
         */
        var modified: Long = 0

        /**
         * int16
         */
        var xMin: Short = 0

        /**
         * int16
         */
        var yMin: Short = 0

        /**
         * int16
         */
        var xMax: Short = 0

        /**
         * int16
         */
        var yMax: Short = 0

        /**
         * uint16
         */
        var macStyle = 0

        /**
         * uint16
         */
        var lowestRecPPEM = 0

        /**
         * int16
         */
        var fontDirectionHint: Short = 0

        /**
         * int16
         * <p> 0 表示短偏移 (Offset16)，1 表示长偏移 (Offset32)。
         */
        var indexToLocFormat: Short = 0

        /**
         * int16
         */
        var glyphDataFormat: Short = 0
    }

    /**
     * Maximum Profile
     */
    private class MaxpLayout {
        /**
         * uint32   高16位表示整数，低16位表示小数
         */
        var version = 0

        /**
         * uint16   字体中的字形数量
         */
        var numGlyphs = 0

        /**
         * uint16   非复合字形中包含的最大点数。点是构成字形轮廓的基本单位。
         */
        var maxPoints = 0

        /**
         * uint16   非复合字形中包含的最大轮廓数。轮廓是由一系列点连接形成的封闭曲线。
         */
        var maxContours = 0

        /**
         * uint16   复合字形中包含的最大点数。复合字形是由多个简单字形组合而成的。
         */
        var maxCompositePoints = 0

        /**
         * uint16   复合字形中包含的最大轮廓数。
         */
        var maxCompositeContours = 0

        /**
         * uint16
         */
        var maxZones = 0

        /**
         * uint16
         */
        var maxTwilightPoints = 0

        /**
         * uint16
         */
        var maxStorage = 0

        /**
         * uint16
         */
        var maxFunctionDefs = 0

        /**
         * uint16
         */
        var maxInstructionDefs = 0

        /**
         * uint16
         */
        var maxStackElements = 0

        /**
         * uint16
         */
        var maxSizeOfInstructions = 0

        /**
         * uint16   任何复合字形在“顶层”引用的最大组件数。
         */
        var maxComponentElements = 0

        /**
         * uint16   递归的最大层数；简单组件为1。
         */
        var maxComponentDepth = 0
    }

    /**
     * 字符到字形索引映射表
     */
    private class CmapLayout {
        /**
         * uint16
         */
        var version = 0

        /**
         * uint16   后面的编码表的数量
         */
        var numTables = 0
        val records = ArrayList<CmapRecord>()
        val tables = HashMap<Int, CmapFormat>()
    }

    /**
     * Encoding records and encodings
     */
    private class CmapRecord {
        /**
         * uint16   Platform ID.
         * <p> 0、Unicode
         * <p> 1、Macintosh
         * <p> 2、ISO
         * <p> 3、Windows
         * <p> 4、Custom
         */
        var platformID = 0

        /**
         * uint16   Platform-specific encoding ID.
         * <p> platform ID = 3
         * <p>  0、Symbol
         * <p>  1、Unicode BMP
         * <p>  2、ShiftJIS
         * <p>  3、PRC
         * <p>  4、Big5
         * <p>  5、Wansung
         * <p>  6、Johab
         * <p>  7、Reserved
         * <p>  8、Reserved
         * <p>  9、Reserved
         * <p> 10、Unicode full repertoire
         */
        var encodingID = 0

        /**
         * uint32   从 cmap 表开头到子表的字节偏移量
         */
        var offset = 0
    }

    private class CmapFormat {
        /**
         * uint16
         * <p> cmapFormat 子表的格式类型
         */
        var format = 0

        /**
         * uint16
         * <p> 这个 Format 表的长度（以字节为单位）
         */
        var length = 0

        /**
         * uint16
         * <p> 仅 platformID=1 时有效
         */
        var language = 0

        /**
         * uint16[256]
         * <p> 仅 Format=2
         * <p> 将高字节映射到 subHeaders 的数组：值为 subHeader 索引x8
         */
        var subHeaderKeys: IntArray? = null

        /**
         * uint16[]
         * <p> 仅 Format=2
         * <p> subHeader 子标头的可变长度数组
         * <p> 其结构为 uint16[][4]{ {uint16,uint16,int16,uint16}, ... }
         */
        var subHeaders: IntArray? = null

        /**
         * uint16   segCount x2
         * <p> 仅 Format=4
         * <p> seg段计数乘以 2。这是因为每个段用两个字节表示，所以这个值是实际段数的两倍。
         */
        var segCountX2 = 0

        /**
         * uint16
         * <p> 仅 Format=4
         * <p> 小于或等于段数的最大二次幂，再乘以 2。这是为二分查找优化搜索过程。
         */
        var searchRange = 0

        /**
         * uint16
         * <p> 仅 Format=4
         * <p> 等于 log2(searchRange/2)，这是最大二次幂的对数。
         */
        var entrySelector = 0

        /**
         * uint16
         * <p> 仅 Format=4
         * <p> segCount * 2 - searchRange 用于调整搜索范围的偏移。
         */
        var rangeShift = 0

        /**
         * uint16[segCount]
         * <p> 仅 Format=4
         * <p> 每个段的结束字符码，最后一个是 0xFFFF，表示 Unicode 范围的结束。
         */
        var endCode: IntArray? = null

        /**
         * uint16
         * <p> 仅 Format=4
         * <p> 固定设置为 0，用于填充保留位以保持数据对齐。
         */
        var reservedPad = 0

        /**
         * uint16[segCount]
         * <p> 仅 Format=4
         * <p> 每个段的起始字符码。
         */
        var startCode: IntArray? = null

        /**
         * int16[segCount]
         * <p> 仅 Format=4
         * <p> 用于计算字形索引的偏移值。该值被加到从 startCode 到 endCode 的所有字符码上，得到相应的字形索引。
         */
        var idDelta: IntArray? = null

        /**
         * uint16[segCount]
         * <p> 仅 Format=4
         * <p> 偏移到 glyphIdArray 中的起始位置，如果没有额外的字形索引映射，则为 0。
         */
        var idRangeOffsets: IntArray? = null

        /**
         * uint16
         * <p> 仅 Format=6
         * <p> 子范围的第一个字符代码。这是连续字符代码范围的起始点。
         */
        var firstCode = 0

        /**
         * uint16
         * <p> 仅 Format=6
         * <p> 子范围中字符代码的数量。这表示从 firstCode 开始，连续多少个字符代码被包含
         */
        var entryCount = 0

        /**
         * 字形索引数组
         * <p> Format=0 为 bye[256]数组
         * <p> Format>0 为 uint16[] 数组
         * <p> Format>12 为 uint32[] 数组
         * <p> @url <a href="https://learn.microsoft.com/zh-cn/typography/opentype/spec/cmap#language">Microsoft cmap文档</a>
         */
        var glyphIdArray: IntArray? = null
    }

    /**
     * 字形轮廓数据表
     */
    private class GlyfLayout {
        /**
         * int16    非负值为简单字形的轮廓数,负值表示为复合字形
         */
        var numberOfContours: Short = 0

        /**
         * int16    Minimum x for coordinate data.
         */
        var xMin: Short = 0

        /**
         * int16    Minimum y for coordinate data.
         */
        var yMin: Short = 0

        /**
         * int16    Maximum x for coordinate data.
         */
        var xMax: Short = 0

        /**
         * int16    Maximum y for coordinate data.
         */
        var yMax: Short = 0

        /**
         * 简单字形数据
         */
        var glyphSimple: GlyphTableBySimple? = null

        /**
         * 复合字形数据
         */
        var glyphComponent: MutableList<GlyphTableComponent>? = null
    }

    /**
     * 简单字形数据表
     */
    private class GlyphTableBySimple {
        /**
         * uint16[numberOfContours]
         */
        var endPtsOfContours: IntArray = IntArray(0)

        /**
         * uint16
         */
        var instructionLength = 0

        /**
         * uint8[instructionLength]
         */
        var instructions: IntArray = IntArray(0)

        /**
         * uint8[variable]
         * <p> bit0: 该点位于曲线上
         * <p> bit1: < 1:xCoordinate为uint8 >
         * <p> bit2: < 1:yCoordinate为uint8 >
         * <p> bit3: < 1:下一个uint8为此条目之后插入的附加逻辑标志条目的数量 >
         * <p> bit4: < bit1=1时表示符号[1.正,0.负]; bit1=0时[1.x坐标重复一次,0.x坐标读为int16] >
         * <p> bit5: < bit2=1时表示符号[1.正,0.负]; bit2=0时[1.y坐标重复一次,0.y坐标读为int16] >
         * <p> bit6: 字形描述中的轮廓可能会重叠
         * <p> bit7: 保留位,无意义
         */
        var flags: IntArray = IntArray(0)

        /**
         * uint8[]  when(flags&0x02==0x02)
         * int16[]  when(flags&0x12==0x00)
         */
        var xCoordinates: IntArray = IntArray(0)

        /**
         * uint8[]  when(flags&0x04==0x02)
         * int16[]  when(flags&0x24==0x00)
         */
        var yCoordinates: IntArray = IntArray(0)
    }

    /**
     * 复合字形数据表
     */
    private class GlyphTableComponent {
        /**
         * uint16
         * <p> bit0: < 1:argument是16bit，0:argument是8bit >
         * <p> bit1: < 1:argument是有符号值，0:argument是无符号值 >
         * <p> bit3: 该组件有一个缩放比例，否则比例为1.0
         * <p> bit5: 表示在此字形之后还有字形
         */
        var flags = 0

        /**
         * uint16
         */
        var glyphIndex = 0

        /**
         * x-offset
         * <p>  uint8 when flags&0x03==0
         * <p>   int8 when flags&0x03==1
         * <p> uint16 when flags&0x03==2
         * <p>  int16 when flags&0x03==3
         */
        var argument1 = 0

        /**
         * y-offset
         * <p>  uint8 when flags&0x03==0
         * <p>   int8 when flags&0x03==1
         * <p> uint16 when flags&0x03==2
         * <p>  int16 when flags&0x03==3
         */
        var argument2 = 0

        /**
         * uint16
         * <p> 值类型为 F2DOT14 的组件缩放X比例值
         */
        var xScale = 0.0f

        /**
         * uint16
         * <p> 值类型为 F2DOT14 的2x2变换矩阵01值
         */
        var scale01 = 0.0f

        /**
         * uint16
         * <p> 值类型为 F2DOT14 的2x2变换矩阵10值
         */
        var scale10 = 0.0f

        /**
         * uint16
         * <p> 值类型为 F2DOT14 的组件缩放Y比例值
         */
        var yScale = 0.0f
    }

    private class BufferReader(buffer: ByteArray, index: Int) {
        private val byteBuffer = ByteBuffer.wrap(buffer).apply {
            order(ByteOrder.BIG_ENDIAN) // 设置为大端模式
            position(index) // 设置起始索引
        }

        fun position(index: Int) {
            byteBuffer.position(index) // 设置起始索引
        }

        fun readUInt64(): Long = byteBuffer.long

        fun readUInt32(): Int = byteBuffer.int

        fun readInt32(): Int = byteBuffer.int

        fun readUInt16(): Int = byteBuffer.short.toInt() and UINT16_MASK

        fun readInt16(): Int = byteBuffer.short.toInt()

        fun readUInt8(): Int = byteBuffer.get().toInt() and UINT8_MASK

        fun readInt8(): Int = byteBuffer.get().toInt()

        fun readByteArray(len: Int): ByteArray {
            require(len >= 0)
            val result = ByteArray(len)
            byteBuffer.get(result)
            return result
        }

        fun readUInt8Array(len: Int): IntArray {
            require(len >= 0)
            val result = IntArray(len)
            for (i in 0 until len) result[i] = byteBuffer.get().toInt() and UINT8_MASK
            return result
        }

        fun readInt16Array(len: Int): IntArray {
            require(len >= 0)
            val result = IntArray(len)
            for (i in 0 until len) result[i] = byteBuffer.short.toInt()
            return result
        }

        fun readUInt16Array(len: Int): IntArray {
            require(len >= 0)
            val result = IntArray(len)
            for (i in 0 until len) result[i] = byteBuffer.short.toInt() and UINT16_MASK
            return result
        }

        fun readInt32Array(len: Int): IntArray {
            require(len >= 0)
            val result = IntArray(len)
            for (i in 0 until len) result[i] = byteBuffer.int
            return result
        }
    }

    private val fileHeader = Header()
    private val directorys = HashMap<String, Directory>()
    private val name = NameLayout()
    private val head = HeadLayout()
    private val maxp = MaxpLayout()
    private val cmap = CmapLayout()

    private fun readNameTable(buffer: ByteArray) {
        val dataTable = directorys["name"] ?: return
        val reader = BufferReader(buffer, dataTable.offset)
        name.format = reader.readUInt16()
        name.count = reader.readUInt16()
        name.stringOffset = reader.readUInt16()
        for (i in 0 until name.count) {
            val record = NameRecord()
            record.platformID = reader.readUInt16()
            record.encodingID = reader.readUInt16()
            record.languageID = reader.readUInt16()
            record.nameID = reader.readUInt16()
            record.length = reader.readUInt16()
            record.offset = reader.readUInt16()
            name.records.add(record)
        }
    }

    private fun readHeadTable(buffer: ByteArray) {
        val dataTable = directorys["head"] ?: return
        val reader = BufferReader(buffer, dataTable.offset)
        head.majorVersion = reader.readUInt16()
        head.minorVersion = reader.readUInt16()
        head.fontRevision = reader.readUInt32()
        head.checkSumAdjustment = reader.readUInt32()
        head.magicNumber = reader.readUInt32()
        head.flags = reader.readUInt16()
        head.unitsPerEm = reader.readUInt16()
        head.created = reader.readUInt64()
        head.modified = reader.readUInt64()
        head.xMin = reader.readInt16().toShort()
        head.yMin = reader.readInt16().toShort()
        head.xMax = reader.readInt16().toShort()
        head.yMax = reader.readInt16().toShort()
        head.macStyle = reader.readUInt16()
        head.lowestRecPPEM = reader.readUInt16()
        head.fontDirectionHint = reader.readInt16().toShort()
        head.indexToLocFormat = reader.readInt16().toShort()
        head.glyphDataFormat = reader.readInt16().toShort()
    }

    /**
     * glyfId到glyphData的索引
     * <p> 根据定义，索引零指向“丢失的字符”。
     * <p> loca.length = maxp.numGlyphs + 1;
     */
    private var loca: IntArray = IntArray(0)

    private fun readLocaTable(buffer: ByteArray) {
        val dataTable = directorys["loca"] ?: return
        val reader = BufferReader(buffer, dataTable.offset)
        if (head.indexToLocFormat.toInt() == 0) {
            loca = reader.readUInt16Array(dataTable.length / SHORT_SIZE_BYTES)
            // 当loca表数据长度为Uint16时,需要翻倍
            for (i in loca.indices) loca[i] *= UINT16_LOCA_SCALE
        } else {
            loca = reader.readInt32Array(dataTable.length / INT_SIZE_BYTES)
        }
    }

    private fun readCmapTable(buffer: ByteArray) {
        val dataTable = directorys["cmap"] ?: return
        val reader = BufferReader(buffer, dataTable.offset)
        cmap.version = reader.readUInt16()
        cmap.numTables = reader.readUInt16()
        for (i in 0 until cmap.numTables) {
            val record = CmapRecord()
            record.platformID = reader.readUInt16()
            record.encodingID = reader.readUInt16()
            record.offset = reader.readUInt32()
            cmap.records.add(record)
        }

        for (formatTable in cmap.records) {
            readCmapFormat(reader, dataTable, formatTable)
        }
    }

    private fun readCmapFormat(reader: BufferReader, dataTable: Directory, formatTable: CmapRecord) {
        val fmtOffset = formatTable.offset
        if (cmap.tables.containsKey(fmtOffset)) return
        reader.position(dataTable.offset + fmtOffset)

        val f = CmapFormat()
        f.format = reader.readUInt16()
        f.length = reader.readUInt16()
        f.language = reader.readUInt16()
        when (f.format) {
            CMAP_FORMAT_0 -> readCmapFormat0(reader, f)

            CMAP_FORMAT_4 -> readCmapFormat4(reader, f)

            CMAP_FORMAT_6 -> readCmapFormat6(reader, f)

            else -> {
                // 其它 format 旧实现同样不解析
            }
        }
        cmap.tables[fmtOffset] = f
    }

    private fun readCmapFormat0(reader: BufferReader, f: CmapFormat) {
        val glyphIds = reader.readUInt8Array(f.length - CMAP_FORMAT_HEADER_SIZE)
        f.glyphIdArray = glyphIds
        // 记录 unicode->glyphId 映射表
        var unicodeInclusive = 0
        val unicodeExclusive = glyphIds.size
        while (unicodeInclusive < unicodeExclusive) {
            if (glyphIds[unicodeInclusive] == 0) {
                unicodeInclusive++ // 排除轮廓索引为0的Unicode
                continue
            }
            unicodeToGlyphId[unicodeInclusive] = glyphIds[unicodeInclusive]
            unicodeInclusive++
        }
    }

    private fun readCmapFormat4(reader: BufferReader, f: CmapFormat) {
        f.segCountX2 = reader.readUInt16()
        val segCount = f.segCountX2 / SEGMENT_COUNT_DIVISOR
        f.searchRange = reader.readUInt16()
        f.entrySelector = reader.readUInt16()
        f.rangeShift = reader.readUInt16()
        val endCodes = reader.readUInt16Array(segCount)
        f.endCode = endCodes
        f.reservedPad = reader.readUInt16()
        val startCodes = reader.readUInt16Array(segCount)
        f.startCode = startCodes
        val idDeltas = reader.readInt16Array(segCount)
        f.idDelta = idDeltas
        val idRangeOffsets = reader.readUInt16Array(segCount)
        f.idRangeOffsets = idRangeOffsets
        // 一个包含字形索引的数组，其长度是任意的，取决于映射的复杂性和字体中的字符数量。
        val glyphIdArrayLength =
            (f.length - CMAP_FORMAT4_HEADER_SIZE - (segCount * CMAP_FORMAT4_SEGMENT_FIELD_BYTES)) / SHORT_SIZE_BYTES
        val glyphIds = reader.readUInt16Array(glyphIdArrayLength)
        f.glyphIdArray = glyphIds

        // 记录 unicode->glyphId 映射表
        for (segmentIndex in 0 until segCount) {
            val unicodeInclusive = startCodes[segmentIndex]
            val unicodeExclusive = endCodes[segmentIndex]
            val idDelta = idDeltas[segmentIndex]
            val idRangeOffset = idRangeOffsets[segmentIndex]
            for (unicode in unicodeInclusive..unicodeExclusive) {
                val glyphId: Int
                if (idRangeOffset == 0) {
                    glyphId = (unicode + idDelta) and UINT16_MASK
                } else {
                    val gIndex =
                        (idRangeOffset / SHORT_SIZE_BYTES) + unicode - unicodeInclusive +
                            segmentIndex - segCount
                    glyphId = if (gIndex < glyphIdArrayLength) glyphIds[gIndex] + idDelta else 0
                }
                if (glyphId == 0) continue // 排除轮廓索引为0的Unicode
                unicodeToGlyphId[unicode] = glyphId
            }
        }
    }

    private fun readCmapFormat6(reader: BufferReader, f: CmapFormat) {
        f.firstCode = reader.readUInt16()
        f.entryCount = reader.readUInt16()
        // 范围内字符代码的字形索引值数组。
        val glyphIds = reader.readUInt16Array(f.entryCount)
        f.glyphIdArray = glyphIds

        // 记录 unicode->glyphId 映射表
        var unicodeIndex = f.firstCode
        val unicodeCount = f.entryCount
        for (gIndex in 0 until unicodeCount) {
            unicodeToGlyphId[unicodeIndex] = glyphIds[gIndex]
            unicodeIndex++
        }
    }

    private fun readMaxpTable(buffer: ByteArray) {
        val dataTable = directorys["maxp"] ?: return
        val reader = BufferReader(buffer, dataTable.offset)
        maxp.version = reader.readUInt32()
        maxp.numGlyphs = reader.readUInt16()
        maxp.maxPoints = reader.readUInt16()
        maxp.maxContours = reader.readUInt16()
        maxp.maxCompositePoints = reader.readUInt16()
        maxp.maxCompositeContours = reader.readUInt16()
        maxp.maxZones = reader.readUInt16()
        maxp.maxTwilightPoints = reader.readUInt16()
        maxp.maxStorage = reader.readUInt16()
        maxp.maxFunctionDefs = reader.readUInt16()
        maxp.maxInstructionDefs = reader.readUInt16()
        maxp.maxStackElements = reader.readUInt16()
        maxp.maxSizeOfInstructions = reader.readUInt16()
        maxp.maxComponentElements = reader.readUInt16()
        maxp.maxComponentDepth = reader.readUInt16()
    }

    /**
     * 字形轮廓表 数组
     */
    private var glyfArray: Array<GlyfLayout?> = emptyArray()

    private fun readGlyfTable(buffer: ByteArray) {
        val dataTable = directorys["glyf"] ?: return
        val glyfCount = maxp.numGlyphs
        glyfArray = arrayOfNulls(glyfCount) // 创建字形容器

        val reader = BufferReader(buffer, 0)
        for (index in 0 until glyfCount) {
            if (hasGlyphData(index)) {
                glyfArray[index] = readGlyph(reader, dataTable.offset + loca[index])
            }
        }
    }

    private fun readGlyph(reader: BufferReader, offset: Int): GlyfLayout? {
        // 读GlyphHeaders
        val glyph = GlyfLayout()
        reader.position(offset)
        glyph.numberOfContours = reader.readInt16().toShort()
        // 如果字形轮廓数大于非复合字形中包含的最大轮廓数，则说明该字形无效。
        if (glyph.numberOfContours > maxp.maxContours) return null
        glyph.xMin = reader.readInt16().toShort()
        glyph.yMin = reader.readInt16().toShort()
        glyph.xMax = reader.readInt16().toShort()
        glyph.yMax = reader.readInt16().toShort()

        // 轮廓数为0时，不需要解析轮廓数据
        if (glyph.numberOfContours.toInt() == 0) return null
        // 读Glyph轮廓数据
        if (glyph.numberOfContours > 0) {
            readSimpleGlyph(reader, glyph) // 简单轮廓
        } else {
            readCompositeGlyph(reader, glyph) // 复合轮廓
        }
        return glyph
    }

    private fun hasGlyphData(index: Int): Boolean {
        if (index + 1 >= loca.size) return false
        return loca[index] != loca[index + 1]
    }

    private fun readSimpleGlyph(reader: BufferReader, glyph: GlyfLayout) {
        val simple = GlyphTableBySimple()
        glyph.glyphSimple = simple
        simple.endPtsOfContours = reader.readUInt16Array(glyph.numberOfContours.toInt())
        simple.instructionLength = reader.readUInt16()
        simple.instructions = reader.readUInt8Array(simple.instructionLength)
        val flagLength = simple.endPtsOfContours[simple.endPtsOfContours.size - 1] + 1
        // 获取轮廓点描述标志
        simple.flags = IntArray(flagLength)
        var n = 0
        while (n < flagLength) {
            val glyphSimpleFlag = reader.readUInt8()
            simple.flags[n] = glyphSimpleFlag
            if ((glyphSimpleFlag and FLAG_REPEAT) == FLAG_REPEAT) {
                var repeat = reader.readUInt8()
                while (repeat > 0) {
                    n++
                    simple.flags[n] = glyphSimpleFlag
                    repeat--
                }
            }
            n++
        }
        // 获取轮廓点描述x轴相对值
        simple.xCoordinates = IntArray(flagLength)
        for (i in 0 until flagLength) {
            when (simple.flags[i] and COORD_X_MASK) {
                COORD_SHORT_NEGATIVE_X ->
                    simple.xCoordinates[i] = -1 * reader.readUInt8()

                COORD_SHORT_POSITIVE_X ->
                    simple.xCoordinates[i] = reader.readUInt8()

                // 点位数据重复上一次数据，那么相对数据变化量就是0
                COORD_REPEAT_X -> simple.xCoordinates[i] = 0

                COORD_INTEGER -> simple.xCoordinates[i] = reader.readInt16()
            }
        }
        // 获取轮廓点描述y轴相对值
        simple.yCoordinates = IntArray(flagLength)
        for (i in 0 until flagLength) {
            when (simple.flags[i] and COORD_Y_MASK) {
                COORD_SHORT_NEGATIVE_Y ->
                    simple.yCoordinates[i] = -1 * reader.readUInt8()

                COORD_SHORT_POSITIVE_Y ->
                    simple.yCoordinates[i] = reader.readUInt8()

                // 点位数据重复上一次数据，那么相对数据变化量就是0
                COORD_REPEAT_Y -> simple.yCoordinates[i] = 0

                COORD_INTEGER -> simple.yCoordinates[i] = reader.readInt16()
            }
        }
    }

    private fun readCompositeGlyph(reader: BufferReader, glyph: GlyfLayout) {
        val components = ArrayList<GlyphTableComponent>()
        glyph.glyphComponent = components
        while (true) {
            val component = GlyphTableComponent()
            component.flags = reader.readUInt16()
            component.glyphIndex = reader.readUInt16()
            when (component.flags and COMPONENT_ARGS_MASK) {
                COMPONENT_ARGS_BYTES -> {
                    component.argument1 = reader.readUInt8()
                    component.argument2 = reader.readUInt8()
                }

                COMPONENT_ARGS_SIGNED_BYTES -> {
                    component.argument1 = reader.readInt8()
                    component.argument2 = reader.readInt8()
                }

                COMPONENT_ARGS_WORDS -> {
                    component.argument1 = reader.readUInt16()
                    component.argument2 = reader.readUInt16()
                }

                COMPONENT_ARGS_SIGNED_WORDS -> {
                    component.argument1 = reader.readInt16()
                    component.argument2 = reader.readInt16()
                }
            }
            when (component.flags and COMPONENT_SCALE_MASK) {
                COMPONENT_SCALE_SINGLE -> {
                    // 有单一比例
                    component.yScale = reader.readUInt16() / F2DOT14_DIVISOR
                    component.xScale = component.yScale
                }

                COMPONENT_SCALE_XY -> {
                    // 有X和Y的独立比例
                    component.xScale = reader.readUInt16() / F2DOT14_DIVISOR
                    component.yScale = reader.readUInt16() / F2DOT14_DIVISOR
                }

                COMPONENT_SCALE_2X2 -> {
                    // 有2x2变换矩阵
                    component.xScale = reader.readUInt16() / F2DOT14_DIVISOR
                    component.scale01 = reader.readUInt16() / F2DOT14_DIVISOR
                    component.scale10 = reader.readUInt16() / F2DOT14_DIVISOR
                    component.yScale = reader.readUInt16() / F2DOT14_DIVISOR
                }
            }
            components.add(component)
            if ((component.flags and COMPONENT_MORE_COMPONENTS) == 0) break
        }
    }

    /**
     * 使用轮廓索引值获取轮廓数据
     *
     * @param glyfId 轮廓索引
     * @return 轮廓数据
     */
    fun getGlyfById(glyfId: Int): String? {
        val glyph = glyfArray.getOrNull(glyfId) ?: return null // 过滤不存在的字体轮廓
        return if (glyph.numberOfContours >= 0) {
            // 简单字形
            val simple = glyph.glyphSimple ?: return null
            val dataCount = simple.flags.size
            val coordinateArray = Array(dataCount) { i ->
                simple.xCoordinates[i].toString() + "," + simple.yCoordinates[i]
            }
            coordinateArray.joinToString("|")
        } else {
            // 复合字形
            val glyphIdList = glyph.glyphComponent.orEmpty().map { g ->
                "{" +
                    "flags:" + g.flags + "," +
                    "glyphIndex:" + g.glyphIndex + "," +
                    "arg1:" + g.argument1 + "," +
                    "arg2:" + g.argument2 + "," +
                    "xScale:" + g.xScale + "," +
                    "scale01:" + g.scale01 + "," +
                    "scale10:" + g.scale10 + "," +
                    "yScale:" + g.yScale + "}"
            }
            "[" + glyphIdList.joinToString(",") + "]"
        }
    }

    private fun parse(buffer: ByteArray) {
        val fontReader = BufferReader(buffer, 0)
        // 读文件头
        fileHeader.sfntVersion = fontReader.readUInt32().toLong()
        fileHeader.numTables = fontReader.readUInt16()
        fileHeader.searchRange = fontReader.readUInt16()
        fileHeader.entrySelector = fontReader.readUInt16()
        fileHeader.rangeShift = fontReader.readUInt16()
        // 获取目录
        for (i in 0 until fileHeader.numTables) {
            val d = Directory()
            d.tableTag = String(fontReader.readByteArray(TABLE_TAG_LENGTH), StandardCharsets.US_ASCII)
            d.checkSum = fontReader.readUInt32()
            d.offset = fontReader.readUInt32()
            d.length = fontReader.readUInt32()
            directorys[d.tableTag] = d
        }

        // 解析表 name  字体信息,包含版权、名称、作者等...
        readNameTable(buffer)
        // 解析表 head  获取 head.indexToLocFormat
        readHeadTable(buffer)
        // 解析表 cmap  Unicode编码->轮廓索引 对照表
        readCmapTable(buffer)
        // 解析表 loca  轮廓数据偏移地址表
        readLocaTable(buffer)
        // 解析表 maxp  获取 maxp.numGlyphs 字体轮廓数量
        readMaxpTable(buffer)
        // 解析表 glyf  字体轮廓数据表,需要解析loca,maxp表后计算
        readGlyfTable(buffer)
        // 建立Unicode&Glyph映射表
        buildMappings()
    }

    private fun buildMappings() {
        val glyfArrayLength = glyfArray.size
        for ((key, value) in unicodeToGlyphId) {
            if (value < glyfArrayLength) {
                val glyfString = getGlyfById(value)
                unicodeToGlyph[key] = glyfString
                if (glyfString != null) {
                    glyphToUnicode[glyfString] = key
                }
            }
        }
        for ((unicode, glyphId) in unicodeToGlyphId) {
            val glyfString = unicodeToGlyph[unicode]
            val canonical = if (glyfString != null) glyphToUnicode[glyfString] else null
            if (canonical != null) {
                glyphIdToUnicode[glyphId] = canonical
            }
        }
    }

    private fun reset() {
        unicodeToGlyph.clear()
        glyphToUnicode.clear()
        unicodeToGlyphId.clear()
        glyphIdToUnicode.clear()
        loca = IntArray(0)
        glyfArray = emptyArray()
    }

    val unicodeToGlyph = HashMap<Int, String?>()
    val glyphToUnicode = HashMap<String, Int>()
    val unicodeToGlyphId = HashMap<Int, Int>()
    val glyphIdToUnicode = HashMap<Int, Int>()

    init {
        runCatching { parse(data) }.onFailure { reset() }
    }

    /**
     * 使用 Unicode 值获查询廓索引
     *
     * @param unicode 传入 Unicode 值
     * @return 轮廓索引
     */
    fun getGlyfIdByUnicode(unicode: Int): Int {
        return unicodeToGlyphId[unicode] ?: 0 // 如果找不到Unicode对应的轮廓索引，就返回默认值0
    }

    /**
     * 使用 Unicode 值查询轮廓数据
     *
     * @param unicode 传入 Unicode 值
     * @return 轮廓数据
     */
    fun getGlyfByUnicode(unicode: Int): String? = unicodeToGlyph[unicode]

    /**
     * 使用轮廓数据反查 Unicode 值
     *
     * @param glyph 传入轮廓数据
     * @return Unicode
     */
    fun getUnicode(glyph: String?): Int {
        return glyphToUnicode[glyph] ?: 0 // 如果轮廓数据找不到对应的Unicode，就返回默认值0
    }

    /**
     * 使用轮廓索引反查 Unicode 值
     *
     * @param glyph 传入轮廓索引
     * @return Unicode
     */
    fun getUnicode(glyph: Int): Int {
        return glyphIdToUnicode[glyph] ?: 0 // 如果轮廓索引找不到对应的Unicode，就返回默认值0
    }

    /**
     * Unicode 空白字符判断
     *
     * @param unicode 字符的 Unicode 值
     * @return true:是空白字符; false:非空白字符
     */
    fun isBlankUnicode(unicode: Int): Boolean = unicode in blankUnicode

    private companion object {
        const val UINT8_MASK = 0xFF
        const val UINT16_MASK = 0xFFFF
        const val SHORT_SIZE_BYTES = 2
        const val INT_SIZE_BYTES = 4
        const val UINT16_LOCA_SCALE = 2
        const val TABLE_TAG_LENGTH = 4
        const val CMAP_FORMAT_HEADER_SIZE = 6
        const val CMAP_FORMAT_0 = 0
        const val CMAP_FORMAT_4 = 4
        const val CMAP_FORMAT_6 = 6
        const val SEGMENT_COUNT_DIVISOR = 2
        const val CMAP_FORMAT4_HEADER_SIZE = 16
        const val CMAP_FORMAT4_SEGMENT_FIELD_BYTES = 8

        // 简单字形 flags 位掩码
        const val FLAG_REPEAT = 0x08
        const val COORD_X_MASK = 0x12
        const val COORD_Y_MASK = 0x24
        const val COORD_SHORT_NEGATIVE_X = 0x02
        const val COORD_SHORT_POSITIVE_X = 0x12
        const val COORD_REPEAT_X = 0x10
        const val COORD_SHORT_NEGATIVE_Y = 0x04
        const val COORD_SHORT_POSITIVE_Y = 0x24
        const val COORD_REPEAT_Y = 0x20
        const val COORD_INTEGER = 0x00

        // 复合字形 flags 位掩码
        const val COMPONENT_ARGS_MASK = 0b11
        const val COMPONENT_ARGS_BYTES = 0b00
        const val COMPONENT_ARGS_SIGNED_BYTES = 0b10
        const val COMPONENT_ARGS_WORDS = 0b01
        const val COMPONENT_ARGS_SIGNED_WORDS = 0b11
        const val COMPONENT_SCALE_MASK = 0b11001000
        const val COMPONENT_SCALE_SINGLE = 0b00001000
        const val COMPONENT_SCALE_XY = 0b01000000
        const val COMPONENT_SCALE_2X2 = 0b10000000
        const val COMPONENT_MORE_COMPONENTS = 0x20
        const val F2DOT14_DIVISOR = 16384.0f

        val blankUnicode = setOf(
            0x0009, // 水平制表符 (Horizontal Tab)
            0x0020, // 空格 (Space)
            0x00A0, // 不中断空格 (No-Break Space)
            0x2002, // En空格 (En Space)
            0x2003, // Em空格 (Em Space)
            0x2007, // 刚性空格 (Figure Space)
            0x200A, // 发音修饰字母的连字符 (Hair Space)
            0x200B, // 零宽空格 (Zero Width Space)
            0x200C, // 零宽不连字 (Zero Width Non-Joiner)
            0x200D, // 零宽连字 (Zero Width Joiner)
            0x202F, // 狭窄不中断空格 (Narrow No-Break Space)
            0x205F, // 中等数学空格 (Medium Mathematical Space)
        )
    }
}
