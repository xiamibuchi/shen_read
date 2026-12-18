package io.shenread.feature.reader.danmaku

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import javax.xml.parsers.SAXParserFactory
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** One parsed danmaku item. Times are milliseconds from the media start. */
data class DanmakuItem(val timeMs: Long, val mode: Int, val size: Float, val color: Int, val text: String)

object DanmakuParser {
    const val MAX_XML_BYTES = 2 * 1024 * 1024
    const val MAX_ITEMS = 20_000
    const val MAX_TEXT_CODE_POINTS = 160

    fun parse(xml: String): List<DanmakuItem> {
        if (xml.isBlank() || xml.toByteArray(Charsets.UTF_8).size > MAX_XML_BYTES ||
            xml.contains("<!DOCTYPE", ignoreCase = true)
        ) {
            return emptyList()
        }
        val result = ArrayList<DanmakuItem>(min(MAX_ITEMS, 512))
        val handler = Handler(result)
        return try {
            val reader = SAXParserFactory.newInstance().apply { isNamespaceAware = false }
                .newSAXParser().xmlReader
            runCatching { reader.setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { reader.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { reader.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            reader.contentHandler = handler
            reader.parse(InputSource(StringReader(xml)))
            result.sortBy { it.timeMs }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    private class Handler(private val result: MutableList<DanmakuItem>) : DefaultHandler() {
        private var current: Pending? = null
        private val text = StringBuilder()

        override fun resolveEntity(publicId: String?, systemId: String?): InputSource = InputSource(StringReader(""))

        override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes) {
            if (qName != "d" || result.size >= MAX_ITEMS) return
            val p = attributes.getValue("p")?.split(',') ?: return
            val seconds = p.getOrNull(0)?.toDoubleOrNull() ?: return
            if (!seconds.isFinite() || seconds < 0 || seconds > MAX_TIMELINE_SECONDS) return
            val mode = p.getOrNull(1)?.toIntOrNull() ?: 1
            if (mode !in 1..MAX_MODE) return
            val size = (p.getOrNull(2)?.toFloatOrNull() ?: DEFAULT_INPUT_TEXT_SIZE)
                .coerceIn(MIN_INPUT_TEXT_SIZE, MAX_INPUT_TEXT_SIZE)
            val color = p.getOrNull(3)?.toLongOrNull()?.let { value ->
                (value and 0x00ffffffL).toInt() or Color.BLACK
            } ?: Color.WHITE
            current = Pending((seconds * 1000).toLong(), mode, size, color)
            text.setLength(0)
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (current == null) return
            val remaining = MAX_TEXT_CODE_POINTS - text.codePointCount(0, text.length)
            if (remaining > 0) text.append(String(ch, start, length).takeCodePoints(remaining))
        }

        override fun endElement(uri: String?, localName: String?, qName: String) {
            if (qName != "d") return
            val item = current
            current = null
            val value = text.toString().replace('\n', ' ').trim()
            if (item != null && value.isNotEmpty() && result.size < MAX_ITEMS) {
                result += DanmakuItem(item.timeMs, item.mode, item.size, item.color, value)
            }
            text.setLength(0)
        }

        private data class Pending(val timeMs: Long, val mode: Int, val size: Float, val color: Int)
    }
}

private fun String.takeCodePoints(limit: Int): String {
    if (codePointCount(0, length) <= limit) return this
    val end = offsetByCodePoints(0, limit)
    return substring(0, end)
}

/** Bounded canvas overlay. It never handles input and is driven by absolute player position. */
class DanmakuView : View {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }
    private var items: List<DanmakuItem> = emptyList()
    private var positionMs = 0L
    private var playing = false
    private var speed = 1f
    private var opacity = .5f
    private var laneCount = 1
    private var widths = FloatArray(0)
    private var laneFor = IntArray(0)
    private var lastFrameNs = 0L

    constructor(context: android.content.Context) : super(context) {
        setLayerType(View.LAYER_TYPE_HARDWARE, null)
        isClickable = false
    }

    fun setOpacity(value: Float) {
        val next = value.coerceIn(.1f, 1f)
        if (opacity == next) return
        opacity = next
        invalidate()
    }

    fun setItems(value: List<DanmakuItem>) {
        if (items === value || items == value) return
        items = value
        rebuildLayout()
        invalidate()
    }

    fun setPlayback(position: Long, isPlaying: Boolean, playbackSpeed: Float) {
        positionMs = position.coerceAtLeast(0)
        playing = isPlaying
        speed = playbackSpeed.coerceIn(MIN_PLAYBACK_SPEED, MAX_PLAYBACK_SPEED)
        if (playing) {
            if (lastFrameNs == 0L) lastFrameNs = System.nanoTime()
            postInvalidateOnAnimation()
        } else {
            lastFrameNs = 0L
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = rebuildLayout()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (items.isEmpty() || width <= 0 || height <= 0) return
        val window = VISIBLE_WINDOW_MILLIS
        var drawn = 0
        items.forEachIndexed { index, item ->
            if (drawn >= MAX_VISIBLE_ITEMS || item.timeMs > positionMs + EARLY_DISPLAY_MILLIS) return@forEachIndexed
            if (item.timeMs + window < positionMs) return@forEachIndexed
            drawn++
            paint.textSize =
                item.size.coerceIn(
                    MIN_RENDER_TEXT_SIZE,
                    (height / TEXT_HEIGHT_DIVISOR).coerceAtLeast(MIN_RENDER_TEXT_SIZE),
                )
            val age = (positionMs - item.timeMs).coerceIn(0, window).toFloat() / window
            val lane = laneFor.getOrElse(index) { index % laneCount }
            val baseline = paint.textSize * (lane + 1) + BASELINE_PADDING
            val x = when (item.mode) {
                MODE_BOTTOM -> (width - (widths.getOrElse(index) { 0f })) / 2f
                MODE_TOP -> (width - (widths.getOrElse(index) { 0f })) / 2f
                MODE_REVERSE -> width * age - widths.getOrElse(index) { 0f }
                else -> width - (width + widths.getOrElse(index) { 0f }) * age
            }
            val y = if (item.mode == MODE_BOTTOM) height - paint.textSize * (lane + 1) else baseline
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = OUTLINE_WIDTH
            paint.color = Color.argb((OUTLINE_ALPHA * opacity).roundToInt(), 0, 0, 0)
            canvas.drawText(item.text, x, y, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(
                (Color.alpha(item.color) * opacity).roundToInt(),
                Color.red(item.color),
                Color.green(item.color),
                Color.blue(item.color),
            )
            canvas.drawText(item.text, x, y, paint)
        }
        if (playing) postInvalidateOnAnimation()
    }

    private fun rebuildLayout() {
        laneCount = max(1, (height / LANE_HEIGHT).toInt())
        widths = FloatArray(items.size)
        laneFor = IntArray(items.size)
        paint.textSize = DEFAULT_MEASURE_TEXT_SIZE.coerceIn(
            MIN_RENDER_TEXT_SIZE,
            max(MIN_RENDER_TEXT_SIZE.toInt(), height / TEXT_HEIGHT_DIVISOR.toInt()).toFloat(),
        )
        val laneEnds = FloatArray(laneCount)
        val fixedLane = IntArray(MAX_MODE + 1)
        items.forEachIndexed { index, item ->
            paint.textSize = item.size.coerceIn(MIN_RENDER_TEXT_SIZE, MAX_MEASURE_TEXT_SIZE)
            widths[index] = paint.measureText(item.text)
            val lane = if (item.mode == MODE_BOTTOM || item.mode == MODE_TOP) {
                fixedLane[item.mode]++ % laneCount
            } else {
                laneEnds.indices.minByOrNull { laneEnds[it].toInt() } ?: 0
            }
            laneFor[index] = lane
            if (item.mode != MODE_BOTTOM && item.mode != MODE_TOP) {
                laneEnds[lane] = laneEnds[lane] + widths[index] + SCROLLING_LANE_GAP
            }
        }
    }
}

private const val MAX_TIMELINE_SECONDS = 86_400 * 30
private const val MODE_BOTTOM = 4
private const val MODE_TOP = 5
private const val MODE_REVERSE = 6
private const val MAX_MODE = MODE_REVERSE
private const val DEFAULT_INPUT_TEXT_SIZE = 25f
private const val MIN_INPUT_TEXT_SIZE = 10f
private const val MAX_INPUT_TEXT_SIZE = 64f
private const val MIN_RENDER_TEXT_SIZE = 14f
private const val TEXT_HEIGHT_DIVISOR = 18f
private const val BASELINE_PADDING = 6f
private const val DEFAULT_MEASURE_TEXT_SIZE = 24f
private const val MAX_MEASURE_TEXT_SIZE = 42f
private const val LANE_HEIGHT = 34f
private const val SCROLLING_LANE_GAP = 48f
private const val OUTLINE_WIDTH = 3f
private const val OUTLINE_ALPHA = 210
private const val MIN_PLAYBACK_SPEED = .25f
private const val MAX_PLAYBACK_SPEED = 4f
private const val VISIBLE_WINDOW_MILLIS = 10_000L
private const val EARLY_DISPLAY_MILLIS = 800L
private const val MAX_VISIBLE_ITEMS = 48
