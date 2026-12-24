package com.qingcheng.browser.core;

/**
 * 图片查看页的 HTML（v1.2.0 引入，v1.3.0 增加双击切换「适应屏幕 / 原始大小」并拆成纯 Java 类便于测试）。
 *
 * 为什么不用 WebView 直接加载图片地址：部分内核（如 WebView 91）会把宽度超过屏幕的图
 * 定位到可视区域下方，用户看到一片全黑。改成极简查看页：黑底、居中、按屏幕自适应。
 *
 * v1.3.0 交互：在图片上「双击」在两种模式之间切换——
 *   - 适应屏幕（默认）：整张图缩放到屏幕内完整可见；
 *   - 原始大小（1:1 像素）：图片按真实像素显示，超出部分可拖动查看（容器可滚动）。
 * 双击切换后右上角短暂提示当前模式；单击不改变状态；双指缩放仍由 WebView 原生支持。
 */
public final class ImageHtml {

    private ImageHtml() {
    }

    public static String escapeAttr(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;")
                .replace("\"", "&quot;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
    }

    /**
     * @param imgUrl 图片的虚拟 HTTPS 地址（LocalAssetServer /files/ 下的文件）
     */
    public static String build(String imgUrl) {
        String safe = escapeAttr(imgUrl);
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0, maximum-scale=8.0, user-scalable=yes\">"
                + "<style>"
                + "html,body{margin:0;padding:0;height:100%;background:#000;}"
                + "body{overflow:hidden;}"
                + "body.fit{display:-webkit-box;display:-webkit-flex;display:flex;"
                + "-webkit-box-align:center;-webkit-align-items:center;align-items:center;"
                + "-webkit-box-pack:center;-webkit-justify-content:center;justify-content:center;}"
                + "body.actual{overflow:auto;-webkit-overflow-scrolling:touch;text-align:left;}"
                + "img{display:block;max-width:100%;max-height:100%;width:auto;height:auto;"
                + "-webkit-user-drag:none;user-select:none;-webkit-user-select:none;}"
                + "body.actual img{max-width:none;max-height:none;width:auto;height:auto;margin:0;}"
                + "body.actual.centered{display:-webkit-box;display:-webkit-flex;display:flex;"
                + "-webkit-box-align:center;-webkit-align-items:center;align-items:center;"
                + "-webkit-box-pack:center;-webkit-justify-content:center;justify-content:center;}"
                + "#tip{position:fixed;top:12px;left:50%;-webkit-transform:translateX(-50%);"
                + "transform:translateX(-50%);background:rgba(0,0,0,.72);color:#fff;"
                + "font:13px/1.4 sans-serif;padding:6px 12px;border-radius:14px;"
                + "opacity:0;pointer-events:none;transition:opacity .18s;z-index:9;}"
                + "#tip.on{opacity:1;}"
                + "</style></head><body class=\"fit\">"
                + "<img id=\"qcimg\" src=\"" + safe + "\" alt=\"\">"
                + "<div id=\"tip\"></div>"
                + "<script>(function(){"
                + "var b=document.body,im=document.getElementById('qcimg'),tp=document.getElementById('tip');"
                + "var mode='fit',tHide=0,tLast=0,lastX=0,lastY=0;"
                + "function tip(t){try{tp.textContent=t;tp.className='on';clearTimeout(tHide);"
                + "tHide=setTimeout(function(){tp.className='';},1200);}catch(e){}}"
                + "function layout(){"
                + "if(mode==='actual'){"
                + "var w=im.naturalWidth||0,h=im.naturalHeight||0;"
                + "var vw=b.clientWidth||window.innerWidth||0,vh=b.clientHeight||window.innerHeight||0;"
                + "b.className=(w>0&&h>0&&w<=vw&&h<=vh)?'actual centered':'actual';"
                + "}else{b.className='fit';}}"
                + "function toggle(){"
                + "mode=(mode==='fit')?'actual':'fit';layout();"
                + "try{window.scrollTo(0,0);}catch(e){}"
                + "tip(mode==='actual'?'原始大小（双击恢复适应屏幕）':'适应屏幕（双击查看原始大小）');}"
                + "function hit(x,y){"
                + "var r=im.getBoundingClientRect();"
                + "return x>=r.left&&x<=r.right&&y>=r.top&&y<=r.bottom;}"
                + "im.addEventListener('load',layout,false);"
                + "document.addEventListener('dblclick',function(e){"
                + "if(!hit(e.clientX,e.clientY)){return;}"
                + "var n=Date.now();if(n-tLast<400){return;}tLast=n;toggle();"
                + "},false);"
                // 部分老内核触摸设备不派发 dblclick（或延迟很长）：自己识别 350ms 内的两次轻点
                + "document.addEventListener('touchend',function(e){"
                + "if(!e.changedTouches||!e.changedTouches.length){return;}"
                + "var t=e.changedTouches[0];if(!hit(t.clientX,t.clientY)){return;}"
                + "var n=Date.now();"
                + "if(n-tLast<350&&Math.abs(t.clientX-lastX)<32&&Math.abs(t.clientY-lastY)<32){"
                + "e.preventDefault();tLast=0;toggle();return;}"
                + "lastX=t.clientX;lastY=t.clientY;tLast=n;"
                + "},false);"
                + "if(im.complete){layout();}"
                + "})();</script></body></html>";
    }
}