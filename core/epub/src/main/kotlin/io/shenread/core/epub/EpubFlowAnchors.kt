package io.shenread.core.epub

import org.json.JSONObject

/** Session-only geometry. Persisted positions remain original-publication EpubLocations. */
internal object EpubFlowAnchors {
    fun capture(rowTop: Int): String = """
        (function(){
          var scale=devicePixelRatio,r=null;
          for(var y=Math.max(0,-($rowTop)/scale)+2;y<innerHeight-2;y+=8){
            var hit=document.caretRangeFromPoint(Math.max(24,innerWidth*.15),y);
            if(!hit||hit.startContainer.nodeType!==3)continue;
            var n=hit.startContainer,at=Math.min(hit.startOffset,n.length-1);
            if(at>=0&&n.textContent.slice(at,at+32).trim()){hit.setStart(n,at);r=hit;break;}
          }
          if(!r)return null;
          var n=r.startContainer,e=n.parentElement,parts=[];
          for(var p=e;p&&p.nodeType===1;p=p.parentElement){
            if(p.id){parts.unshift('#'+CSS.escape(p.id));break;}
            var at=1;for(var q=p.previousElementSibling;q;q=q.previousElementSibling)if(q.localName===p.localName)at++;
            parts.unshift(p.localName+':nth-of-type('+at+')');
          }
          r.setEnd(n,Math.min(n.length,r.startOffset+1));
          var value={selector:parts.join('>'),child:Array.from(e.childNodes).indexOf(n),offset:r.startOffset,
            quote:n.textContent.slice(r.startOffset,r.startOffset+32),
            screenPx:r.getBoundingClientRect().top*scale+($rowTop)};
          window.__shenreadFlowAnchor={range:r,screenPx:value.screenPx};return value;
        })();
    """.trimIndent()

    fun restore(value: JSONObject): String = """
        (function(){var v=$value,e=null;try{e=document.querySelector(v.selector);}catch(ignore){}
          var n=e&&e.childNodes[v.child];
          if(!n||n.nodeType!==3||n.textContent.slice(v.offset,v.offset+32)!==v.quote)return null;
          var r=document.createRange();r.setStart(n,v.offset);r.setEnd(n,Math.min(n.length,v.offset+1));
          window.__shenreadFlowAnchor={range:r,screenPx:v.screenPx};
          return {docY:r.getBoundingClientRect().top+scrollY,width:innerWidth,scale:devicePixelRatio};})();
    """.trimIndent()
    const val CLEAR = "window.__shenreadFlowAnchor=null;"
}
