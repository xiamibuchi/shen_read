package io.shenread.core.epub

import android.graphics.BitmapFactory
import android.util.LruCache
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.getOrElse
import org.readium.r2.shared.util.use as useReadium

/** Only reads a short header of a declared local image. A miss leaves sizing to WebView. */
internal class EpubInlineImageHints(private val publication: Publication) {
    private data class Entry(val size: Size?)
    private val cache = LruCache<String, Entry>(CACHE_ENTRIES)

    suspend fun sizes(raw: String): JSONArray = withContext(Dispatchers.IO) {
        val candidates = runCatching { JSONObject(raw) }.getOrNull()
        val sources = candidates?.optJSONArray("sources") ?: return@withContext JSONArray()
        val base = candidates.optString("base")
        val response = JSONArray()
        for (i in 0 until minOf(sources.length(), MAX_IMAGES)) {
            val source = sources.optString(i)
            localSize(base, source)?.let { size ->
                response.put(JSONArray().put(source).put(size.width).put(size.height))
            }
        }
        response
    }

    private suspend fun localSize(base: String, source: String): Size? {
        if (source.length > MAX_URL_LENGTH || base.length > MAX_URL_LENGTH) return null
        val path = EpubImageUrls.resolve(base, source)?.let(EpubWebResources::canonicalHref) ?: return null
        return (cache.get(path) ?: Entry(probe(path)).also { cache.put(path, it) }).size
    }

    private suspend fun probe(path: String): Size? {
        val link = Url(path)?.let(publication::linkWithHref) ?: return null
        if (link.mediaType?.toString() !in RASTER_TYPES) return null
        val resource = publication.get(link) ?: return null
        return resource.useReadium {
            val length = it.length().getOrElse { return@useReadium null }
            if (length <= 0) return@useReadium null
            val bytes = it.read(0L..minOf(length - 1, HEADER_BYTES - 1)).getOrElse { return@useReadium null }
            imageHeaderSize(bytes)
        }
    }

    companion object {
        private const val CACHE_ENTRIES = 128
        private const val MAX_IMAGES = 6
        private const val MAX_URL_LENGTH = 4096
        private const val HEADER_BYTES = 64L * 1024
        private val RASTER_TYPES = setOf("image/jpeg", "image/png", "image/gif", "image/webp")

        fun collectScript(offset: Int, viewport: Int): String = """
            (function(){
              var top=$offset/devicePixelRatio,size=$viewport/devicePixelRatio;
              var bottom=top+size;
              var sources=[],seen=new Set();
              for(var img of document.images){
                if(!needsHint(img))continue;
                var box=img.getBoundingClientRect(),y=box.top+scrollY;
                if(y+box.height<top-size/2||y>bottom+size/2)continue;
                var src=img.currentSrc||img.src;
                if(src&&!seen.has(src)){sources.push(src);seen.add(src);}
                if(sources.length>=$MAX_IMAGES)break;
              }
              return {base:document.baseURI,sources:sources};
              $NEEDS_HINT
            })();
        """.trimIndent()

        fun applyScript(hints: JSONArray): String = """
            (function(){
              var sizes=new Map($hints.map(function(row){return [row[0],row.slice(1)];}));
              for(var img of document.images){
                var size=sizes.get(img.currentSrc||img.src);
                if(!size||!needsHint(img))continue;
                var width=size[0],height=size[1];
                let oldRatio=img.style.aspectRatio;
                img.style.aspectRatio=width+' / '+height;
                img.addEventListener('load',function(){
                  this.style.aspectRatio=oldRatio;
                  this.style.removeProperty('--shenread-image-width');
                  this.removeAttribute('data-shenread-image-hint');
                },{once:true});
                if(!img.hasAttribute('width')&&!img.hasAttribute('height')){
                  img.setAttribute('data-shenread-image-hint','');
                  img.style.setProperty('--shenread-image-width',width+'px');
                }
              }
              $NEEDS_HINT
            })();
        """.trimIndent()

        const val CSS = ":where(img[data-shenread-image-hint]){width:var(--shenread-image-width);" +
            "max-width:100%;height:auto;}"

        private const val NEEDS_HINT = """
            function needsHint(img){
              return !img.naturalWidth&&!img.hasAttribute('srcset')&&!img.closest('picture,svg')&&
                !(Number(img.getAttribute('width'))>0&&Number(img.getAttribute('height'))>0)&&
                getComputedStyle(img).aspectRatio==='auto';
            }
        """
    }
}

internal fun imageHeaderSize(bytes: ByteArray): Size? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    return if (options.outWidth > 0 && options.outHeight > 0) Size(options.outWidth, options.outHeight) else null
}
