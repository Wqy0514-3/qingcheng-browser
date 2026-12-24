package com.qingcheng.browser;

import com.qingcheng.browser.core.DesktopSpec;

/**
 * 电脑模式的「桌面身份」伪装（v1.0.39）。
 *
 * 为什么需要它：
 *   前面几版已经把「服务器看 UA」和「CSS 断点」这两类判断都覆盖了
 *   （setUserAgentString + 改 viewport），但还有第三类判断没覆盖：
 *   **页面脚本在运行时读浏览器的"硬件能力"，据此决定给手机版还是电脑版**。
 *   常见的判断依据有：
 *     navigator.platform            —— 手机是 "Linux arm64"，电脑是 "Win32"
 *     navigator.maxTouchPoints      —— 手机 > 0，电脑 = 0
 *     'ontouchstart' in window      —— 手机有，电脑没有
 *     window.screen.width           —— 手机是屏幕宽（几百），电脑是窗口宽（上千）
 *     matchMedia('(pointer:coarse)')—— 手机命中，电脑不命中
 *     window.orientation             —— 手机有，电脑没有
 *   这些属性在 WebView 里改不掉（内核给的是真值），只能靠 JS 覆盖。
 *
 * 什么时候执行最有效：
 *   页面自己的脚本往往在 head 最上面就做判断（甚至把结果缓存起来），
 *   等我们注入时它已经决定了"这是手机"。所以这里提供两种注入方式：
 *     1. **文档开始脚本**（WebViewCompat.addDocumentStartJavaScript）：
 *        在页面任何脚本之前执行，且不受页面 CSP 限制 —— 最理想；
 *     2. **HTML 改写时内联注入**（DesktopHtml）：写进 <head>，
 *        对内核不支持文档开始脚本的老机型兜底。
 *   两条路都用同一个脚本体，重复执行有幂等保护，不会叠加。
 *
 * 怎么判断「现在是电脑模式」：
 *   用 navigator.userAgent 自己判断（电脑模式下的 UA 是我们设的 Windows Chrome，
 *   手机模式是系统自带的 Android UA）。这样不需要额外的原生桥，
 *   文档开始脚本执行时也拿得到。
 */
public final class DesktopFingerprint {

    private DesktopFingerprint() {
    }

    /**
     * 完整的伪装脚本（自带「是不是电脑模式」的判断 + 幂等保护）。
     * 文档开始脚本、HTML 内联注入、事后 evaluateJavascript 三处共用它。
     */
    public static String js() {
        return "(function(){try{"
                + "if(window.__qcDesktopFp){return;}"
                + "var ua=navigator.userAgent||'';"
                + "var desk=/Windows NT|Macintosh|X11|CrOS/.test(ua)"
                + "&&!/Android|iPhone|iPad|iPod|Mobile/i.test(ua);"
                + "if(!desk){return;}"
                + "window.__qcDesktopFp=1;"
                + body()
                + "}catch(e){}})()";
    }

    /** 伪装脚本本体（外部已经判断过「是电脑模式」时直接用这段）。 */
    private static String body() {
        return "var def=function(o,p,g){try{"
                + "Object.defineProperty(o,p,{get:g,configurable:true});}catch(e){}};"
                // ---- 1) 平台与厂商：手机是 "Linux arm64"，电脑是 "Win32" ----
                + "def(Navigator.prototype,'platform',function(){return 'Win32';});"
                + "def(Navigator.prototype,'vendor',function(){return 'Google Inc.';});"
                // ---- 2) 触摸点数：桌面浏览器是 0（很多站点据此判手机）----
                + "def(Navigator.prototype,'maxTouchPoints',function(){return 0;});"
                // ---- 3) 触摸事件痕迹：桌面浏览器没有 ontouchstart ----
                //     实测（Chromium 内核）：
                //       window.ontouchstart      是 window 的「自有属性」→ delete window.ontouchstart
                //       元素上的 ontouchstart     挂在 HTMLElement.prototype 上 → 删原型
                //     页面里 "'ontouchstart' in window" 才是 false。
                + "try{delete window.ontouchstart;}catch(e){}"
                + "try{delete window.ontouchend;}catch(e){}"
                + "try{delete window.ontouchmove;}catch(e){}"
                + "try{delete window.ontouchcancel;}catch(e){}"
                + "try{delete HTMLElement.prototype.ontouchstart;}catch(e){}"
                + "try{delete HTMLElement.prototype.ontouchend;}catch(e){}"
                + "try{delete HTMLElement.prototype.ontouchmove;}catch(e){}"
                + "try{delete HTMLElement.prototype.ontouchcancel;}catch(e){}"
                + "try{delete Element.prototype.ontouchstart;}catch(e){}"
                + "try{delete Document.prototype.ontouchstart;}catch(e){}"
                + "try{delete Window.prototype.ontouchstart;}catch(e){}"
                // ---- 4) 屏幕尺寸：按电脑窗口给（手机是几百，这里给上千）----
                // v1.3.0：数值统一来自 core.DesktopSpec（与 UA / Client Hints / viewport 同源）
                + "var SW=" + DesktopSpec.SCREEN_WIDTH + ",SH=" + DesktopSpec.SCREEN_HEIGHT + ";"
                + "def(Screen.prototype,'width',function(){return SW;});"
                + "def(Screen.prototype,'height',function(){return SH;});"
                + "def(Screen.prototype,'availWidth',function(){return SW;});"
                + "def(Screen.prototype,'availHeight',function(){return SH-40;});"
                + "def(window,'outerWidth',function(){return SW;});"
                + "def(window,'outerHeight',function(){return SH;});"
                // ---- 5) 屏幕方向：桌面浏览器没有 orientation ----
                + "try{delete window.orientation;}catch(e){}"
                // ---- 6) 指针/悬停能力：电脑是 fine + hover，手机是 coarse + none ----
                + "var mm=window.matchMedia;"
                + "if(mm){"
                + "var fake=function(q,m){return{media:q,matches:m,onchange:null,"
                + "addListener:function(){},removeListener:function(){},"
                + "addEventListener:function(){},removeEventListener:function(){},"
                + "dispatchEvent:function(){return false;}};};"
                + "window.matchMedia=function(q){"
                + "var s=String(q||'').toLowerCase().replace(/\\s+/g,' ');"
                + "if(s.indexOf('pointer: coarse')>=0||s.indexOf('any-pointer: coarse')>=0)"
                + "{return fake(q,false);}"
                + "if(s.indexOf('hover: none')>=0||s.indexOf('any-hover: none')>=0)"
                + "{return fake(q,false);}"
                + "if(s.indexOf('pointer: fine')>=0||s.indexOf('any-pointer: fine')>=0)"
                + "{return fake(q,true);}"
                + "if(s.indexOf('hover: hover')>=0||s.indexOf('any-hover: hover')>=0)"
                + "{return fake(q,true);}"
                + "try{return mm.call(window,q);}catch(e){return fake(q,false);}"
                + "};"
                + "}"
                // ---- 7) 桌面 Chrome 有 window.chrome ----
                + "if(!window.chrome){try{window.chrome={runtime:{}};}catch(e){}}"
                // ---- 8) UA Client Hints：无论内核是否原生提供，都补齐桌面 Chrome 值 ----
                // 部分 WebView 没有 navigator.userAgentData；若直接跳过，页面会把“缺失”
                // 当成旧版移动浏览器。这里统一注入 mobile:false / platform:'Windows'。
                + "try{"
                + "var brandShort=" + DesktopSpec.brandsJs(false) + ";"
                + "var brandFull=" + DesktopSpec.brandsJs(true) + ";"
                + "def(Navigator.prototype,'userAgentData',function(){return{"
                + "brands:brandShort,mobile:false,platform:" + jsStr(DesktopSpec.PLATFORM) + ","
                + "getHighEntropyValues:function(){return Promise.resolve({"
                + "architecture:" + jsStr(DesktopSpec.ARCH) + ",bitness:" + jsStr(DesktopSpec.BITNESS)
                + ",brands:brandShort,fullVersionList:brandFull,"
                + "mobile:false,model:" + jsStr(DesktopSpec.MODEL) + ",platform:" + jsStr(DesktopSpec.PLATFORM)
                + ",platformVersion:" + jsStr(DesktopSpec.PLATFORM_VERSION) + ","
                + "uaFullVersion:" + jsStr(DesktopSpec.CHROME_FULL) + "});},"
                + "toJSON:function(){return{brands:brandShort,mobile:false,platform:"
                + jsStr(DesktopSpec.PLATFORM) + "};}"
                + "};});"
                + "}catch(e){}"
                // ---- 9) v1.0.41：兜底提前接管视口 ----
                // 万一某个页面没走到 DesktopHtml 的 HTML 改写（比如 POST 表单导航、
                // Service Worker 生成的页面），这里在「文档开始」的第一时间把
                // width=1600 的 viewport 塞进 head，抢在页面自己的判断脚本之前生效。
                // 正常走过 HTML 改写的页面里这条 meta 已经是对的，这里什么都不改。
                + "try{"
                + "if(window.top===window){"
                + "var want=" + jsStr(DesktopSpec.viewportContent()) + ";"
                + "var vpEnsure=function(){try{"
                + "if(window.__qcDesktopOff)return;"
                + "var head=document.head;if(!head)return;"
                + "var ms=document.getElementsByTagName('meta');"
                + "var found=null,cnt=0;"
                + "for(var i=0;i<ms.length;i++){var nm=ms[i].getAttribute('name');"
                + "if(nm&&nm.toLowerCase()==='viewport'){cnt++;if(!found)found=ms[i];}}"
                + "if(cnt===1&&found.getAttribute('content')===want)return;"
                + "for(var j=ms.length-1;j>=0;j--){var m2=ms[j];"
                + "var n2=m2.getAttribute('name');"
                + "if(n2&&n2.toLowerCase()==='viewport'&&m2.parentNode){"
                + "m2.parentNode.removeChild(m2);}}"
                + "var nm2=document.createElement('meta');"
                + "nm2.setAttribute('name','viewport');"
                + "nm2.setAttribute('content',want);"
                + "head.insertBefore(nm2,head.firstChild);"
                + "}catch(e){}};"
                + "var vpObs=null;"
                + "if(document.head){vpEnsure();}"
                + "else{try{vpObs=new MutationObserver(vpEnsure);"
                + "vpObs.observe(document,{childList:true,subtree:true});}catch(e){}}"
                + "window.addEventListener('DOMContentLoaded',function(){vpEnsure();"
                + "try{if(vpObs)vpObs.disconnect();}catch(e){}});"
                + "setTimeout(function(){vpEnsure();"
                + "try{if(vpObs)vpObs.disconnect();}catch(e){}},3000);"
                + "}"
                + "}catch(e){}";
    }

    /** 把字符串转成单引号 JS 字符串字面量（只用于内部固定配置，仍做基本转义） */
    private static String jsStr(String s) {
        if (s == null) {
            return "''";
        }
        return "'" + s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n").replace("\r", "") + "'";
    }

    /**
     * 往 HTML 的 &lt;head&gt; 里插一段伪装脚本（内核不支持文档开始脚本时兜底）。
     *
     * 插在 &lt;head&gt; 之后、页面自己的脚本之前，这样页面脚本第一次读到
     * navigator.platform 时就已经是桌面值了。
     * 页面有 CSP（script-src 不含 'unsafe-inline'）时这段会被浏览器拦掉——
     * 没关系，文档开始脚本那条路不受 CSP 影响。
     */
    public static String injectIntoHtml(String html) {
        if (html == null) {
            return null;
        }
        String tag = "<script>" + js() + "</script>";
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("(?i)<head[^>]*>").matcher(html);
        if (m.find()) {
            int end = m.end();
            return html.substring(0, end) + tag + html.substring(end);
        }
        // 连 head 都没有：放到最前面（浏览器会自动补 head）
        return tag + html;
    }
}
