package io.shenread.core.epub

import io.shenread.core.model.book.EpubLocation
import org.json.JSONObject

/** Event-driven correction, scoped to one document/target and disconnected on user navigation. */
internal object EpubNavigationAnchorScript {
    const val CLEAR = "window.__shenreadNavigationAnchor?.cancel();"

    fun state(token: Long) = "(function(){var a=window.__shenreadNavigationAnchor;return !a||a.id!==$token?'missing':" +
        "!a.active?'cancelled':a.failed?'failed':a.ready?'ready':'pending';})()"

    fun install(location: EpubLocation, token: Long): String {
        val locator = location.toReadium()?.toJSON() ?: return "false"
        val href = JSONObject.quote(location.href.substringBefore('#'))
        return """
            (function(){
              function decoded(v){try{return decodeURI(v);}catch(ignore){return v;}}
              if(!decoded(location.href.split('#')[0]).endsWith('/'+decoded($href))||!window.readium||!readium.scrollToLocator)return false;
              var old=window.__shenreadNavigationAnchor;
              if(old&&old.id===$token&&old.active){old.schedule();return true;}
              if(old)old.cancel();
              var locator=$locator,e=null,l=locator.locations||{};
              try{if(l.cssSelector)e=document.querySelector(l.cssSelector);}catch(ignore){}
              if(!e)for(var id of l.fragments||[]){e=document.getElementById(id);if(e)break;}
              if(!e&&typeof l.progression!=='number')return false;
              var range=null,needle=(locator.text||{}).highlight,before=(locator.text||{}).before;
              if(needle&&e){
                var text=e.textContent,at=text.indexOf(needle);
                if(before){var context=text.indexOf(before+needle);if(context>=0)at=context+before.length;}
                if(at>=0){var walk=document.createTreeWalker(e,NodeFilter.SHOW_TEXT),n;
                  while(n=walk.nextNode()){if(at<n.length){range=document.createRange();range.setStart(n,at);
                    range.setEnd(n,Math.min(n.length,at+1));break;}at-=n.length;}}
              }
              var a={id:$token,active:true,ready:false,failed:false,frame:0,corrections:0},pressPoint=null;
              window.__shenreadNavigationAnchor=a;
              function visible(){
                if(!e)return true;
                var width=document.documentElement.getBoundingClientRect().width;
                width=Math.min(width,innerWidth);
                return Array.from((range||e).getClientRects()).some(function(r){return Math.min(r.right,width)-Math.max(r.left,0)>=1/devicePixelRatio&&
                  Math.min(r.bottom,innerHeight)-Math.max(r.top,0)>=1/devicePixelRatio;});
              }
              function align(){
                a.frame=0;if(!a.active||window.__shenreadNavigationAnchor!==a)return;
                if(pressPoint)return;
                if(document.fonts&&document.fonts.status!=='loaded')return;
                if(!document.getElementById('shenread-reader-appearance'))return;
                if(a.corrections++>=8){a.failed=true;a.cancel();return;}
                var mode=getComputedStyle(document.body).writingMode;
                var scrolling=getComputedStyle(document.documentElement).getPropertyValue('--USER__view').trim()==='readium-scroll-on';
                if(scrolling&&/^(vertical|sideways)/.test(mode)){
                  if(e){var rect=(range||e).getBoundingClientRect();
                    document.scrollingElement.scrollLeft+=mode.endsWith('-lr')?rect.left:rect.right-innerWidth;
                  }else{var root=document.scrollingElement;
                    root.scrollLeft=(mode.endsWith('-lr')?1:-1)*Math.min(root.scrollWidth-innerWidth,root.scrollWidth*l.progression);}
                }else if(e)readium.scrollToLocator(locator);else readium.scrollToPosition(l.progression);
                a.ready=visible();
                if(a.ready)a.corrections=0;
                if(!a.ready)a.schedule();
              }
              a.schedule=function(){
                if(!a.active||a.failed)return;a.ready=false;
                if(a.frame)cancelAnimationFrame(a.frame);
                // Readium also normalizes page offsets in its resize RAF. Anchor after that pass.
                a.frame=requestAnimationFrame(function(){a.frame=requestAnimationFrame(align);});
              };
              var observer=new ResizeObserver(a.schedule);
              observer.observe(document.body);observer.observe(document.documentElement);
              function press(event){
                if(event.touches&&event.touches.length>1){a.cancel();return;}
                var p=event.touches?event.touches[0]:event;pressPoint={x:p.clientX,y:p.clientY};
              }
              function move(event){
                var p=event.touches?event.touches[0]:event;
                if(pressPoint&&p&&(Math.abs(p.clientX-pressPoint.x)>8||Math.abs(p.clientY-pressPoint.y)>8))a.cancel();
              }
              function release(){pressPoint=null;if(a.active)a.schedule();}
              function key(event){if(['ArrowLeft','ArrowRight','ArrowUp','ArrowDown','PageUp','PageDown','Home','End',' '].includes(event.key))a.cancel();}
              var inputs=[['pointerdown',press],['touchstart',press],['pointermove',move],['touchmove',move],
                ['pointerup',release],['touchend',release],['pointercancel',release],['touchcancel',release],
                ['wheel',function(){a.cancel();}],['keydown',key]];
              a.cancel=function(){
                if(!a.active)return;a.active=false;observer.disconnect();
                if(a.frame)cancelAnimationFrame(a.frame);
                window.removeEventListener('resize',a.schedule);
                if(document.fonts)document.fonts.removeEventListener('loadingdone',a.schedule);
                for(var pair of inputs)window.removeEventListener(pair[0],pair[1],true);
              };
              for(var pair of inputs)window.addEventListener(pair[0],pair[1],{capture:true,passive:true});
              window.addEventListener('resize',a.schedule);
              if(document.fonts){document.fonts.addEventListener('loadingdone',a.schedule);
                document.fonts.ready.then(function(){if(a.active)a.schedule();});}
              a.schedule();return true;
            })()
        """.trimIndent()
    }
}
