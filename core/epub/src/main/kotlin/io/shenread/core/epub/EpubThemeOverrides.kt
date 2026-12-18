package io.shenread.core.epub

import io.shenread.core.model.settings.*

/** Snapshot author relationships before applying the reading baseline; never scan during gestures. */
internal object EpubThemeOverrides {
    fun script(settings: ReaderSettings, nativeBackground: Boolean = false, textScale: Float = 1f): String {
        val value = settings.normalized()
        val background = value.resolvedBackground()
        val family = when (value.fontId) {
            "serif" -> "serif"
            "mono" -> "monospace"
            "system", "sans" -> "sans-serif"
            else -> "ShenReadManagedFont"
        }
        val config = """{"color":"${hex(background.textArgb)}","paper":"${hex(background.backgroundArgb)}",
            "font":"$family","size":${value.textSizeSp * textScale},"weight":${value.fontWeight},
            "line":${value.lineSpacingMultiplier},"letter":${value.letterSpacingEm},
            "paragraph":${value.paragraphSpacingEm},"before":${value.paragraphBeforeDp},
            "indent":${if (value.paragraphIndent.isEmpty()) 0 else 2},"align":"${value.alignment.name.lowercase()}"}"""
            .replace("\n", "")
        return SCRIPT.replace("__CONFIG__", config)
            .replace("__ROOT_BACKGROUND__", if (nativeBackground) "transparent" else hex(background.backgroundArgb))
    }

    private fun hex(value: Int) = "#" + (value and RGB_MASK).toString(HEX_BASE).padStart(HEX_LENGTH, '0')
    private const val RGB_MASK = 0xffffff
    private const val HEX_BASE = 16
    private const val HEX_LENGTH = 6

    private val SCRIPT = """
        (function(){
          if(!document.body)return false;
          var config=__CONFIG__,key=JSON.stringify(config)+'|__ROOT_BACKGROUND__',previous=window.__shenReaderTheme;
          if(previous&&previous.key===key)return true;
          if(previous)previous.records.forEach(function(record){record.props.forEach(function(prop){
            if(prop.value)record.node.style.setProperty(prop.name,prop.value,prop.priority);
            else record.node.style.removeProperty(prop.name);
          });});
          var metrics=JSON.stringify([config.size,config.font,config.weight,config.line,config.letter,
            config.paragraph,config.before,config.indent,config.align]);
          var records=[];window.__shenReaderTheme={key:key,records:records,metrics:metrics};
          var snapshots=new Map(),nodes=[];
          var selector='body,p,div,section,article,aside,main,header,footer,span,a,li,ul,ol,dl,dt,dd,blockquote,table,thead,tbody,tfoot,tr,td,th,caption,h1,h2,h3,h4,h5,h6,pre,code,kbd,samp,strong,b,em,i,small,sup,sub,label,figcaption';
          document.querySelectorAll(selector).forEach(function(node){
            if(node.closest('svg,math,picture,video,audio,canvas,[data-readium-decoration],[data-shenread-search-hit]'))return;
            var s=getComputedStyle(node),p=getComputedStyle(node.parentElement);
            snapshots.set(node,{image:s.backgroundImage,color:s.color,font:s.fontFamily,size:parseFloat(s.fontSize),
              parentSize:parseFloat(p.fontSize),parentFont:p.fontFamily,parentColor:p.color,
              weight:s.fontWeight,parentWeight:p.fontWeight,line:parseFloat(s.lineHeight),
              parentLine:parseFloat(p.lineHeight),align:s.textAlign,parentAlign:p.textAlign,
              indent:parseFloat(s.textIndent)});nodes.push(node);
          });
          var body=snapshots.get(document.body),glyphFonts=[];
          if(document.fonts)Array.from(document.fonts).forEach(function(face){
            var name=face.family.replace(/['"]/g,''),range=face.unicodeRange.replace(/\s/g,'').toUpperCase();
            if(range!=='U+0-10FFFF'&&body.font.indexOf(name)>=0)glyphFonts.push('"'+name+'"');
          });
          function rgb(value){var m=value.match(/[\d.]+/g);return m&&m.length>=3?m.slice(0,3).map(Number):null;}
          function luminance(c){var v=c.map(function(x){x/=255;return x<=.04045?x/12.92:Math.pow((x+.055)/1.055,2.4);});
            return .2126*v[0]+.7152*v[1]+.0722*v[2];}
          var paper=[1,3,5].map(function(at){return parseInt(config.paper.slice(at,at+2),16);}),paperL=luminance(paper);
          function accent(color){
            var c=rgb(color);if(!c||Math.max.apply(null,c)-Math.min.apply(null,c)<16)return null;
            if(paperL>.179)return color;
            var target=255;
            for(var step=0;step<=20;step++){
              var mix=c.map(function(x){return Math.round(x+(target-x)*step/20);}),l=luminance(mix);
              if((Math.max(l,paperL)+.05)/(Math.min(l,paperL)+.05)>=4.5)return 'rgb('+mix.join(',')+')';
            }return config.color;
          }
          var plans=[{node:document.documentElement,props:{'background-color':'__ROOT_BACKGROUND__',color:config.color}}];
          nodes.forEach(function(node){
            var s=snapshots.get(node),tag=node.localName.toLowerCase(),props={'background-color':'transparent'};
            var transparent=/rgba\([^)]*,\s*0\s*\)$/.test(s.color)||s.color==='transparent';
            if(!transparent)props.color=s.color===s.parentColor?'inherit':(accent(s.color)||'inherit');
            if(s.image!=='none'&&!/url\s*\(/i.test(s.image))props['background-image']='none';
            if(tag==='body'){
              props.color=config.color;props['font-family']=glyphFonts.concat([config.font]).join(',');
              props['font-size']=config.size+'px';props['font-weight']=String(config.weight);
              props['line-height']=String(config.line);props['letter-spacing']=config.letter+'em';
              props['text-align']=config.align;props['margin']='0px';props['padding']='0px';
            }else{
              if(s.font===s.parentFont)props['font-family']='inherit';
              if(s.weight===s.parentWeight)props['font-weight']='inherit';
              if(!node.hasAttribute('data-shenread-noteref')){
                var ratio=s.size/s.parentSize;
                props['font-size']=Math.abs(ratio-1)<.01?'inherit':ratio+'em';
              }
              if(!/^(sup|sub)$/.test(tag)&&!node.hasAttribute('data-shenread-noteref')){
                var line=s.line/s.size,parentLine=s.parentLine/s.parentSize;
                props['line-height']=!isFinite(line)||Math.abs(line-parentLine)<.01?'inherit':String(line);
              }
              if(!/^(pre|code|kbd|samp)$/.test(tag))props['letter-spacing']='inherit';
            }
            if(tag==='p'){
              var special=node.closest('table,li,dl,blockquote,pre,figure,figcaption,[data-shenread-special]')||
                node.querySelector('img,svg,picture,video,math')||Math.abs(s.size/s.parentSize-1)>.01||s.indent<0||
                (/^(center|right|end)$/.test(s.align)&&s.align!==s.parentAlign);
              if(!special){
                props['text-indent']=config.indent+'em';props['text-align']=config.align;props['line-height']='inherit';
                props['margin-block-start']=config.before+'px';props['margin-block-end']=config.paragraph+'em';
                props['margin-inline-start']='0px';props['margin-inline-end']='0px';
              }
            }
            plans.push({node:node,props:props});
          });
          plans.forEach(function(plan){var saved=[];Object.keys(plan.props).forEach(function(name){
            saved.push({name:name,value:plan.node.style.getPropertyValue(name),priority:plan.node.style.getPropertyPriority(name)});
            plan.node.style.setProperty(name,plan.props[name],'important');
          });records.push({node:plan.node,props:saved});});
          if(!previous||previous.metrics!==metrics)window.dispatchEvent(new Event('resize'));
          return true;
        })();
    """.trimIndent()
}
