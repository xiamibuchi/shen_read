package io.shenread.core.epub

import io.shenread.core.model.book.EpubLocation
import org.json.JSONObject

/** DOM anchors reference the original resource; list row numbers and pixels never become identity. */
internal object EpubScrollLocators {
    fun topScript(location: EpubLocation): String =
        "(function(){var e=null;try{e=document.querySelector(" + JSONObject.quote(location.cssSelector.orEmpty()) +
            ");}catch(ignore){}" +
            "var fragment=" + JSONObject.quote(location.fragments.firstOrNull().orEmpty()) + ";" +
            "if(!e&&fragment)e=document.getElementById(fragment);if(!e)return -1;" +
            "var needle=" + JSONObject.quote(location.highlight.orEmpty()) + ",before=" +
            JSONObject.quote(location.before.orEmpty()) +
            ";" +
            "if(needle){var text=e.textContent,at=text.indexOf(needle);" +
            "if(before){var context=text.indexOf(before+needle);if(context>=0)at=context+before.length;}" +
            "if(at>=0){var walk=document.createTreeWalker(e,NodeFilter.SHOW_TEXT),node;" +
            "while(node=walk.nextNode()){if(at<node.length){var r=document.createRange();r.setStart(node,at);" +
            "r.setEnd(node,Math.min(node.length,at+1));" +
            "return (r.getBoundingClientRect().top+scrollY)*devicePixelRatio;}" +
            "at-=node.length;}}}" +
            "return (e.getBoundingClientRect().top+scrollY)*devicePixelRatio;})()"

    fun locationScript(top: Int): String = "(function(){var y=" + top + "/devicePixelRatio-scrollY,r=null;" +
        "for(var scan=Math.max(1,y+1);scan<Math.min(innerHeight,y+300);scan+=8){" +
        "var hit=document.caretRangeFromPoint(Math.max(24,innerWidth*.15),scan);" +
        "if(hit&&hit.startContainer.nodeType===3&&" +
        "hit.startContainer.textContent.slice(hit.startOffset,hit.startOffset+32).trim()){r=hit;break;}}" +
        "if(!r)return {};var n=r.startContainer,e=n.parentElement,parts=[];" +
        "for(var p=e;p&&p.nodeType===1;p=p.parentElement){if(p.id){parts.unshift('#'+CSS.escape(p.id));break;}" +
        "var at=1;for(var q=p.previousElementSibling;q;q=q.previousElementSibling)" +
        "if(q.localName===p.localName)at++;" +
        "parts.unshift(p.localName+':nth-of-type('+at+')');}" +
        "var text=n.nodeType===3?n.textContent:'',at=r.startOffset;return {selector:parts.join('>')," +
        "highlight:text.slice(at,at+32),before:text.slice(Math.max(0,at-16),at),after:text.slice(at+32,at+48)};})()"
}
