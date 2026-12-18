package io.shenread.core.epub

/** Publication markup stays authoritative. Only overflowing containers get a scroll viewport. */
internal object EpubRichContent {
    fun css(): String = structuralCss + paragraphCss

    private val structuralCss = """
        .shenread-reader-overflow{display:inline-block;inline-size:100%;max-inline-size:100%;
          max-block-size:calc(var(--shenread-reader-block-limit,100vh) - 4em);
          box-sizing:border-box;vertical-align:top;
          overflow:auto!important;break-inside:avoid;overscroll-behavior-inline:contain;
          text-indent:0!important;text-align:start!important}
        .shenread-reader-overflow table{max-width:none!important;max-inline-size:none!important}
        .shenread-reader-overflow td,.shenread-reader-overflow th{overflow-wrap:normal;word-break:normal}
        tr{break-inside:avoid}pre{white-space:pre!important;overflow-wrap:normal!important}
        rt{line-height:normal;text-indent:0!important}
        sup,sub{line-height:0}svg{max-inline-size:100%}
        pre,code,kbd,samp{letter-spacing:normal}math{letter-spacing:normal;text-indent:0}
    """.trimIndent()

    private val paragraphCss = """
        table p,pre p,blockquote p,li p,dt p,dd p,[data-shenread-special] p{
          text-indent:0!important;margin-block:.35em!important;text-align:inherit!important}
        ruby{line-height:normal}rt{font-size:.5em!important;font-size:max(.5em,8px)!important;
          letter-spacing:normal!important}
    """.trimIndent()

    // Idempotent for page-loaded/page-changed; no mutation observer or per-frame DOM work.
    val script = """
        (function(){
          if(!document.body)return false;
          var root=document.documentElement,authored=root.getAttribute('data-shenread-author-root-style');
          if(authored!==null&&!root.hasAttribute('data-shenread-root-restored')){
            var style=document.createElement('span').style;style.cssText=authored;
            for(var i=0;i<style.length;i++){var name=style[i];root.style.setProperty(name,style.getPropertyValue(name),style.getPropertyPriority(name));}
            root.setAttribute('data-shenread-root-restored','1');
          }
          if(!document.documentElement.hasAttribute('data-shenread-rich')){
            document.documentElement.setAttribute('data-shenread-rich','1');
            document.querySelectorAll('a[href]').forEach(function(node){
              var types=(node.getAttribute('epub:type')||'').split(/\s+/);
              var roles=(node.getAttribute('role')||'').split(/\s+/);
              var explicit=types.indexOf('noteref')>=0||roles.indexOf('doc-noteref')>=0;
              var url;try{url=new URL(node.getAttribute('href'),document.baseURI);}catch(error){return;}
              if(url.origin!==location.origin)return;
              if(!explicit&&url.pathname===location.pathname&&url.hash){
                var target;try{target=document.getElementById(decodeURIComponent(url.hash.slice(1)));}catch(error){return;}
                for(var depth=0;target&&depth<12;depth++,target=target.parentElement){
                  var semantics=(target.getAttribute('epub:type')||'')+' '+(target.getAttribute('role')||'');
                  if(/(^|\s)(footnote|endnote|rearnote|doc-footnote|doc-endnote)(\s|$)/.test(semantics)||
                    target.classList.contains('footnote')||target.classList.contains('endnote')){explicit=true;break;}
                }
              }
              if(!explicit)return;
              var style=getComputedStyle(node),parent=getComputedStyle(node.parentElement);
              node.style.fontSize=(parseFloat(style.fontSize)/parseFloat(parent.fontSize))+'em';
              node.style.verticalAlign=style.verticalAlign;
              node.setAttribute('data-shenread-noteref','1');node.setAttribute('role','doc-noteref');
              node.setAttribute('epub:type',types.filter(function(t){return t!=='noteref';}).join(' '));
              node.setAttribute('href','__NOTE_LINK_ORIGIN__'+encodeURIComponent(url.pathname.slice(1)+url.hash));
            });
            document.querySelectorAll('table,pre').forEach(function(node){
              var isTable=node.localName.toLowerCase()==='table';
              if(!isTable&&node.closest('table'))return;
              if(node.parentElement.classList.contains('shenread-reader-overflow'))return;
              var wrap=document.createElement('div');wrap.className='shenread-reader-overflow';
              wrap.setAttribute('role','region');wrap.setAttribute('aria-label',isTable?'表格，可横向滚动':'代码，可横向滚动');
              node.parentNode.insertBefore(wrap,node);wrap.appendChild(node);
            });
            document.querySelectorAll('section,div,blockquote,p').forEach(function(node){
              if((node.getAttribute('epub:type')||'').indexOf('verse')>=0||
                 node.matches('.poem,.poetry,.verse,[style*="white-space"]'))node.setAttribute('data-shenread-special','1');
            });
          }
          var mode=getComputedStyle(document.body).writingMode;
          var vertical=mode.indexOf('vertical')===0||mode.indexOf('sideways')===0;
          document.documentElement.style.setProperty('--shenread-reader-block-limit',
            (window.__shenreadScrollBlockLimit||(vertical?innerWidth:innerHeight))+'px');
          return vertical;
        })();
    """.trimIndent().replace("__NOTE_LINK_ORIGIN__", EpubNoteUrls.LINK_ORIGIN)
}
