package io.shenread.app

import org.json.JSONObject

/** Visible character identity, independent of stored progress and document scroll offsets. */
internal object EpubExperienceScripts {
    val ANCHOR = """
        (function(){
          for(var y of [.35,.5,.65])for(var x of [.5,.65,.35]){
            var range=document.caretRangeFromPoint(innerWidth*x,innerHeight*y);
            if(!range||range.startContainer.nodeType!==3)continue;
            var n=range.startContainer,at=Math.min(range.startOffset,n.length-1);
            if(at<0||!n.textContent.trim())continue;
            range.setStart(n,at);range.setEnd(n,at+1);var r=range.getBoundingClientRect();
            if(r.right<=0||r.left>=innerWidth||r.bottom<=0||r.top>=innerHeight)continue;
            var parent=n.parentElement,path=[],p=parent;
            while(p&&p!==document.body){var index=1,s=p;
              while(s=s.previousElementSibling)if(s.localName===p.localName)index++;
              path.unshift(p.localName+':nth-of-type('+index+')');p=p.parentElement;}
            if(p!==document.body)continue;
            return JSON.stringify({href:location.pathname,selector:'body>'+path.join('>'),
              node:Array.from(parent.childNodes).indexOf(n),offset:at,text:n.textContent.slice(at,at+24)});
          }return null;
        })();
    """.trimIndent()

    fun visible(anchor: JSONObject): String = """
        (function(){var a=$anchor;if(location.pathname!==a.href)return false;
          var e=document.querySelector(a.selector),n=e&&e.childNodes[a.node];
          if(!n||n.nodeType!==3||n.textContent.slice(a.offset,a.offset+24)!==a.text)return false;
          var range=document.createRange();range.setStart(n,a.offset);range.setEnd(n,a.offset+1);
          var r=range.getBoundingClientRect();return r.right>0&&r.left<innerWidth&&r.bottom>0&&r.top<innerHeight;})();
    """.trimIndent()
}
