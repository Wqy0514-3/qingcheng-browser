package com.qingcheng.browser;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 电脑版（桌面版）页面的宽度适配——网址浏览页和本地 HTML 页共用这一份实现。
 *
 * 为什么要有这个类：
 *   以前网址页和 HTML 页各自写了一套（一套注入 meta、一套改源码 + overview），
 *   两边的比例经常对不上，用户看到的就是"电脑模式显示不全 / 和电脑上不一样"。
 *   现在两边都走这里，效果完全一致（"网址和 html 同步"）。
 *
 * 电脑模式要同时解决两件事：
 *   1. 布局宽度：页面按 1280 这个"电脑窗口宽度"排版（不是手机宽度），
 *      这样网站的电脑版样式、多栏布局才会出来；
 *   2. 视觉缩放：1280 的排版要缩小到"刚好铺满屏幕"，不然只能看到左边一部分。
 *
 * 为什么是 1280 而不是 1080（v1.0.26 的关键修正）：
 *   绝大多数"响应式"网站是用 CSS 断点区分手机版和电脑版的，最常见的断点是
 *   max-width: 1080px / 1024px / 992px / 768px。我们以前把布局宽度设成 1080，
 *   正好**等于**断点本身（`max-width: 1080px` 对 1080 也是命中的），
 *   于是页面拿到的仍然是手机/平板那套样式——中国商标网就是这样：
 *   它的 CSS 里有 `@media (max-width: 1080px)`，JS 里是
 *   `if (window.innerWidth > 1080) 收起汉堡菜单`。布局宽度 1080 时两条都走移动分支，
 *   用户看到的就是"还是手机版、没变化"。
 *   1280 在所有这些常见断点之上，页面才会切到电脑版排版。
 *
 * 关键教训（真机 + 模拟器反复验证过的）：
 *   缩放比例**不能**提前算。提前算只能用屏幕长边或者旋转前的旧宽度，
 *   算出来的比例和真正可用的宽度差个 10%~20%：偏小就右侧一大块空白，
 *   偏大就右边被裁掉——两种都表现为"显示不全"。
 *   所以这里改成"实测再适配"：页面加载完，用 WebView 此刻真实的宽度
 *   （已经扣掉状态栏、导航栏、挖孔避让）算出缩放，再用 CSS zoom 整页缩放。
 *   屏幕转过来、窗口尺寸变了，再量一次重新适配，永远贴合。
 */
public final class DesktopFit {

    /**
     * 电脑版页面的布局宽度（普通电脑浏览器窗口的逻辑宽度）。
     *
     * 要**严格大于**网站常见的移动断点（1080 / 1024 / 992 / 768），
     * 否则页面还是按手机版排版。以前用 1080，正好卡在
     * `@media (max-width: 1080px)` 的边界上，中国商标网这类站点就一直显示手机版。
     *
     * v1.0.27 起从 1280 提到 1600：
     *   用户反馈"电脑模式还要再缩小一点"。缩小有两种做法——
     *   一种是保留 1280 的布局、把缩放系数压到 85%，但那样页面只占屏幕 85%，
     *   右边会留一条白边（用户会当成"显示不全"）；
     *   另一种是把"电脑窗口"本身放宽：布局 1600、缩放还是按屏幕铺满，
     *   页面照样满屏，但里面的字、图、间距都等比缩小约 20%，
     *   一屏能看到更多内容——这才是真的"像电脑"。
     *   1600 也正好接近 1920 显示器上浏览器窗口的可视宽度。
     *
     *   想再小/再大就只改一个数：统一在 DesktopProfile / core.DesktopSpec 里改，这里只是引用。
     */
    public static final int LAYOUT_WIDTH = DesktopProfile.VIEWPORT_WIDTH;

    // ---------- 诊断页用的运行期状态（v1.3.0 阶段 3） ----------
    private static volatile int diagScalePercent = 0;   // 最近一次设的初始缩放
    private static volatile int diagLayoutWidth = -1;   // 最近一次自检量到的布局宽度

    /** 诊断页展示：初始缩放与最近量到的布局宽度 */
    static String diagnosticsSummary() {
        String scale = diagScalePercent > 0 ? diagScalePercent + "%" : "未设置";
        String width = diagLayoutWidth >= 0 ? diagLayoutWidth + "px" : "尚未检测";
        return "初始缩放 " + scale + " · 最近布局宽度 " + width;
    }

    private DesktopFit() {
    }

    // ============================================================
    //  0. 初始缩放：加载前就定好，第一帧就是完整的
    // ============================================================

    /**
     * 电脑模式下应该用的初始缩放百分比（70 表示 70%）。
     *
     * 为什么要"加载前"就定：靠页面加载完再跑脚本改缩放，时机不可靠——
     * 页面资源多、JS 渲染慢的时候脚本可能跑在布局稳定之前，结果就是
     * 有的网站能缩、有的网站不缩（用户看到的就是"这个网站显示不全"）。
     * View 级 setInitialScale 是加载前设好的，页面第一帧就按这个比例画，
     * 页面里的 JS 也改不掉它。
     *
     * 比例 = WebView 实测可用宽度 / 1280。电脑版是强制横屏的，只要调用时
     * WebView 已经按横屏布局过（Activity 显示中、或转屏完成后），这个宽度
     * 就是准确的，扣掉了状态栏/导航栏/刘海避让。
     *
     * 返回 0 表示现在还量不到宽度（还没布局），调用方应稍后再试。
     */
    public static int initialScalePercent(WebView view) {
        if (view == null) {
            return 0;
        }
        int px = view.getWidth();
        if (px <= 0) {
            // v1.3.0 首屏适配：WebView 还没布局（getWidth()==0）时，电脑版是强制横屏的，
            // 用屏幕长边估算可用宽度，让加载前就能把初始缩放定下来。
            return estimateInitialScalePercent(view.getContext());
        }
        float density = view.getResources().getDisplayMetrics().density;
        if (density <= 0) {
            return 0;
        }
        float cssWidth = px / density;
        return DesktopProfile.initialScalePercent(cssWidth);
    }

    /**
     * 首屏适配（v1.3.0）：还没量到 WebView 实际宽度时，按屏幕长边（横屏方向）估算初始缩放。
     * 比例 = 屏幕长边 dp / 1600，clamp 到 25..100；拿不到资源时返回 0。
     */
    public static int estimateInitialScalePercent(Context ctx) {
        if (ctx == null) {
            return 0;
        }
        try {
            android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            if (dm == null || dm.density <= 0f) {
                return 0;
            }
            float longSide = Math.max(dm.widthPixels, dm.heightPixels) / dm.density;
            return DesktopProfile.initialScalePercent(longSide);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 记住每个 WebView 上次设的初始缩放百分比（WebView 没有 getInitialScale） */
    private static final java.util.WeakHashMap<WebView, Integer> LAST_SCALE =
            new java.util.WeakHashMap<>();

    // ------------------------------------------------------------
    //  页面代次（v1.2.0 阶段 2）：切换页面 / 销毁时作废上一页遗留的延迟任务
    // ------------------------------------------------------------
    /**
     * 每个 WebView 当前页面的代次编号。
     * 每次 onPageStarted（beginPage）或销毁（cancelPending）都会让编号变化/失效，
     * 上一页 postDelayed 出去的注入、适配、首帧轮询发现代次对不上就什么都不做，
     * 避免页面切走后还在对旧 WebView 跑脚本、拖慢新页面加载。
     */
    private static final java.util.WeakHashMap<WebView, int[]> PAGE_TOKEN =
            new java.util.WeakHashMap<>();
    private static int sNextToken = 1;

    private static int tokenOf(WebView view) {
        synchronized (PAGE_TOKEN) {
            int[] t = PAGE_TOKEN.get(view);
            if (t == null || t[0] <= 0) {
                t = new int[]{sNextToken++};
                PAGE_TOKEN.put(view, t);
            }
            return t[0];
        }
    }

    /** 新页面开始加载时调用：让上一页登记的延迟任务全部失效 */
    public static void beginPage(WebView view) {
        if (view == null) {
            return;
        }
        synchronized (PAGE_TOKEN) {
            int[] t = PAGE_TOKEN.get(view);
            if (t == null) {
                PAGE_TOKEN.put(view, new int[]{sNextToken++});
            } else {
                t[0] = sNextToken++;
            }
        }
    }

    /** 销毁 WebView 前调用：作废所有未执行的延迟任务，并释放静态引用 */
    public static void cancelPending(WebView view) {
        if (view == null) {
            return;
        }
        synchronized (PAGE_TOKEN) {
            int[] t = PAGE_TOKEN.get(view);
            if (t != null) {
                t[0] = -1;
            }
            PAGE_TOKEN.remove(view);
        }
    }

    private static boolean isCurrent(WebView view, int token) {
        synchronized (PAGE_TOKEN) {
            int[] t = PAGE_TOKEN.get(view);
            return token > 0 && t != null && t[0] == token;
        }
    }

    /**
     * 按当前实测宽度给 WebView 设好初始缩放（电脑模式用）。
     *
     * 幂等：比例没变就不重复设置，避免触发无意义的重新布局
     * （布局变化又会回调到这里，不幂等会来回抖）。
     */
    public static void applyInitialScale(WebView view) {
        if (view == null) {
            return;
        }
        int pct = initialScalePercent(view);
        if (pct <= 0) {
            return;
        }
        Integer last = LAST_SCALE.get(view);
        if (last != null && last == pct) {
            return;
        }
        LAST_SCALE.put(view, pct);
        diagScalePercent = pct;
        view.setInitialScale(pct);
    }

    // ============================================================
    //  1. 布局宽度：把页面视口改成电脑宽度
    // ============================================================

    /**
     * 生成"把页面视口改成电脑宽度，并一直守住"的注入脚本。
     *
     * 为什么不能"改一次就走"（v1.0.26 之前一直是这么写的，也就是用户看到的
     * "还是手机版、没变化"）：
     *   WebView 是在**解析到 meta viewport 的那一刻**定下布局宽度的。
     *   我们在 onPageStarted 注入时，页面连 documentElement 都还没有，
     *   脚本要么作用在上一张页面上、要么直接抛异常被吞掉；
     *   等到 onPageFinished 再改，页面早就按手机宽度排好版了。
     *   实测（中国商标网）：onPageFinished 时 clientWidth 仍然是 393。
     *
     * 为什么还要 MutationObserver：
     *   不少站点（含中国商标网这类门户）页面里会自己写 meta viewport，
     *   或者由框架在运行期重设（实测最终值是
     *   `width=device-width, initial-scale=1.0, user-scalable=no`）。
     *   只改一次，很容易被它们改回去。这里既立刻改，又监听后续所有改动。
     *
     * 为什么还要 setInterval：
     *   MutationObserver 在某些 WebView 版本上对 meta 的 content 改动不回调，
     *   补一个低频轮询兜底（页面稳定后每秒一次 querySelector，开销可以忽略）。
     */
    public static String viewportJs() {
        String want = DesktopProfile.viewportContent();
        return "(function(){try{"
                // 手机模式下已经被关掉：不再接管（用户切回手机版时置位）
                + "if(window.__qcDesktopOff){return;}"
                // 同一张页面只装一次，避免反复注入叠加定时器
                + "if(window.__qcDesktopGuard){return;}"
                + "window.__qcDesktopGuard=1;"
                // 桌面身份伪装（v1.0.39）：navigator.platform / maxTouchPoints /
                // screen.width / matchMedia(pointer) 这些「页面脚本读硬件能力」
                // 的判断依据，一并改成电脑的值。脚本自带幂等保护。
                // 后面那个分号不能少：脚本以 ")()" 结束，紧跟着 "var" 会被解析成
                // "表达式 var"，直接抛 "Unexpected token 'var'"，整段脚本都不执行。
                + DesktopFingerprint.js() + ";"
                + "var WANT='" + want + "';"
                + "function fix(){try{"
                + "if(window.__qcDesktopOff){return true;}"
                // 有的站点会动态再插一条 device-width 的 viewport（比如搜狐），
                // 放在最后会盖掉我们那条；更关键的是，这条后加的 meta 一旦生效，
                // 内核已经把布局锁成手机宽度，只改 content、不“重建”meta，
                // 内核不会重新选择视口（实测 clientWidth 仍停在 754）。
                // 所以只要发现不止一条、或第一条内容不对，就全部移除、重建一条。
                + "function vpMetas(){var r=[];try{var ms=document.getElementsByTagName('meta');"
                + "for(var vi=0;vi<ms.length;vi++){var vn=ms[vi].getAttribute('name');"
                + "if(vn&&vn.toLowerCase()==='viewport')r.push(ms[vi]);}}catch(e){}return r;}"
                + "var all=vpMetas();"
                + "var first=all.length?all[0]:null;"
                + "var need=!first;"
                + "if(!need){need=all.length>1||first.getAttribute('content')!==WANT;}"
                + "if(need){"
                + "var h=document.head||document.documentElement;"
                + "if(!h){return false;}"
                + "for(var di=all.length-1;di>=0;di--){"
                + "try{var p2=all[di].parentNode;if(p2){p2.removeChild(all[di]);}}catch(e){}"
                + "}"
                + "var nm=document.createElement('meta');"
                + "nm.setAttribute('name','viewport');"
                + "nm.setAttribute('content',WANT);"
                + "h.insertBefore(nm,h.firstChild);"
                // 视口一变，很多站点的 JS 布局（按窗口宽高算的那种）不会自己重算，
                // 表现就是"内容只排了一部分 / 高度还是旧的，滑不动"。
                // 派发一次 resize 让它们重新量一次。
                + "setTimeout(function(){try{window.dispatchEvent(new Event('resize'))}catch(e){}},60);"
                + "}"
                + "return true;"
                + "}catch(e){return false;}}"
                // 盯住这一条 meta 本身：页面改它的 content 时立刻纠正
                + "function watchMeta(){try{"
                + "var ms=vpMetas();"
                + "for(var wi=0;wi<ms.length;wi++){var m=ms[wi];if(!m.__qcWatched){"
                + "m.__qcWatched=1;"
                + "new MutationObserver(later).observe(m,"
                + "{attributes:true,attributeFilter:['content']});"
                + "}"
                + "}}catch(e){}}"
                // v1.0.41：还有站点用 CSS 媒体查询判断触摸设备，比如
                // @media (hover: none) / (pointer: coarse)：JS 里 matchMedia 能骗过，
                // CSS 里内核照样按真实触摸屏匹配 → 电脑模式下仍套用手机样式。
                // 真电脑上这些条件都是 false；这里把样式表里这些媒体条件改写成
                // 恒假（coarse/none）或恒真（fine/hover），让 CSS 也按电脑排版。
                // 同源样式表可直接改 CSSOM；跨域拿不到 cssRules 的样式表跳过。
                + "var cssScans=0,lastCss=0;"
                + "function fixCss(){try{"
                + "var sheets=document.styleSheets;var changed=0;"
                + "function walkCss(rules,depth){"
                + "var ch=0;if(!rules||depth>3)return 0;"
                + "var lim=rules.length;if(lim>20000)lim=20000;"
                + "for(var ri=0;ri<lim;ri++){"
                + "var r=rules[ri];if(!r)continue;var tp=r.type;"
                + "if(tp===4||tp===3){"
                + "var ml=r.media;if(ml){var mt=ml.mediaText||'';"
                + "if(mt&&mt!=='not all'&&/(hover|pointer)\\s*:/i.test(mt)&&!/^\\s*not\\b/i.test(mt)){"
                + "var nt=mt.replace(/\\(\\s*(?:any-)?hover\\s*:\\s*(?:none|on-demand)\\s*\\)/ig,'(min-width: 999999px)')"
                + ".replace(/\\(\\s*(?:any-)?pointer\\s*:\\s*(?:coarse|none)\\s*\\)/ig,'(min-width: 999999px)')"
                + ".replace(/\\(\\s*(?:any-)?hover\\s*:\\s*hover\\s*\\)/ig,'(min-width: 0px)')"
                + ".replace(/\\(\\s*(?:any-)?pointer\\s*:\\s*fine\\s*\\)/ig,'(min-width: 0px)');"
                + "if(nt!==mt){try{ml.mediaText=nt;ch++;}catch(e){}}"
                + "}}}"
                + "if((tp===4||tp===12)&&r.cssRules){try{ch+=walkCss(r.cssRules,depth+1);}catch(e){}}"
                + "}return ch;}"
                + "for(var si=0;si<sheets.length;si++){"
                + "var rules=null;try{rules=sheets[si].cssRules;}catch(e){continue;}"
                + "if(!rules)continue;"
                + "changed+=walkCss(rules,0);"
                + "}return changed;}catch(e){return 0;}}"
                + "function maybeCss(){try{"
                + "if(cssScans>=14)return;"
                + "var now=Date.now();if(now-lastCss<700)return;"
                + "lastCss=now;cssScans++;fixCss();"
                + "}catch(e){}}"
                + "fix();"
                + "watchMeta();"
                + "maybeCss();"
                + "try{document.addEventListener('load',function(ev){"
                + "var t=ev.target;if(t&&t.tagName&&t.tagName.toUpperCase()==='LINK'){"
                + "lastCss=0;cssScans=Math.min(cssScans,8);maybeCss();}"
                + "},true);}catch(e){}"
                // 页面还没建好 head 时 fix() 会失败——这时把"已装好"的标记撤掉，
                // 不然后面几次注入都会被这个标记挡掉，视口就永远改不成了。
                + "if(!fix()){window.__qcDesktopGuard=0;}"
                // 1) 监听 DOM 变化（页面自己插入/修改 meta 时立刻纠正）。
                //    注意要合并：动态页面（信息流、广告位）每秒可能改几十次 DOM，
                //    每次都同步跑一遍 fix() 会明显抢走主线程，页面滚动都发涩。
                //    这里改成 180ms 最多纠正一次。
                + "var pending=false;"
                + "function later(){if(pending){return;}pending=true;"
                + "setTimeout(function(){pending=false;fix();watchMeta();maybeCss();},180);}"
                //    只盯 head：viewport 声明本来就该在 head 里。
                //    以前盯的是整个 document（还带 attributes 过滤），
                //    信息流页面里到处是 <meta property=... content=...>，
                //    每改一个就回调一次，白白占着主线程——这就是「有的网页很卡」的来源之一。
                + "try{"
                + "new MutationObserver(later)"
                + ".observe(document.head||document.documentElement,"
                + "{childList:true,subtree:true});"
                + "}catch(e){}"
                // 2) 兜底轮询：前 5 秒每 250ms 一次（页面还在解析），之后停止。
                //    以前是 3 秒后改成永久每 1.2 秒跑一次，等于页面开着就一直有
                //    一个定时器在跑；现在页面稳定后彻底不再打扰。
                + "var n=0;"
                + "var t=setInterval(function(){fix();watchMeta();maybeCss();if(++n>=20){clearInterval(t);}},250);"
                + "}catch(e){}})()";
    }

    /** 网址页面用：把视口注入进去（页面源码改不了，只能渲染时改） */
    public static void injectViewport(WebView view) {
        if (view == null) {
            return;
        }
        view.evaluateJavascript(viewportJs(), null);
    }

    /**
     * 在页面结构就绪的几个时机各注入一次。
     *
     * 单次注入不可靠（DOM 可能还没建好、导航可能把它冲掉），
     * 多打几次；脚本自己带"只装一次"的判断，重复注入不会叠加定时器。
     */
    public static void injectViewportWithRetry(WebView view) {
        if (view == null) {
            return;
        }
        injectViewport(view);
        final int token = tokenOf(view);
        Handler h = new Handler(Looper.getMainLooper());
        for (long delay : new long[]{150, 600, 1500}) {
            h.postDelayed(() -> {
                // 页面已切走或 WebView 已销毁：这次延迟注入直接作废
                if (isCurrent(view, token)) {
                    injectViewport(view);
                }
            }, delay);
        }
    }

    /**
     * 加载前直接改源码里的 viewport 声明。
     *
     * 统一把桌面 viewport 放到 head 最前面，并移除页面原来的所有 viewport：
     * 有些站点会先写一段“是否手机”的判断脚本，后写 viewport；只在原位置替换时，
     * 那段脚本仍会先读到手机宽度并缓存错误结果。提到最前面可保证页面的第一段
     * 脚本执行前，innerWidth/clientWidth 和 CSS 断点都已经是电脑布局。
     */
    public static String applyViewportToHtml(String html) {
        if (html == null) {
            return null;
        }
        String meta = viewportMeta();
        String withoutOld = html.replaceAll(
                "(?i)<meta[^>]*name\\s*=\\s*(['\"]?)viewport\\1[^>]*>", "");
        Matcher m = Pattern.compile("(?i)<head[^>]*>").matcher(withoutOld);
        if (m.find()) {
            int end = m.end();
            return withoutOld.substring(0, end) + meta + withoutOld.substring(end);
        }
        // 连 head 都没有：放到最前面
        return meta + withoutOld;
    }

    /** 电脑版要用的 viewport 声明（只写宽度，缩放交给 View 级的 setInitialScale） */
    private static String viewportMeta() {
        return DesktopProfile.viewportMeta();
    }

    // ============================================================
    //  2. 视觉缩放：按 WebView 实测宽度把整页缩到刚好铺满
    // ============================================================

    /**
     * 立刻按当前真实宽度适配一次。
     *
     * 必须在 WebView 已经完成布局之后调用（onPageFinished、旋转完成、安全区变化后），
     * 这时候 getWidth() 才是真正的可用宽度。
     */
    public static void fit(WebView view) {
        String js = fitJs(view);
        if (js != null) {
            view.evaluateJavascript(js, null);
        }
    }

    /**
     * 适配一次，并在随后几个时间点各补一次。
     *
     * 为什么要补：页面加载完还会因为图片撑开、字体加载、JS 改布局而重排，
     * 刚算好的比例可能又差一点。几个时间点各校一次，用户滚动之前就稳了。
     */
    public static void fitWithRetry(WebView view) {
        if (view == null) {
            return;
        }
        fit(view);
        final int token = tokenOf(view);
        Handler h = new Handler(Looper.getMainLooper());
        for (long delay : new long[]{180, 700}) {
            h.postDelayed(() -> {
                if (isCurrent(view, token)) {
                    fit(view);
                }
            }, delay);
        }
    }

    /** 算出兜底缩放脚本；WebView 还没布局（宽度为 0）时返回 null */
    private static String fitJs(WebView view) {
        if (view == null) {
            return null;
        }
        Context ctx = view.getContext();
        int px = view.getWidth();
        if (ctx == null || px <= 0) {
            return null;
        }
        float density = ctx.getResources().getDisplayMetrics().density;
        if (density <= 0) {
            return null;
        }
        return "(function(){try{"
                + "var de=document.documentElement;if(!de){return;}"
                + "var cw=de.clientWidth||0;"
                // 只处理电脑布局（布局宽 >= 1000）
                + "if(!(cw>=1000)){return;}"
                + "var vv=window.visualViewport;"
                // 可视宽度：现在屏幕上能容纳多少 CSS 像素
                + "var visCss=(vv&&vv.width)||window.innerWidth||0;"
                + "if(!(visCss>0)){return;}"
                // 目标：让 cw 宽的布局正好占满 visCss。
                //   visCss 已经包含了 WebView 当前缩放的效果，所以 z 是"还需要再乘多少"；
                //   z=1 表示已经正好，不动（幂等，反复调用会收敛，不会越缩越小）。
                //   z 是累乘到现有 zoom 上的，所以先把当前 zoom 读出来。
                + "var z=visCss/cw;"
                + "if(!(z>0.5&&z<2)){return;}"
                // 差 2% 以内认为已经对齐，不再动（避免来回微抖）
                + "if(Math.abs(z-1)<0.02){return;}"
                + "var cur=parseFloat(de.style.zoom)||1;"
                + "var nz=cur*z;"
                + "if(nz>0.2&&nz<2){de.style.zoom=nz.toFixed(4);}"
                + "}catch(e){}})()";
    }

    /**
     * 量一下当前布局宽度（CSS 像素）。
     *
     * 用来判断「这个页面到底是不是按电脑宽度排的版」：
     * 电脑版布局宽度是 1600，手机宽度只有几百，一量就知道。
     * 电脑版兜底（JS 改不动视口时改写 HTML 重载）就是靠它判断的。
     */
    public static void measureLayoutWidth(WebView view, java.util.function.Consumer<Integer> onWidth) {
        if (view == null || onWidth == null) {
            return;
        }
        view.evaluateJavascript(
                "(function(){return (document.documentElement&&document.documentElement.clientWidth)||0;})()",
                value -> {
                    int w = 0;
                    try {
                        w = (int) Double.parseDouble(value == null ? "0"
                                : value.replace("\"", "").trim());
                    } catch (Exception ignored) {
                    }
                    onWidth.accept(w);
                });
    }

    /**
     * 自检：布局宽度是不是真的变成 LAYOUT_WIDTH 了。
     *
     * 有的 WebView 会忽略加载早期的脚本注入，页面还按手机宽度排版——
     * 这时 clientWidth 会明显小于电脑宽度（手机上是 390 左右），
     * 需要再注入一次 viewport 并重新适配。
     */
    public static void verify(WebView view) {
        if (view == null) {
            return;
        }
        // 明显小于电脑布局宽度（七成以下）就说明注入没生效
        final int minOk = (int) (LAYOUT_WIDTH * 0.7f);
        final int token = tokenOf(view);
        view.evaluateJavascript(
                "(function(){return (document.documentElement&&document.documentElement.clientWidth)||0;})()",
                value -> {
                    if (!isCurrent(view, token)) {
                        return;   // 页面已切换，旧页面的自检结果不要
                    }
                    try {
                        double w = Double.parseDouble(value == null ? "0"
                                : value.replace("\"", "").trim());
                        if (w > 0) {
                            diagLayoutWidth = (int) w;
                        }
                        if (w > 0 && w < minOk) {
                            injectViewport(view);
                            fit(view);
                        }
                    } catch (Exception ignored) {
                    }
                });
    }

    /**
     * 切回手机版时把页面恢复成手机视口。
     *
     * 三件事都要做，少一件用户就会看到"切成手机版还是电脑排版 / 右边被裁一半"：
     *   1. 关掉守护（否则它会把 meta 一直拽回电脑宽度）；
     *   2. 把 meta 显式改回 device-width——不能只依赖"重新加载页面"，
     *      加载有先后，万一没重载或者重载失败，页面会停在电脑排版上；
     *   3. 清掉整页缩放。
     */
    public static void reset(WebView view) {
        if (view == null) {
            return;
        }
        // 清掉记住的缩放值：手机版会显式设 100%，
        // 不清的话下次切回电脑版可能因为"值没变"而漏设
        LAST_SCALE.remove(view);
        diagScalePercent = 0;
        diagLayoutWidth = -1;
        view.evaluateJavascript("(function(){try{"
                + "window.__qcDesktopOff=1;"
                + "window.__qcDesktopGuard=0;"
                + "var m=document.querySelector('meta[name=viewport]');"
                + "if(m){m.setAttribute('content',"
                + "'width=device-width, initial-scale=1.0, user-scalable=yes');}"
                + "document.documentElement.style.zoom='';"
                + "window.__qcFitDone=0;"
                + "}catch(e){}})()", null);
    }

    // ============================================================
    //  3. 首帧门控：等页面真的按电脑宽度排好版，再显示出来
    // ============================================================

    /**
     * 等页面按电脑宽度排好版，再回调（最多等 1.5 秒）。
     *
     * 为什么要这个（v1.0.28 修的"开始时显示不全，过一会才全"）：
     *   页面刚解析时还没有 meta viewport，内核先按手机宽度（390 左右）排一次版，
     *   而我们的初始缩放已经按"1600 的电脑页面"设成了 47%——
     *   于是第一眼看到的是"只有左边一小块内容"，
     *   等注入的 meta 生效、页面重排成 1600 宽，才"变全"。
     *   与其让用户看这个中间状态，不如先藏起来，等排好版一次性显示。
     *
     * 兜底：超时也一定回调，绝不会把页面一直藏着。
     */
    public static void waitDesktopLayout(final WebView view, final Runnable onReady) {
        if (view == null || onReady == null) {
            if (onReady != null) {
                onReady.run();
            }
            return;
        }
        final Handler h = new Handler(Looper.getMainLooper());
        final long deadline = System.currentTimeMillis() + 1800;
        // 记下当前页面代次：页面切走后轮询立即结束（回调照常执行，绝不把页面一直藏着）
        pollDesktopLayout(view, onReady, h, deadline, tokenOf(view));
    }

    private static void pollDesktopLayout(final WebView view, final Runnable onReady,
                                          final Handler h, final long deadline,
                                          final int token) {
        if (view == null || !isCurrent(view, token)) {
            onReady.run();
            return;
        }
        final int minOk = (int) (LAYOUT_WIDTH * 0.7f);
        String probe = "(function(){var d=document.documentElement;"
                + "return d?(d.clientWidth||0):0;})()";
        try {
            view.evaluateJavascript(probe, value -> {
                if (!isCurrent(view, token)) {
                    onReady.run();   // 页面已切换：结束等待，显示页面
                    return;
                }
                double w = 0;
                try {
                    w = Double.parseDouble(value == null ? "0"
                            : value.replace("\"", "").trim());
                } catch (Exception ignored) {
                }
                if (w >= minOk || System.currentTimeMillis() > deadline) {
                    onReady.run();
                    return;
                }
                h.postDelayed(() -> pollDesktopLayout(view, onReady, h, deadline, token), 110);
            });
        } catch (Throwable t) {
            // WebView 正在销毁或内核不可用：立即显示页面，别把内容一直藏着
            onReady.run();
        }
    }

    /** 让页面按当前窗口尺寸重新量一次布局（有些站点的弹窗高度是 JS 算的） */
    public static void dispatchResize(WebView view) {
        if (view == null) {
            return;
        }
        view.evaluateJavascript("(function(){try{"
                + "window.dispatchEvent(new Event('resize'));"
                + "}catch(e){}})()", null);
    }

    // ============================================================
    //  4. 弹窗滚动救援：比屏幕高的浮层，内容滑不动的问题
    // ============================================================

    /**
     * 装上"弹窗滑不动"的救援脚本（电脑模式用）。
     *
     * 现象（用户截图反馈）：网页中间的「申请人承诺」弹窗，内容比屏幕高，
     * 底下还有文字和"同意/不同意"按钮，但怎么划都不动，看不到后面的内容。
     *
     * 原因：这类弹窗是按"电脑窗口"设计的——真电脑上窗口有 1000 多像素高，
     * 弹窗正好放得下；而手机上即使是横屏，能看到的"窗口高度"也只有 800 多像素，
     * 弹窗就比窗口高了。同时弹出时页面把整页滚动锁住了（body overflow:hidden），
     * 而弹窗自己又不是一个可滚动容器（overflow 是 visible/hidden），
     * 于是内容被裁在屏幕外面，谁都不滚。
     *
     * 救援规则（只动真的被裁掉的大块，尽量不碰正常布局）：
     *   1. 只处理高度超过屏幕一半的元素；
     *   2. 只处理内容确实比自己高（scrollHeight > clientHeight）的元素；
     *   3. 只处理被屏幕边缘裁掉的（上边或下边超出可视区）；
     *   4. 已经能滚（overflow:auto/scroll）的不动；
     *   5. 固定定位的再补一条 max-height:100vh，避免它比屏幕还高。
     * 命中后改成 overflow-y:auto，用户就能把弹窗内容划到底了。
     *
     * 页面后来才弹出的弹窗也能救：监听 DOM 变化，新增节点后 600ms 内再扫一遍。
     */
    public static void installScrollRescue(WebView view) {
        if (view == null) {
            return;
        }
        view.evaluateJavascript(scrollRescueJs(), null);
    }

    private static String scrollRescueJs() {
        return "(function(){try{"
                + "if(window.__qcScrollRescue){return;}"
                + "window.__qcScrollRescue=1;"
                // 用户正在双指滑动时先别扫：扫描要读几千个元素的样子和位置，
                // 正好和滚动的重排抢主线程——页面越重越卡（v1.0.39 修）。
                + "function busy(){return !!window.__qcScrolling;}"
                // 常见的弹窗/抽屉/遮罩容器：用浏览器原生选择器一次查完，
                // 比遍历整篇文档便宜一个数量级。
                + "var SEL='[style*=\"position\"],[role=\"dialog\"],.el-dialog,.el-drawer,"
                + ".ant-modal,.ant-drawer,.modal,.dialog,.drawer,.popup,.mask,.layui-layer,"
                + ".van-dialog,.van-popup,.nut-dialog,.arco-modal';"
                // 命中判定：这块浮层是不是"比屏幕高、又被屏幕裁掉"
                + "function hit(el,vh){try{"
                + "var st=getComputedStyle(el);"
                + "if(!st){return null;}"
                + "if(st.position!=='fixed'&&st.position!=='absolute'){return null;}"
                + "if(st.display==='none'||st.visibility==='hidden'){return null;}"
                + "if(st.overflowY==='auto'||st.overflowY==='scroll'){return null;}"
                + "var r=el.getBoundingClientRect();"
                + "if(r.height<vh*0.4||r.width<60){return null;}"
                + "if(r.top>=vh||r.bottom<=0){return null;}"
                + "if(r.top>=-1&&r.bottom<=vh+1){return null;}"
                + "return r;"
                + "}catch(e){return null;}}"
                + "function rescue(full){"
                + "if(busy()){return 0;}"
                + "var vh=window.innerHeight||document.documentElement.clientHeight||0;"
                + "if(!(vh>0)){return 0;}"
                + "var cand=[];var n=0;"
                // 先只读、最后统一写：边读边写会让浏览器反复重排（布局抖动），
                // 元素多的时候一次扫描能卡掉几百毫秒。
                + "try{"
                + "if(full){"
                // 整篇扫一遍：只在页面刚加载时做（那时弹窗可能还没出现，所以要过一会儿再扫）
                + "var all=document.body?document.body.getElementsByTagName('*'):[];"
                + "var lim=Math.min(all.length,2000);"
                + "for(var i=0;i<lim;i++){"
                + "var el=all[i];"
                + "if(el===document.body||el===document.documentElement){continue;}"
                + "var inline=el.style?el.style.position:'';"
                + "if(inline!=='fixed'&&inline!=='absolute'){continue;}"
                + "var r=hit(el,vh);"
                + "if(r){cand.push(el);}"
                + "}"
                + "}"
                // 选择器扫：DOM 有变化时用这个（很快，不碰整篇文档）
                + "var list=document.body?document.body.querySelectorAll(SEL):[];"
                + "for(var j=0;j<list.length&&j<200;j++){"
                + "var o=list[j];"
                + "var r2=hit(o,vh);"
                + "if(r2&&cand.indexOf(o)<0){cand.push(o);}"
                + "}"
                + "}catch(e){}"
                // 统一写：给这些浮层限高 + 允许内部滚动，用户就能把内容划到底。
                + "for(var k=0;k<cand.length;k++){"
                + "var e2=cand[k];"
                + "try{"
                + "var r3=e2.getBoundingClientRect();"
                + "var top=r3.top<0?0:Math.round(r3.top);"
                + "var avail=Math.round(vh-top-4);"
                + "if(avail<vh*0.3){avail=Math.round(vh-8);top=4;}"
                + "e2.style.maxHeight=avail+'px';"
                + "e2.style.overflowY='auto';"
                + "e2.style.webkitOverflowScrolling='touch';"
                + "if(r3.top<0){e2.style.top='0px';}"
                + "n++;"
                + "}catch(e){}"
                + "}"
                // 一块浮层都没救到：可能是整页被锁住了（body overflow:hidden），
                // 这时把整页滚动解开，至少内容还能看
                + "if(n===0){"
                + "try{"
                + "var hh=getComputedStyle(document.documentElement);"
                + "var bb=getComputedStyle(document.body);"
                + "var locked=(hh.overflowY==='hidden'||bb.overflowY==='hidden');"
                + "var taller=document.documentElement.scrollHeight>vh+8;"
                + "if(locked&&taller){"
                + "document.documentElement.style.overflowY='auto';"
                + "document.body.style.overflowY='auto';"
                + "n++;"
                + "}"
                + "}catch(e){}"
                + "}"
                + "if(n>0){try{window.dispatchEvent(new Event('resize'))}catch(e){}}"
                + "return n;"
                + "}"
                // 页面后来才弹出的弹窗也能救：监听 DOM 变化，新增节点后 1.2 秒内再扫一遍。
                // （以前是 600ms 一次、而且每次都整篇扫，动态页面直接卡住）
                + "var t=null;"
                + "function later(){if(t){return;}t=setTimeout(function(){t=null;rescue(false);},1200);}"
                + "rescue(true);"
                + "setTimeout(function(){rescue(true);},300);"
                + "setTimeout(function(){rescue(true);},1200);"
                + "setTimeout(function(){rescue(true);},2500);"
                + "try{"
                + "new MutationObserver(later).observe(document.body,{childList:true,subtree:true});"
                + "}catch(e){}"
                + "}catch(e){}})()";
    }
}
