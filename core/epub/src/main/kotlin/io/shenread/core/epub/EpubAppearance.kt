@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package io.shenread.core.epub

import io.shenread.core.model.settings.*
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.navigator.preferences.Color
import org.readium.r2.navigator.preferences.ColumnCount
import org.readium.r2.navigator.preferences.Spread
import org.readium.r2.navigator.preferences.Theme
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.data.Container
import org.readium.r2.shared.util.file.FileResource
import org.readium.r2.shared.util.resource.InMemoryResource
import org.readium.r2.shared.util.resource.Resource
import org.readium.r2.shared.util.resource.StringResource
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID

/** Transient inputs. Only pass files resolved from the managed asset repository. */
data class EpubAppearanceResources(val font: File? = null, val background: File? = null)

/** Page pixels depend on scrolling, but not on the presentation used between paginated pages. */
internal fun ReaderSettings.epubContentSettings(): ReaderSettings = copy(
    pageTurnEffect = if (pageTurnEffect ==
        ReaderPageTurnEffect.SCROLL
    ) {
        ReaderPageTurnEffect.SCROLL
    } else {
        ReaderPageTurnEffect.NONE
    },
    pageTurnDurationMs = ReaderSettings.DEFAULT_PAGE_TURN_DURATION_MS,
    eyeComfort = false,
    screenTimeout = ReaderScreenTimeout.SYSTEM,
    followSystemBrightness = true,
    brightness = .5f,
    showChapterName = true,
    showTimeBattery = false,
)

/** Continuous content has one column; chrome and pagination timing cannot change its DOM. */
internal fun ReaderSettings.epubContinuousContentSettings(): ReaderSettings = normalized().copy(
    pageTurnEffect = ReaderPageTurnEffect.SCROLL,
    pageTurnDurationMs = ReaderSettings.DEFAULT_PAGE_TURN_DURATION_MS,
    eyeComfort = false, screenTimeout = ReaderScreenTimeout.SYSTEM,
    followSystemBrightness = true, brightness = .5f,
    showChapterName = true, showTimeBattery = false,
    columnMode = ReaderColumnMode.SINGLE,
    decodeHtmlEntities = true,
)

/** Paint changes retain measured resource heights and the current scroll anchor. */
internal fun ReaderSettings.epubContinuousLayoutSettings(): ReaderSettings = epubContinuousContentSettings().copy(
    theme = ReaderTheme.PAPER,
    background = null,
    nightMode = false,
)

internal fun ReaderSettings.toReadiumAppearance(
    reflowable: Boolean = true,
    columns: Int = 1,
    verticalText: Boolean? = null,
): EpubPreferences {
    val value = normalized()
    val background = value.resolvedBackground()
    return EpubPreferences(
        columnCount = if (columns == 2 && reflowable) ColumnCount.TWO else ColumnCount.ONE,
        spread = if (!reflowable && columns == 2) Spread.ALWAYS else Spread.NEVER,
        scroll = reflowable && value.pageTurnEffect == ReaderPageTurnEffect.SCROLL,
        verticalText = verticalText,
        // Percentage margins are owned by the native reading viewport, independent of font size.
        pageMargins = 0.0,
        publisherStyles = true,
        // Readium serializes RGB only: passing transparent ARGB would paint black before our paper CSS applies.
        backgroundColor = Color(background.backgroundArgb),
        // Reader CSS owns text styles. SDK overrides would erase author relationships before we can inspect them.
        theme = if (!reflowable && background.id == "night") Theme.DARK else Theme.LIGHT,
    )
}

private const val IMAGE_TILE_EDGE = 256

/** Scale the contain/cover result, keeping the image aspect ratio and viewport as the same base. */
internal fun ReaderBackground.epubImageSize(aspectRatio: Double?): String {
    if (imageMode == ReaderImageMode.TILE) return (IMAGE_TILE_EDGE * zoom).toString() + "px auto"
    if (zoom <= 1f || aspectRatio == null) return if (imageMode == ReaderImageMode.FIT) "contain" else "cover"
    val operation = if (imageMode == ReaderImageMode.FIT) "min" else "max"
    return operation + "(" + zoom * 100.0 + "vw," + zoom * 100.0 * aspectRatio + "vh) auto"
}

/** Only three exact session URLs are added; there is no directory, URI or path resolver. */
internal class EpubAppearanceAssets(private val assetLoader: (String) -> ByteArray? = { null }) {
    private val pathPrefix = "shenread-appearance-" + UUID.randomUUID() + "/"
    private val prefix = PACKAGE_BASE_HREF + pathPrefix

    @Volatile private var selected = EpubAppearanceResources()

    @Volatile private var settings = ReaderSettings()

    @Volatile private var fontExtension = "ttf"

    @Volatile private var fontRevision = "0"

    @Volatile private var imageRevision = "0"

    @Volatile private var imageAspect: Double? = null

    @Volatile private var closed = false
    val fontUrl: String get() = prefix + "font-" + settings.fontId + "-" + fontRevision + "." + fontExtension
    val imageUrl: String get() = prefix + "image-" + settings.resolvedBackground().imageId + "-" + imageRevision +
        ".png"
    val paperUrl: String get() = prefix + when (settings.resolvedBackground().texture) {
        ReaderTexture.XUAN -> "xuan.webp"
        ReaderTexture.PARCHMENT -> "parchment.webp"
        else -> "paper.svg"
    }
    val hasFont: Boolean get() = selected.font != null

    fun update(value: ReaderSettings, resources: EpubAppearanceResources) {
        if (closed) return
        settings = value.normalized()
        val font = resources.font?.takeIf {
            isReaderAssetId(settings.fontId) && it.isFile && it.length() in 1..MAX_FONT_BYTES
        }
        val extension = font?.let(::fontType)
        fontExtension = extension ?: "ttf"
        selected = EpubAppearanceResources(
            font?.takeIf { extension != null },
            resources.background?.takeIf {
                settings.resolvedBackground().imageId != null && it.isFile && it.length() in 1..MAX_IMAGE_BYTES
            },
        )
        imageAspect = selected.background?.let(::pngAspect)
        // Managed IDs are content hashes; metadata additionally invalidates accidental in-place replacement.
        fontRevision = assetRevision(selected.font)
        imageRevision = assetRevision(selected.background)
    }

    private fun assetRevision(file: File?): String =
        file?.let { it.length().toString() + "_" + it.lastModified() } ?: "0"

    fun wrap(delegate: Container<Resource>): Container<Resource> = object : Container<Resource> {
        override val entries: Set<Url> get() = delegate.entries + listOfNotNull(
            paperUrl,
            fontUrl.takeIf { selected.font != null },
            imageUrl.takeIf { selected.background != null },
        ).mapNotNull { Url.fromDecodedPath(it.removePrefix(PACKAGE_BASE_HREF)) }
        override fun get(url: Url): Resource? {
            if (closed) return null
            // WebViewServer uses absolute hrefs for unlisted resources and manifest-relative
            // hrefs for listed resources. Accept only the same exact resource in both forms.
            val path = url.toString().removePrefix(PACKAGE_BASE_HREF).removePrefix("/")
            return when (path) {
                fontUrl.removePrefix(PACKAGE_BASE_HREF) -> selected.font?.let(::FileResource)

                imageUrl.removePrefix(PACKAGE_BASE_HREF) -> selected.background?.let(::FileResource)

                paperUrl.removePrefix(PACKAGE_BASE_HREF) -> if (paperUrl.endsWith(".svg")) {
                    StringResource(PAPER_SVG)
                } else {
                    settings.resolvedBackground().texture.assetPath?.let(assetLoader)?.let { InMemoryResource(it) }
                }

                else -> if (path.startsWith(pathPrefix)) null else delegate[url]
            }
        }
        override fun close() {
            closed = true
            selected = EpubAppearanceResources()
            delegate.close()
        }
    }

    fun css(reflowable: Boolean, nativeBackground: Boolean = false): String {
        if (!reflowable) return ""
        val value = settings
        val background = value.resolvedBackground()
        return buildString {
            selected.font?.let {
                append("@font-face{font-family:ShenReadManagedFont;src:url('")
                append(fontUrl).append("');font-display:swap;}")
            }
            append("html{background-color:").append(hex(background.backgroundArgb)).append("!important;")
            val image = when {
                selected.background != null -> imageUrl
                background.texture != ReaderTexture.NONE -> paperUrl
                else -> null
            }
            if (image == null) {
                append("background-image:none!important;")
            } else {
                val alpha = 1f - background.opacity
                val colour = background.backgroundArgb
                val mask = "rgba(" + (colour shr RED_SHIFT and CHANNEL_MASK) + "," +
                    (colour shr GREEN_SHIFT and CHANNEL_MASK) + "," + (colour and CHANNEL_MASK) + "," + alpha + ")"
                append("background-image:linear-gradient(" + mask + "," + mask + "),url('" + image + "')!important;")
                val repeated = selected.background == null || background.imageMode == ReaderImageMode.TILE
                append("background-repeat:").append(if (repeated) "repeat" else "no-repeat").append("!important;")
                append("background-position:" + background.cropX * 100 + "% " + background.cropY * 100 + "%!important;")
                // Keep a valid base mode on old WebViews lacking CSS min()/max().
                if (selected.background != null && background.imageMode != ReaderImageMode.TILE) {
                    append("background-size:" + if (background.imageMode == ReaderImageMode.FIT) "contain" else "cover")
                    append("!important;")
                }
                val size = backgroundSize(background)
                append("background-size:" + size + "!important;")
            }
            append("}")
            append("::selection{background-color:rgba(54,89,76,0.314)!important;}")
            append("body{background-color:transparent!important;}")
            // The native viewport owns margins on every page, not only the chapter start/end.
            append("body{padding-top:0!important;padding-bottom:0!important;}")
        } + nativePaperCss(nativeBackground)
    }

    private fun nativePaperCss(enabled: Boolean) =
        if (enabled) "html{background-color:transparent!important;background-image:none!important;}" else ""

    private fun hex(colour: Int) = "#" + (colour and RGB_MASK).toString(HEX_RADIX).padStart(HEX_LENGTH, '0')

    private fun backgroundSize(background: ReaderBackground): String = when {
        selected.background != null -> background.epubImageSize(imageAspect)
        background.texture == ReaderTexture.PAPER -> "96px 96px"
        else -> "512px 512px"
    }

    private fun fontType(file: File): String? = runCatching {
        val header = ByteArray(4)
        file.inputStream().use { if (it.read(header) != header.size) return@runCatching null }
        when {
            header.contentEquals(byteArrayOf(0, 1, 0, 0)) -> "ttf"
            String(header, Charsets.US_ASCII) == "true" -> "ttf"
            String(header, Charsets.US_ASCII) == "OTTO" -> "otf"
            else -> null
        }
    }.getOrNull()

    /** Managed images are PNG. Read only its fixed-size IHDR, never decode a bitmap here. */
    private fun pngAspect(file: File): Double? = runCatching {
        val header = ByteArray(PNG_HEADER_BYTES)
        file.inputStream().use { if (it.read(header) != header.size) return@runCatching null }
        if (!header.copyOfRange(0, PNG_SIGNATURE.size).contentEquals(PNG_SIGNATURE)) return@runCatching null
        val bounds = ByteBuffer.wrap(header, PNG_WIDTH_OFFSET, PNG_BOUNDS_BYTES)
        val width = bounds.int
        val height = bounds.int
        if (width <= 0 || height <= 0) null else width.toDouble() / height
    }.getOrNull()

    private companion object {
        const val PACKAGE_BASE_HREF = "https://readium_package/"
        const val RED_SHIFT = 16
        const val GREEN_SHIFT = 8
        const val CHANNEL_MASK = 255
        const val RGB_MASK = 0xffffff
        const val HEX_RADIX = 16
        const val HEX_LENGTH = 6
        const val PNG_HEADER_BYTES = 24
        const val PNG_WIDTH_OFFSET = 16
        const val PNG_BOUNDS_BYTES = 8
        val PNG_SIGNATURE = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
        const val MAX_FONT_BYTES = 32L * 1024 * 1024
        const val MAX_IMAGE_BYTES = 8L * 1024 * 1024

        // Independently authored, seamless low-contrast fibers, generated once rather than per page/frame.
        val PAPER_SVG = buildString {
            append("<svg xmlns='http://www.w3.org/2000/svg' width='96' height='96'>")
            for (index in 0 until 80) {
                val x = index * 37 % 96
                val y = index * 53 % 96
                append("<path d='M" + x + " " + y + " h2' stroke='black' stroke-opacity='.3'/>")
            }
            append("</svg>")
        }
    }
}
