package io.shenread.core.epub

/** Standalone illustration layout; mixed text and images keep the publisher's layout. */
internal object EpubFlowImageLayout {
    val script = """
        (function(){
          var body=document.body;
          if(!body||body.getAttribute('data-shenread-gallery')==='1')return;
          var images=Array.from(body.querySelectorAll('img'));
          if(!images.length||(body.textContent||'').replace(/[\s\u200b]/g,''))return;
          if(images.length===1){
            var image=images[0];
            var width=image.naturalWidth||Number(image.getAttribute('width'));
            var height=image.naturalHeight||Number(image.getAttribute('height'));
            if(width>=300&&height>=300)document.documentElement.setAttribute('data-shenread-image-page','1');
            return;
          }
          // Leave other embedded content and publisher-defined layouts alone.
          var allowed='img,picture,source,div,p,span,a,figure,section,article,main,br,wbr';
          if(Array.from(body.querySelectorAll('*')).some(function(node){return !node.matches(allowed);}))return;
          var counts=new Map();
          images.forEach(function(image){
            for(var node=image;node!==body;node=node.parentElement){
              counts.set(node,(counts.get(node)||0)+1);
            }
          });
          images.forEach(function(image,index){
            var panel=image;
            for(var node=image;node!==body;node=node.parentElement){
              if(counts.get(node)===1)panel=node;
              if(!node.matches('picture'))node.setAttribute('data-shenread-gallery-path','1');
            }
            panel.setAttribute('data-shenread-gallery-panel',index===0?'first':'next');
          });
          body.setAttribute('data-shenread-gallery','1');
        })();
    """.trimIndent()

    const val SINGLE_SCROLL_CSS = "html[data-shenread-image-page] img{" +
        "width:100%!important;max-width:100%!important;height:auto!important;max-height:none!important;}"

    fun galleryCss(paginated: Boolean): String = GALLERY_CSS + if (paginated) PAGINATED_GALLERY_CSS else ""

    private val GALLERY_CSS = """
        body[data-shenread-gallery] [data-shenread-gallery-path] {
          display:block!important; float:none!important; box-sizing:border-box!important;
          margin:0!important; padding:0!important; border:0!important; width:auto!important;
          min-width:0!important; max-width:none!important; height:auto!important;
          min-height:0!important; max-height:none!important; text-indent:0!important;
        }
        body[data-shenread-gallery] [data-shenread-gallery-panel] {break-inside:avoid!important;}
        body[data-shenread-gallery] img[data-shenread-gallery-path] {
          width:100%!important; max-width:100%!important; margin-inline:auto!important;
        }
    """.trimIndent()

    private val PAGINATED_GALLERY_CSS = """
        body[data-shenread-gallery] {margin-block:0!important;}
        body[data-shenread-gallery] [data-shenread-gallery-panel="next"] {break-before:column!important;}
        body[data-shenread-gallery] img[data-shenread-gallery-path] {
          max-height:calc(100vh - 4px)!important; object-fit:contain!important; object-position:center!important;
        }
    """.trimIndent()
}
