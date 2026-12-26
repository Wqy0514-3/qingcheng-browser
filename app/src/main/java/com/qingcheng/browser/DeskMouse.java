package com.qingcheng.browser;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.FrameLayout;

import com.qingcheng.browser.core.DeskStateMachine;
import com.qingcheng.browser.core.DeskStateMachine.Event;
import com.qingcheng.browser.core.DeskStateMachine.State;

/**
 * 电脑模式的「触控板鼠标」（v1.0.29 新增）。
 *
 * 为什么需要它：电脑模式的页面是按 1600 的电脑窗口宽度排版的，元素又小又密，
 * 手机上用手指直接点经常点不中；而且真电脑的网页大量依赖 hover、拖动滑块/滚动条、
 * 文字选中拖拽这些鼠标行为，手指根本表达不出来。
 *
 * 现在在网页上面盖一层透明的手势层，把单指手势翻译成鼠标事件：
 *   单指滑动 —— 光标按比例跟着移动（触控板式相对位移，手指不会被光标的箭头挡住）；
 *               滑动只移动光标，绝不选字（v1.0.30 修正：以前被误判成拖拽划选）；
 *   轻点     —— 光标位置左键单击（派发真实触摸，输入框能聚焦、能弹输入法）；
 *   双击按住 + 拖动（v1.3.2）—— 按住左键拖动光标下的可拖动元素（滑块、滚动条、
 *               拖拽手柄等）：先轻点一下，紧接着再按住（或在第二次按下后直接拖动），
 *               相当于在光标位置按下鼠标左键；拖动时元素跟着光标走，松手松开左键。
 *               第二次按下很快松手且没动，仍是普通的第二下单击（双击）。
 *   复制模式（v1.0.42）—— 默认关闭，在「功能菜单」（右上角 ⋮）里手动开启：
 *               开启后触控板变成「选字复制」工具 ——
 *               单击松开：在光标处放下选区起点（橙色小圆点 = 可拖动组件），
 *                        此时不往网页派发点击，免得点到链接/按钮把页面点走；
 *               再按住拖动：从起点拉出选区，选区跟着光标走；
 *               松手：把选中的文字复制进剪贴板，起点自动收起（可以接着点下一个起点）；
 *               长按后拖动同样是选字复制，长按不拖松手不做任何事；
 *               双指滑动/捏合照旧滚动、缩放。
 *               关闭时就是普通触控板：拖动只移光标，不会选字、不会误复制。
 *               （v1.0.41 的「单击松手定起点 → 450ms 内按住拖动」并入这里，且不再限时）
 *   双指点击 —— v1.3.2 起不再弹右键菜单（右键功能已整体删除），双指点一下不做任何事；
 *   双指滑动 —— 滚动「光标所在位置」的那一层。做法：双指位移攒在 Java 里，
 *               页面里的 requestAnimationFrame 循环每帧来取走并滚光标下的容器 ——
 *               弹窗里滚弹窗，弹到底才链到页面。
 *               关键：overflow 为 hidden 的容器（Element UI 的 el-scrollbar 那类）
 *               也认，因为内核触摸滚动会跳过它、只滚外层大页面；
 *               为什么不用手指位置：触控板模式下手指落点跟光标无关，
 *               所以滚动必须按光标、而不是按手指的位置来算；
 *   双指捏合 —— 两指间距明确在变（远大于整体移动）时，交回 WebView 缩放页面。
 *
 * 外接鼠标（蓝牙/USB）时，真实指针由系统绘制，这里把事件原样转给 WebView，
 * 并暂时收起自己画的箭头，避免出现两个光标。
 *
 * 键盘：焦点仍在 WebView 上，硬件键盘可以直接打字；检测到硬件键盘时，
 * 点输入框后主动把系统软键盘收起来，免得挡住半个屏幕。
 */
public final class DeskMouse {

    /** 上层页面要做的事：提示（v1.3.2 起右键菜单已删除，只剩 toast） */
    public interface Host {
        void deskToast(String msg);
    }

    // 触控板手感：手指移动 1dp，光标移动 2dp。太小够不着，太大不好瞄。
    private static final float GAIN = 2.0f;
    // 一次「轻点」允许的最大位移（超过就算拖动光标，不点击）
    private static final int TAP_SLOP_DP = 10;
    // 复制模式：按住不动多久进入「拖动选字」
    private static final long LONG_PRESS_MS = 480;
    // 轻点持续超过这个时间就不当点击了（防止长按后松手又点一下）
    private static final long TAP_MAX_MS = 300;
    // 双击判定：上一次轻点松手后多久之内再次按下，算「双击」的第二下
    // （两次轻点之间的间隔；Android 系统默认双击间隔是 300ms，这里稍微放宽一点）
    private static final long DOUBLE_TAP_TIMEOUT_MS = 350;
    // 双击的第二下按住多久（不动也算）开始「按住左键拖元素」；
    // 第二下按下后直接拖动的，位移超过点击容差就立刻开始，不用等这个时间
    private static final long DRAG_HOLD_MS = 220;
    // 第一下轻点松手后，Chromium 对未做移动适配的页面要过约 300ms 才补发兼容鼠标点击
    // (mousedown/mouseup/click)；双击拖元素时合成的左键按下至少等到这时再发，
    // 否则补发的 mouseup/click 会把刚开始的拖动打断
    private static final long TAP_SETTLE_MS = 380;
    // 双指按下后位移小于这个距离、时间短于下面这个值，就算「双指点击」
    private static final int TWO_TAP_SLOP_DP = 14;
    private static final long TWO_TAP_MAX_MS = 340;
    // 双指手势分类容差：中心位移或两指间距变化超过它才判定是「滑动」还是「捏合」
    private static final int TWO_CLASSIFY_SLOP_DP = 8;

    private final Activity activity;
    private final FrameLayout container;
    private final WebView web;
    private final Host host;
    private final CursorView cursor;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final float density;

    private boolean enabled;
    private boolean copyMode;              // 复制模式（功能菜单里开关）：开了拖动才是选字复制
    private boolean externalMouseSeen;     // 见过真实鼠标事件，箭头交给系统画

    // 光标位置（容器坐标，左上角为原点；这是箭头尖的位置）
    private volatile float cx = -1;
    private volatile float cy = -1;

    // 当前手势状态
    private long downTime;
    private float downX, downY;            // 手指按下位置
    private float lastX, lastY;            // 上一次手指位置
    private float touchDist;               // 从上一次移动算起的累计位移
    private boolean moved;                 // 本次手势是否已超出点击容差
    // v1.3.2 双击按住拖动元素：
    private boolean doubleTapPress;        // 这次按下是「双击」的第二下（上一次轻点后很快又按下）
    private long lastTapUpAt;              // 上一次「轻点并派发左键单击」的松手时刻（EventTime）
    private boolean elemDragging;          // 已向网页派发鼠标左键按下（正在拖元素）
    private long elemDragDownTime;         // 合成鼠标左键手势的 downTime
    private long elemDragTapUpAt;          // 这次双击对应的「第一下轻点松手时刻」（EventTime）
    // v1.3.0 阶段 3：显式手势状态机（纯逻辑表见 core.DeskStateMachine）。
    // 以前 webStreaming / twoGesture / twoMode / selecting 四个标记互相组合，
    // 现在任一时刻只可能处于 DeskStateMachine.State 的一种状态。
    private State state = State.IDLE;

    private void transition(Event ev) {
        State next = DeskStateMachine.next(state, ev);
        state = next;
    }

    private boolean isWebStreaming() {
        return DeskStateMachine.isStreaming(state);
    }

    private boolean isTwoGesture() {
        return DeskStateMachine.isTwoGesture(state);
    }

    private boolean isSelecting() {
        return DeskStateMachine.isSelecting(state);
    }

    private long lastHoverAt;

    // 复制模式（v1.0.42）：单击松开在光标处放下选区起点 → 再按住拖动选字 → 松手复制。
    // 整段逻辑只在 copyMode 为 true 时生效；关闭时就是普通触控板。
    private boolean selAnchorValid;        // 光标处已经放下选区起点（下一次按住拖动 = 拉选区）
    private float anchorX, anchorY;        // 起点的位置（容器坐标，画橙色起点标记用）
    private boolean chainPress;            // 本次按下是不是「单击松开后再次按住」（拉选区的第二步）
    private boolean selectMoved;           // 本次拖动真的动过（区分长按未拖动 = 只是放下了起点）
    private boolean selectByLongPress;     // 这次选字是长按触发的（没拖动松手不做任何事）
    private float selectDist;              // 进入选字状态后手指真正移动的累计距离（滤掉长按时的抖动）
    private boolean selUpdatePosted;       // 选区的 JS 刷新是否已排期

    // 双指手势：用来区分「双指点击」（v1.3.2 起不做任何事）和「双指滑动」（滚动/缩放）
    private float twoStartX, twoStartY;
    private float twoMaxMove;
    private long twoStartTime;
    private float twoLastCx, twoLastCy;    // 双指中心（滚动模式逐帧算位移用）
    private float twoStartDist;            // 双指起始间距（区分捏合用）

    // 双指滚动（v1.0.41）：位移继续由 Java 攒，但不再每 16ms 从 Java 调一遍脚本；
    // 页面里装一个 requestAnimationFrame 循环，每帧主动调用 QCDesk.pullScroll()
    // 取走最新位移并滚动，和屏幕刷新同拍，延迟更低、也不会每帧编译一段 JS。
    private final Object scrollLock = new Object();
    private float scrollDx, scrollDy;      // 攒下的位移（容器物理像素）
    private volatile int scrollVW, scrollVH; // 当前容器宽高（物理像素）
    private boolean trackerInstalled;      // 选字 / 滚动的脚本是否已装好
    private boolean scrollingFlagged;      // 是否已经告诉页面「正在滑动」

    private final Runnable longPressTask = new Runnable() {
        @Override
        public void run() {
            // v1.3.2：右键菜单已删除，长按只在复制模式下有意义（进入「按住拖动选字」）。
            if (enabled && state == State.PRESSED && copyMode) {
                // 复制模式：长按进入「按住拖动选字」状态。
                // 接着拖动 → 选字、松手复制；不拖动直接松手 → 什么都不做。
                beginSelect(true);
            }
        }
    };

    /** v1.3.2 双击按住：第二次按下后按住不动超过 DRAG_HOLD_MS → 开始按住左键拖元素 */
    private final Runnable dragHoldTask = new Runnable() {
        @Override
        public void run() {
            if (!enabled || copyMode || !doubleTapPress) {
                return;
            }
            if (state == State.PRESSED) {
                transition(Event.MOVE_DRAG);     // PRESSED → DRAG_ELEMENT
            }
            if (state == State.DRAG_ELEMENT) {
                beginElementDrag();              // 真正派发鼠标左键按下（等第一下的补发点击走完）
            }
        }
    };

    /** 选区跟随光标刷新（节流到约一帧一次，不把 evaluateJavascript 刷爆） */
    private final Runnable selUpdateTask = new Runnable() {
        @Override
        public void run() {
            selUpdatePosted = false;
            if (isSelecting()) {
                updateSelectionJs();
            }
        }
    };

    private DeskMouse(Activity activity, FrameLayout container, WebView web, Host host) {
        this.activity = activity;
        this.container = container;
        this.web = web;
        this.host = host;
        this.density = activity.getResources().getDisplayMetrics().density;
        this.cursor = new CursorView(activity);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        // 插在 WebView 正上方：错误页、悬浮球都还在它上面，不会被挡住
        int index = container.indexOfChild(web) + 1;
        container.addView(cursor, index, lp);
        cursor.setVisibility(View.GONE);
        cursor.setFocusable(false);
        cursor.setFocusableInTouchMode(false);
        if (web instanceof View) {
            web.addJavascriptInterface(new DeskBridge(), "QCDesk");
        }
    }

    /**
     * 挂到页面上。container 必须和 web 同尺寸同位置（同一个 FrameLayout 里），
     * 这样手势层的坐标和网页坐标完全一致，不用换算。
     */
    public static DeskMouse attach(Activity activity, FrameLayout container,
                                   WebView web, Host host) {
        return new DeskMouse(activity, container, web, host);
    }

    /** 电脑模式开/关时调用（手机模式完全不接管触摸，保持原来的手指操作） */
    public void setEnabled(boolean on) {
        if (enabled == on) {
            if (on) {
                cursor.bringToFront();
            }
            return;
        }
        enabled = on;
        resetGesture();
        if (on) {
            cursor.bringToFront();
            cursor.setVisibility(View.VISIBLE);
            if (cx < 0 || cy < 0) {
                placeCursorAtCenter();
            }
            syncHover();
            injectTracker();
        } else {
            cursor.setVisibility(View.GONE);
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    /**
     * 「复制模式」开关（v1.0.42）：由功能菜单（右上角 ⋮）里的「开启/关闭复制模式」调用。
     *
     * 关闭（默认）：普通触控板 —— 单击、单指拖光标、双击按住拖动滑块等元素，拖动不选字。
     * 开启：单击松开放下选区起点（橙色圆点），再按住拖动拉选区，松手复制；
     *       单击不再往网页派发点击，避免选字时点到链接把页面点走。
     */
    public void setCopyMode(boolean on) {
        if (copyMode == on) {
            return;
        }
        copyMode = on;
        resetGesture();
        selAnchorValid = false;
        if (on) {
            injectTracker();               // 兜底：保证页面里有选字脚本
        } else {
            // 退出复制模式：把页面上残留的选区清掉，恢复普通触控板
            js("try{var s=window.getSelection();if(s)s.removeAllRanges();}catch(e){}");
        }
        cursor.invalidate();
    }

    public boolean isCopyMode() {
        return copyMode;
    }

    /** 页面加载完成时调一次：装一个用于复制模式选字 / 双指滚动的小脚本（v1.3.2 起不再给右键菜单记录元素） */
    public void onPageFinished() {
        trackerInstalled = false;
        if (enabled) {
            injectTracker();
        }
    }

    /** 页面开始加载时调一次：新页面里还没有那个脚本，要重新装 */
    public void onPageStarted() {
        trackerInstalled = false;
        // 新文档里没有旧的 __qcScrolling 等状态：状态机整体归零（IDLE），
        // 免得沿用上一页的「正在滑动 / 正在选字」卡住
        scrollingFlagged = false;
        resetGesture();
        cursor.invalidate();
    }

    private void injectTracker() {
        if (trackerInstalled) {
            return;                      // 已经装过了，别再重复注入（每次注入都要重新解析一遍脚本）
        }
        trackerInstalled = true;
        try {
            web.evaluateJavascript(trackerJs(), null);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 页面里的小工具脚本（v1.0.41 重写；v1.3.2 删掉右键菜单专用的元素记录）：
     *   1. 复制模式的选区：__qcSelAnchorAt / __qcSelUpdate / __qcSelText；
     *   2. 双指滚动引擎：页面自己用 requestAnimationFrame 每帧来 QCDesk.pullScroll()
     *      取走最新位移并滚动（和屏幕刷新同拍），不再由 Java 每 16ms 调一遍脚本。
     *
     * 滚动引擎这一版重点修的几件事（用户反馈「有的网站双指滑动慢」）：
     *   - 有些站点 html{scroll-behavior:smooth}，直接改 scrollTop 会被内核当成平滑滚动
     *     慢慢动画，越滑越粘 → 滚动期间临时改成 auto；scroll-snap 同理临时关掉。
     *   - 页面真正的滚动容器挂在 body 上（body{height:100%;overflow:auto}）时，
     *     以前只找 documentElement，永远滚不动还每帧重找 → 现在 body/html/
     *     scrollingElement 都算候选。
     *   - 以前滚到头每一帧都重新 elementFromPoint + 逐层 getComputedStyle；
     *     现在一次手势只建一条「从光标处到根」的候选链，滚完内层接着滚外层，
     *     滚到头也只在链上走，不再每帧满页面找。
     *   - 支持 shadow DOM 里的滚动容器。
     */
    private static String trackerJs() {
        return """
(function(){
if(window.__qcDeskHook)return;
window.__qcDeskHook=1;

/* 物理坐标(容器像素) -> 页面 CSS 坐标 */
window.__qcCssPoint=function(cx,cy,vw,vh){
try{
var vv=window.visualViewport||null;
var lw=window.innerWidth||document.documentElement.clientWidth||1;
var lh=window.innerHeight||document.documentElement.clientHeight||1;
var kx=(vw>0)?(lw/vw):1;if(!(kx>0))kx=1;
var ky=(vh>0)?(lh/vh):1;if(!(ky>0))ky=1;
var ox=vv?vv.offsetLeft:0,oy=vv?vv.offsetTop:0;
return {x:cx*kx+ox,y:cy*ky+oy};
}catch(e){return {x:cx,y:cy};}
};

/* ============ 选字（v1.0.42 复制模式用） ============ */
window.__qcSelAnchor=null;
window.__qcSelLast='';
window.__qcSelAnchorAt=function(cx,cy,vw,vh){
try{
/* 先清掉旧选区和旧的选中文字：落点没有文字时也不该把上一次的选区留下来 */
window.__qcSelLast='';
try{var s0=window.getSelection();if(s0)s0.removeAllRanges();}catch(e){}
var p=window.__qcCssPoint(cx,cy,vw,vh);
var r=(document.caretRangeFromPoint)?document.caretRangeFromPoint(p.x,p.y):null;
if(!r||!r.startContainer){window.__qcSelAnchor=null;return '';}
window.__qcSelAnchor={n:r.startContainer,o:r.startOffset,x:p.x,y:p.y};
return '1';
}catch(e){window.__qcSelAnchor=null;return '';}
};
window.__qcSelUpdate=function(cx,cy,vw,vh){
try{
var a=window.__qcSelAnchor;
if(!a||!a.n)return '';
if(a.n.isConnected===false)return window.__qcSelLast||'';
var p=window.__qcCssPoint(cx,cy,vw,vh);
var x=p.x,y=p.y;
if(Math.abs(x-a.x)<1&&Math.abs(y-a.y)<1)return window.__qcSelLast||'';
var r=document.caretRangeFromPoint?document.caretRangeFromPoint(x,y):null;
if(!r||!r.startContainer)return window.__qcSelLast||'';
var rng=document.createRange();
rng.setStart(a.n,a.o);
rng.setEnd(r.startContainer,r.startOffset);
if(rng.collapsed&&!(a.n===r.startContainer&&a.o===r.startOffset)){
rng.setStart(r.startContainer,r.startOffset);
rng.setEnd(a.n,a.o);
}
var sel=window.getSelection();
sel.removeAllRanges();sel.addRange(rng);
window.__qcSelLast=String(sel.toString()||'');
return window.__qcSelLast;
}catch(e){return window.__qcSelLast||'';}
};
window.__qcSelText=function(){
try{var s=window.getSelection();return s?String(s.toString()||''):'';}catch(e){return '';}
};

/* ============ 双指滚动引擎（v1.0.41） ============ */
window.__qcScrollSaved=[];
window.__qcScrollSaveStyle=function(el,prop,val){
try{
var old=el.style.getPropertyValue(prop),pri=el.style.getPropertyPriority(prop);
el.style.setProperty(prop,val,'important');
window.__qcScrollSaved.push({el:el,prop:prop,old:old,pri:pri});
}catch(e){}
};
window.__qcScrollRestore=function(){
try{
var arr=window.__qcScrollSaved||[];
for(var i=arr.length-1;i>=0;i--){
try{
var a=arr[i];
if(a.old)a.el.style.setProperty(a.prop,a.old,a.pri);
else a.el.style.removeProperty(a.prop);
}catch(e){}
}
}catch(e){}
window.__qcScrollSaved=[];
};
window.__qcScrollChain=null;window.__qcScrollIdx=0;window.__qcScrollTarget=null;
window.__qcScrollRaf=0;window.__qcScrollFrames=0;window.__qcScrollDir=0;window.__qcScrollNeedBuild=true;
window.__qcScrollEndStreak=0;

window.__qcPrepScrollTarget=function(el){
try{
var cs=getComputedStyle(el);
if(!cs)return;
if(cs.scrollBehavior==='smooth'){
window.__qcScrollSaveStyle(el,'scroll-behavior','auto');
}
var snap=cs.scrollSnapType||'';
if(snap&&snap!=='none'){
window.__qcScrollSaveStyle(el,'scroll-snap-type','none');
}
}catch(e){}
};

window.__qcBuildScrollChain=function(x,y){
var arr=[];var seen=[];
function add(el){
try{
if(!el||seen.indexOf(el)>=0)return;
seen.push(el);
var se=document.scrollingElement;
var isRoot=(el===document.body||el===document.documentElement||el===se);
var mh=el.scrollHeight-el.clientHeight;
var mw=el.scrollWidth-el.clientWidth;
if(mh<=2&&mw<=2)return;
if(!isRoot){
var cs=null;try{cs=getComputedStyle(el);}catch(e){}
if(!cs)return;
var oy=cs.overflowY,ox=cs.overflowX;
var ok=(oy==='auto'||oy==='scroll'||oy==='overlay'||oy==='hidden'||
ox==='auto'||ox==='scroll'||ox==='overlay'||ox==='hidden');
if(!ok)return;
}
arr.push({el:el,mh:mh,mw:mw});
}catch(e){}
}
function addUp(node){
var n=0;
while(node&&n++<60){add(node);node=node.parentElement;}
}
try{
var el=document.elementFromPoint(x,y);
var orig=el;
var guard=0;
while(el&&el.shadowRoot&&guard++<8){
try{
var inner=el.shadowRoot.elementFromPoint(x,y);
if(!inner||inner===el)break;
addUp(inner);el=inner;
}catch(e){break;}
}
if(orig)addUp(orig);
add(document.body);
add(document.documentElement);
add(document.scrollingElement);
}catch(e){}
return arr;
};

window.__qcScrollStep=function(sx,sy,vert){
try{
var amt=vert?sy:sx;
if(!amt)return '';
var dir=amt>0?1:-1;
if(window.__qcScrollDir&&window.__qcScrollDir!==dir){window.__qcScrollIdx=0;}
window.__qcScrollDir=dir;
var chain=window.__qcScrollChain||[];
var i=window.__qcScrollIdx||0;
while(i<chain.length){
var it=chain[i];var el=it.el;
if(!el||it.dead||el.isConnected===false){i++;continue;}
var max=vert?it.mh:it.mw;
if(!(max>2)){i++;continue;}
var cur=vert?el.scrollTop:el.scrollLeft;
var can=(amt>0)?(cur<max-0.5):(cur>0.5);
if(can){
window.__qcScrollIdx=i;
if(window.__qcScrollTarget!==el){
window.__qcScrollTarget=el;
window.__qcPrepScrollTarget(el);
}
if(vert)el.scrollTop=cur+amt;else el.scrollLeft=cur+amt;
/* 有的容器 scrollHeight 大于 clientHeight 其实滚不动（比如 overflow 冒泡到视口
   的 body、或是被 scroll-snap/内核吃掉的元素）：真改不动就把它标死、换下一个候选 */
var after=vert?el.scrollTop:el.scrollLeft;
if(Math.abs(amt)>=1&&Math.abs(after-cur)<0.01){
it.dead=1;i++;continue;
}
window.__qcScrollFrames++;
window.__qcScrollEndStreak=0;
if(window.__qcScrollFrames%20===0){
try{
it.mh=el.scrollHeight-el.clientHeight;
it.mw=el.scrollWidth-el.clientWidth;
}catch(e){}
}
return 'OK';
}
i++;
}
if(window.__qcScrollIdx!==i)window.__qcScrollIdx=i;
window.__qcScrollEndStreak=(window.__qcScrollEndStreak||0)+1;
if(window.__qcScrollEndStreak>=30){
window.__qcScrollEndStreak=0;
window.__qcScrollNeedBuild=true;
}
return 'END';
}catch(e){return null;}
};
window.__qcScrollAt=function(dx,dy,cx,cy,vw,vh){
try{
var p=window.__qcCssPoint(cx,cy,vw,vh);
var lw=window.innerWidth||document.documentElement.clientWidth||1;
var lh=window.innerHeight||document.documentElement.clientHeight||1;
var kx=(vw>0)?(lw/vw):1;if(!(kx>0))kx=1;
var ky=(vh>0)?(lh/vh):1;if(!(ky>0))ky=1;
var sx=-dx*kx,sy=-dy*ky;
var vert=Math.abs(sy)>=Math.abs(sx);
if(!window.__qcScrollChain||window.__qcScrollNeedBuild){
window.__qcScrollChain=window.__qcBuildScrollChain(p.x,p.y);
window.__qcScrollIdx=0;window.__qcScrollDir=0;window.__qcScrollNeedBuild=false;
window.__qcScrollFrames=0;window.__qcScrollEndStreak=0;
}
return window.__qcScrollStep(sx,sy,vert);
}catch(e){return null;}
};
window.__qcScrollBegin=function(){
try{
window.__qcScrollRestore();
window.__qcScrollChain=null;window.__qcScrollIdx=0;window.__qcScrollTarget=null;
window.__qcScrollNeedBuild=true;window.__qcScrollFrames=0;window.__qcScrollDir=0;
window.__qcScrollEndStreak=0;
if(!window.__qcScrollRaf){
window.__qcScrollRaf=requestAnimationFrame(window.__qcScrollLoop);
}
}catch(e){}
};
window.__qcScrollLoop=function(){
window.__qcScrollRaf=0;
try{
if(!window.__qcScrolling)return;
var s='';
try{
if(window.QCDesk&&window.QCDesk.pullScroll)s=String(window.QCDesk.pullScroll()||'');
}catch(e){}
if(s){
var a=s.split(',');
if(a.length>=6){
window.__qcScrollAt(parseFloat(a[0]),parseFloat(a[1]),parseFloat(a[2]),parseFloat(a[3]),parseFloat(a[4]),parseFloat(a[5]));
}
}
}catch(e){}
if(window.__qcScrolling){window.__qcScrollRaf=requestAnimationFrame(window.__qcScrollLoop);}
};
window.__qcScrollEnd=function(){
try{
if(window.__qcScrollRaf){cancelAnimationFrame(window.__qcScrollRaf);window.__qcScrollRaf=0;}
window.__qcScrollRestore();
}catch(e){}
window.__qcScrollChain=null;window.__qcScrollIdx=0;window.__qcScrollTarget=null;
};
/* 脚本注入前页面如果已经被标记为「正在滑动」，补启一次 rAF 循环 */
if(window.__qcScrolling){try{window.__qcScrollBegin();}catch(e){}}
})();
""";
    }

    private void placeCursorAtCenter() {
        int w = container.getWidth();
        int h = container.getHeight();
        if (w <= 0 || h <= 0) {
            // 还没布局完，等一帧再放
            container.post(this::placeCursorAtCenter);
            return;
        }
        cx = w * 0.5f;
        cy = h * 0.45f;
        cursor.setPosition(cx, cy);
    }

    // ============================================================
    //  手势层：CursorView 接管全部触摸
    // ============================================================

    private final class CursorView extends View {

        private final Paint arrowFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arrowEdge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ripplePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint anchorFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint anchorRing = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dragLine = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path arrow = new Path();
        private float rippleX, rippleY, rippleR;
        private int rippleAlpha;

        CursorView(Context ctx) {
            super(ctx);
            float dp = ctx.getResources().getDisplayMetrics().density;
            arrowFill.setColor(Color.WHITE);
            arrowFill.setStyle(Paint.Style.FILL);
            arrowEdge.setColor(0xCC202020);
            arrowEdge.setStyle(Paint.Style.STROKE);
            arrowEdge.setStrokeWidth(1.4f * dp);
            ripplePaint.setStyle(Paint.Style.STROKE);
            ripplePaint.setStrokeWidth(2f * dp);
            // 复制模式的选区起点标记：橙色实心小圆点 + 白圈（「可拖动组件」的起点）
            anchorFill.setStyle(Paint.Style.FILL);
            anchorFill.setColor(0xFFFF6B4A);
            anchorRing.setStyle(Paint.Style.STROKE);
            anchorRing.setStrokeWidth(1.6f * dp);
            anchorRing.setColor(Color.WHITE);
            // 拖动选字时起点到光标的一条虚线
            dragLine.setStyle(Paint.Style.STROKE);
            dragLine.setStrokeWidth(1.2f * dp);
            dragLine.setColor(0xB3FF6B4A);
            dragLine.setPathEffect(new android.graphics.DashPathEffect(
                    new float[]{6f * dp, 5f * dp}, 0));
            buildArrowPath(22f * dp);
        }

        /** 经典鼠标箭头：尖在 (0,0)，朝右下展开 */
        private void buildArrowPath(float size) {
            float k = size / 20f;
            arrow.reset();
            arrow.moveTo(0, 0);
            arrow.lineTo(0, 16.4f * k);
            arrow.lineTo(4.3f * k, 12.4f * k);
            arrow.lineTo(6.8f * k, 18.2f * k);
            arrow.lineTo(9.4f * k, 17.0f * k);
            arrow.lineTo(6.9f * k, 11.4f * k);
            arrow.lineTo(12.2f * k, 11.3f * k);
            arrow.close();
        }

        void setPosition(float x, float y) {
            invalidate();
        }

        void showRipple(float x, float y, boolean strong) {
            rippleX = x;
            rippleY = y;
            rippleR = 4f * getResources().getDisplayMetrics().density;
            rippleAlpha = strong ? 235 : 190;
            invalidate();
            postDelayed(rippleStep, 16);
        }

        private final Runnable rippleStep = new Runnable() {
            @Override
            public void run() {
                rippleR += 2.6f * getResources().getDisplayMetrics().density;
                rippleAlpha -= 26;
                if (rippleAlpha > 0) {
                    invalidate();
                    postDelayed(this, 16);
                } else {
                    rippleAlpha = 0;
                    invalidate();
                }
            }
        };

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (rippleAlpha > 0) {
                ripplePaint.setColor(Color.argb(rippleAlpha, 0x1E, 0x88, 0xE5));
                canvas.drawCircle(rippleX, rippleY, rippleR, ripplePaint);
            }
            if (cx < 0 || externalMouseSeen) {
                return;
            }
            float dp = DeskMouse.this.density;
            // 复制模式：光标处放下的选区起点画成一枚橙色小圆点（可拖动组件），
            // 拖动选字时再从起点拉一条虚线到光标，一眼看出选区是从哪拉到哪。
            if (copyMode && selAnchorValid) {
                if (isSelecting()) {
                    canvas.drawLine(anchorX, anchorY, cx, cy, dragLine);
                }
                anchorFill.setShadowLayer(2f * dp, 0, 1f * dp, 0x55000000);
                canvas.drawCircle(anchorX, anchorY, 5.5f * dp, anchorFill);
                canvas.drawCircle(anchorX, anchorY, 5.5f * dp, anchorRing);
            }
            int save = canvas.save();
            canvas.translate(cx, cy);
            // 复制模式里箭头换成橙色，和普通模式一眼区分开
            arrowFill.setColor(copyMode ? 0xFFFFE3DB : Color.WHITE);
            arrowEdge.setColor(copyMode ? 0xFFE0502E : 0xCC202020);
            // 先画一圈淡阴影，箭头压在深色/浅色页面上都看得清
            arrowEdge.setShadowLayer(2.5f * dp, 0, 1, 0x55000000);
            canvas.drawPath(arrow, arrowFill);
            canvas.drawPath(arrow, arrowEdge);
            canvas.restoreToCount(save);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (!enabled) {
                return false;
            }
            // 外接鼠标：系统自己会画指针，这里只把事件转给网页，不再管手势
            if (isMouse(e)) {
                externalMouseSeen = true;      // 系统自己画指针，这里不再画箭头
                return forwardExternalMouse(e);
            }
            if (externalMouseSeen) {
                externalMouseSeen = false;     // 又用手指了，箭头回来
                invalidate();
            }
            return handleTouch(e);
        }

        @Override
        public boolean onGenericMotionEvent(MotionEvent e) {
            if (!enabled) {
                return false;
            }
            // 鼠标滚轮、真实鼠标的移动：直接交给 WebView 原生处理
            if (isMouse(e)) {
                externalMouseSeen = true;
                invalidate();
                return web.dispatchGenericMotionEvent(e);
            }
            return false;
        }
    }

    private boolean isMouse(MotionEvent e) {
        if ((e.getSource() & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE) {
            return true;
        }
        for (int i = 0; i < e.getPointerCount(); i++) {
            if (e.getToolType(i) == MotionEvent.TOOL_TYPE_MOUSE) {
                return true;
            }
        }
        return false;
    }

    private boolean forwardExternalMouse(MotionEvent e) {
        MotionEvent copy = MotionEvent.obtain(e);
        boolean ok = web.dispatchTouchEvent(copy);
        copy.recycle();
        return ok;
    }

    private boolean handleTouch(MotionEvent e) {
        final int action = e.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                downTime = e.getEventTime();
                downX = lastX = e.getX();
                downY = lastY = e.getY();
                touchDist = 0;
                moved = false;
                twoMaxMove = 0;
                transition(Event.DOWN);                // 任何残留都清掉：状态机进入 PRESSED
                // v1.3.2 双击判定：上一次轻点（已派发左键单击）松手后很快又按下 → 这是双击的第二下。
                // 复制模式下不参与（复制模式单击只是放选区起点，不是点击）。
                doubleTapPress = !copyMode && lastTapUpAt > 0
                        && (e.getEventTime() - lastTapUpAt) <= DOUBLE_TAP_TIMEOUT_MS;
                elemDragTapUpAt = doubleTapPress ? lastTapUpAt : 0;
                lastTapUpAt = 0;                       // 上一次轻点最多只配对一次双击
                // v1.0.42 复制模式：单击松开在光标处放下起点后，
                // 接下来这一次按下就是「再次点击按住拖动」的第二步（不再限时，
                // 起点一直有效，直到拉完一次选区松手、双指操作、或又单击换了起点）。
                chainPress = copyMode && selAnchorValid;
                if (!chainPress) {
                    selAnchorValid = false;
                }
                selectMoved = false;
                selectByLongPress = false;
                selectDist = 0;
                selUpdatePosted = false;
                ui.removeCallbacks(selUpdateTask);
                ui.removeCallbacks(longPressTask);
                ui.removeCallbacks(dragHoldTask);
                if (copyMode) {
                    // 只有复制模式还保留长按（进入拖动选字）；普通模式长按不再弹右键菜单
                    ui.postDelayed(longPressTask, LONG_PRESS_MS);
                } else if (doubleTapPress) {
                    // 双击的第二下：按住不动超过 DRAG_HOLD_MS 就开始「按住左键拖元素」；
                    // 如果按下后直接拖动，在 ACTION_MOVE 越过点击容差时立刻开始，不用等
                    long sinceTap = e.getEventTime() - elemDragTapUpAt;
                    ui.postDelayed(dragHoldTask, Math.max(DRAG_HOLD_MS, TAP_SETTLE_MS - sinceTap));
                }
                return true;
            }
            case MotionEvent.ACTION_POINTER_DOWN: {
                // 第二根手指落下：先不急着交出触摸，等手指动起来再判定是
                // 「滑动」（滚光标所在区域）还是「捏合」（缩放页面）。
                // v1.3.2：双指点击不再当右键，只用来和双指滑动/捏合区分（都不触发任何点击）。
                ui.removeCallbacks(longPressTask);
                ui.removeCallbacks(dragHoldTask);
                doubleTapPress = false;
                lastTapUpAt = 0;
                if (state == State.DRAG_ELEMENT) {
                    // 正按住左键拖元素时又落第二指：先把左键松开，再按双指手势处理
                    endElementDrag(false);
                }
                if (isSelecting()) {                 // 拖选到一半又落第二根手指：放弃这次选字
                    selectMoved = false;
                    selectByLongPress = false;
                    selUpdatePosted = false;
                    ui.removeCallbacks(selUpdateTask);
                }
                selAnchorValid = false;
                chainPress = false;
                cursor.invalidate();                 // 起点圆点收起（双指手势取消这次的起点）
                moved = true;
                transition(Event.POINTER_DOWN);      // 进入双指待判定（TWO_PENDING）
                twoStartTime = e.getEventTime();
                twoMaxMove = 0;
                int n = e.getPointerCount();
                float sx = 0, sy = 0;
                for (int i = 0; i < n; i++) {
                    sx += e.getX(i);
                    sy += e.getY(i);
                }
                twoStartX = sx / n;
                twoStartY = sy / n;
                twoLastCx = twoStartX;
                twoLastCy = twoStartY;
                twoStartDist = pointerDist(e);
                // 滚动是「滚光标所在区域」，先把网页里记的鼠标坐标校准到光标处，
                // 不然脚本可能拿着上一次的旧坐标去判断该滚哪个容器。
                lastHoverAt = 0;
                syncHover();
                // 有些页面（SPA 内部路由、极快的加载）没走到加载完成回调，
                // 这里补装一次；已经装过会自己立刻返回，开销可以忽略。
                injectTracker();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (isWebStreaming()) {
                    trackTwoFingerMove(e);
                    forwardStream(e);
                    return true;
                }
                if (isTwoGesture() && e.getPointerCount() >= 2) {
                    handleTwoFingerMove(e);
                    return true;
                }
                final float dx = e.getX() - lastX;
                final float dy = e.getY() - lastY;
                lastX = e.getX();
                lastY = e.getY();
                touchDist += Math.abs(dx) + Math.abs(dy);

                final float totalX = Math.abs(e.getX() - downX);
                final float totalY = Math.abs(e.getY() - downY);
                float slop = TAP_SLOP_DP * density;
                if (!moved && (totalX > slop || totalY > slop)) {
                    moved = true;
                    ui.removeCallbacks(longPressTask);   // 手指动了就不算长按
                    ui.removeCallbacks(dragHoldTask);
                    if (doubleTapPress && !copyMode) {
                        // v1.3.2 双击的第二下按下后直接拖动 → 立刻开始拖元素（PRESSED → DRAG_ELEMENT）
                        // 光标马上跟手；鼠标左键按下等第一下的补发点击走完再派发
                        transition(Event.MOVE_DRAG);
                        long remain = TAP_SETTLE_MS - (e.getEventTime() - elemDragTapUpAt);
                        if (remain <= 0) {
                            beginElementDrag();
                        } else {
                            ui.postDelayed(dragHoldTask, remain);
                        }
                    } else if (chainPress && selAnchorValid) {
                        // 复制模式：刚单击松开放下起点，这次按下并拖动 → 进入「按住拖动选字」。
                        // 起点是上一步单击时记下的位置，拖动时选区跟着光标走。
                        transition(Event.MOVE_SELECT);   // PRESSED → SELECTING
                        selectMoved = false;
                        selectByLongPress = false;
                        selectDist = 0;
                        chainPress = false;
                    } else {
                        transition(Event.MOVE_SLOP);     // PRESSED → DRAG_CURSOR
                        lastTapUpAt = 0;                 // 移动了光标，之前那次轻点不再和下次按下凑双击
                    }
                }
                if (!moved) {
                    return true;                          // 还没到点击容差，连光标都不动
                }
                if (state == State.DRAG_ELEMENT) {
                    // v1.3.2 按住左键拖元素：光标照常跟手走，鼠标左键按住移动
                    moveCursor(dx, dy);
                    dragElementMove();
                    return true;
                }
                if (isSelecting()) {
                    // 拖动选字：光标照常跟手走，选区从起点一直拉到光标处；松手才复制
                    selectDist += Math.abs(dx) + Math.abs(dy);
                    if (selectByLongPress && !selectMoved && selectDist < 4f * density) {
                        return true;                      // 长按时的细微抖动不算拖动，不选字
                    }
                    selectMoved = true;
                    moveCursor(dx, dy);
                    syncHover();
                    scheduleSelectionUpdate();
                    return true;
                }
                // 普通单指滑动 = 只移动光标，不选字
                selAnchorValid = false;                   // 光标移走了，之前单击记的起点作废
                chainPress = false;
                moveCursor(dx, dy);
                syncHover();
                return true;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                if (isWebStreaming()) {
                    forwardPointerUp(e);
                } else if (isTwoGesture()) {
                    // 滚动模式下抬起一根手指：把中心重新锚到剩下指的位置，
                    // 免得下一帧算位移时中心突然跳一下；光标的位移基准也一并锚过去。
                    int left = e.getActionIndex() == 0 ? 1 : 0;
                    twoLastCx = e.getX(left);
                    twoLastCy = e.getY(left);
                    lastX = e.getX(left);
                    lastY = e.getY(left);
                    // 双指滚动到此为止：告诉页面可以恢复正常扫描了
                    setScrollingFlag(false);
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                ui.removeCallbacks(longPressTask);
                ui.removeCallbacks(dragHoldTask);
                setScrollingFlag(false);
                if (state == State.DRAG_ELEMENT) {
                    // v1.3.2 拖元素松手：松开鼠标左键，这次手势到此结束（不再补一次点击）
                    endElementDrag(true);
                    doubleTapPress = false;
                    lastTapUpAt = 0;
                    transition(Event.UP);            // DRAG_ELEMENT → IDLE
                    return true;
                }
                if (isSelecting()) {
                    // 复制模式：松手 → 只有「真正拖动过」才复制拖动选中的文字。
                    // 长按进入选字但没拖动就松手 → v1.3.2 起什么都不做（右键菜单已删除）。
                    transition(Event.UP);            // SELECTING → IDLE
                    selUpdatePosted = false;
                    ui.removeCallbacks(selUpdateTask);
                    boolean dragged = selectMoved;
                    selectMoved = false;
                    selectByLongPress = false;
                    selAnchorValid = false;          // 一次拖动结束，起点收起（要再复制就重新点起点）
                    chainPress = false;
                    cursor.invalidate();             // 把起点圆点、拖动虚线擦掉
                    if (dragged) {
                        updateSelectionJs();          // 用松手时的最终光标位置收尾
                        copySelectionNow();
                    }
                    return true;
                }
                if (isWebStreaming()) {
                    // 双指几乎没动、时间又短 → 双指点击：给内核发 CANCEL 撤销这次手势
                    //（否则它可能判成一次点击/惯性）。v1.3.2 起双指点击不再弹右键菜单。
                    boolean twoTap = twoMaxMove < TWO_TAP_SLOP_DP * density
                            && (e.getEventTime() - twoStartTime) <= TWO_TAP_MAX_MS;
                    if (twoTap) {
                        cancelWebStream(e);
                        resetGesture();              // TWO_PINCH → IDLE
                    } else {
                        forwardUp(e);
                        transition(Event.UP);        // TWO_PINCH → IDLE
                    }
                    return true;
                }
                if (isTwoGesture()) {
                    // 双指点击 / 双指滚动结束：v1.3.2 起不做任何事（右键菜单已删除）
                    resetGesture();
                    return true;
                }
                final long held = e.getEventTime() - downTime;
                if (!moved && held <= TAP_MAX_MS) {
                    doTap();                             // 单击松开：普通模式点一下；复制模式放下选区起点
                    // 普通模式的轻点记下松手时刻：接下来很快再按下就是「双击」
                    if (!copyMode) {
                        lastTapUpAt = e.getEventTime();
                    }
                }
                doubleTapPress = false;
                transition(Event.UP);
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                ui.removeCallbacks(longPressTask);
                ui.removeCallbacks(dragHoldTask);
                setScrollingFlag(false);
                if (isWebStreaming()) {
                    cancelWebStream(e);
                }
                endElementDrag(false);                   // 拖元素途中被打断：把左键松开，别让页面卡在拖拽状态
                transition(Event.CANCEL);
                resetGesture();
                return true;
            }
            default:
                return true;
        }
    }

    /** 双指过程中的最大位移（只看整体中心，捏合时中心几乎不动，所以不会被误判成滑动） */
    private void trackTwoFingerMove(MotionEvent e) {
        int n = e.getPointerCount();
        if (n < 2) {
            return;
        }
        float sx = 0, sy = 0;
        for (int i = 0; i < n; i++) {
            sx += e.getX(i);
            sy += e.getY(i);
        }
        sx = Math.abs(sx / n - twoStartX);
        sy = Math.abs(sy / n - twoStartY);
        float d = Math.max(sx, sy);
        if (d > twoMaxMove) {
            twoMaxMove = d;
        }
    }

    /** 两指触点之间的直线距离（捏合判定用） */
    private float pointerDist(MotionEvent e) {
        if (e.getPointerCount() < 2) {
            return 0;
        }
        float dx = e.getX(0) - e.getX(1);
        float dy = e.getY(0) - e.getY(1);
        return (float) Math.hypot(dx, dy);
    }

    /**
     * 还没转交 WebView 的双指 MOVE：判定形态并执行。
     *
     * 判定规则（超出容差后取一次，本手势内基本不改）：
     *   两指间距“明确”在变（拉大/收小、而且远大于整体移动）→ 捏合，
     *      整段交回 WebView 缩放；判定卡得很严，因为普通双指滑动时
     *      两指距离也会飘几个像素，以前把这种飘动当成捏合，
     *      结果每次滑动都进了缩放分支，滚动根本没走到“滚光标区域”的逻辑；
     *   否则 → 滚动：在光标位置发一串合成触摸（不是手指的位置），
     *      内核按光标命中弹窗自己的滚动容器，弹窗里滚弹窗，滚到底才链到页面。
     */
    private void handleTwoFingerMove(MotionEvent e) {
        trackTwoFingerMove(e);
        int n = e.getPointerCount();
        float cxm = 0, cym = 0;
        for (int i = 0; i < n; i++) {
            cxm += e.getX(i);
            cym += e.getY(i);
        }
        cxm /= n;
        cym /= n;
        float slop = TWO_CLASSIFY_SLOP_DP * density;
        float centerMove = (float) Math.hypot(cxm - twoLastCx, cym - twoLastCy);
        float spread = Math.abs(pointerDist(e) - twoStartDist);
        if (state == State.TWO_PENDING) {
            if (centerMove < slop && spread < slop) {
                return;                          // 还没动起来，先不动手
            }
            // 只有间距变化是主要特征时才算捏合；否则一律当滚动
            boolean pinch = spread > slop * 1.5f && spread > centerMove * 2.5f;
            if (pinch) {
                twoLastCx = cxm;
                twoLastCy = cym;
                // v1.3.1 修复「电脑模式无法双指缩放」：这里不能先把状态改成 TWO_PINCH 再调
                // startWebStream —— startWebStream 开头会判 isWebStreaming()（也就是
                // TWO_PINCH）直接 return，结果一段合成触摸都没发给 WebView。
                // 保持 TWO_PENDING 交给 startWebStream 自己转移（TWO_PENDING → TWO_PINCH）
                // 并派发 DOWN / POINTER_DOWN，之后的 MOVE 才会走到 forwardStream。
                startWebStream(e);
                return;
            }
            transition(Event.TWO_SCROLL);        // TWO_PENDING → TWO_SCROLL
            // 进入滚动：把从手势开始到现在的累计位移攒下来，
            // 页面里的 rAF 循环下一帧自己来 pullScroll() 取走并滚。
            addScroll(cxm - twoLastCx, cym - twoLastCy);
            twoLastCx = cxm;
            twoLastCy = cym;
            setScrollingFlag(true);
            return;
        }
        if (state == State.TWO_PINCH) {
            // 已经交回 WebView 缩放了，保持原样
            forwardStream(e);
            twoLastCx = cxm;
            twoLastCy = cym;
            return;
        }
        // 滚动模式：把这一帧的双指位移攒下来，页面 rAF 每帧来取
        addScroll(cxm - twoLastCx, cym - twoLastCy);
        twoLastCx = cxm;
        twoLastCy = cym;
    }

    /** 双指滚动位移入账（页面线程会并发读，必须加锁） */
    private void addScroll(float dx, float dy) {
        if (dx == 0f && dy == 0f) {
            return;
        }
        synchronized (scrollLock) {
            scrollDx += dx;
            scrollDy += dy;
        }
    }

    /**
     * 页面 rAF 循环每帧调用：取走攒下的双指位移并重置。
     * 返回 "dx,dy,cx,cy,vw,vh"；没有位移返回空串。
     * 注意这是 @JavascriptInterface，跑在 WebView 的 JavaBridge 线程，不是 UI 线程。
     */
    public String pullScroll() {
        synchronized (scrollLock) {
            if (scrollDx == 0f && scrollDy == 0f) {
                return "";
            }
            float dx = scrollDx, dy = scrollDy;
            scrollDx = 0f;
            scrollDy = 0f;
            return String.format(java.util.Locale.US, "%f,%f,%f,%f,%d,%d",
                    dx, dy, cx, cy, scrollVW, scrollVH);
        }
    }

    /**
     * 告诉页面「用户正在滑动」。
     *
     * 页面里那些自动扫描 DOM 的脚本（弹窗救援就是其中一个）看到这个标记
     * 就会先歇一歇——扫描要读几千个元素的样子和位置，正好和滚动的重排抢主线程，
     * 页面越重越卡（用户反馈的"双指滑动有的网页很慢"）。
     * v1.0.41：同时启停页面里的 rAF 滚动循环（每帧主动拉位移，不再由 Java 每 16ms 推脚本）。
     */
    private void setScrollingFlag(boolean on) {
        if (on == scrollingFlagged) {
            return;
        }
        scrollingFlagged = on;
        if (on) {
            scrollVW = container.getWidth();
            scrollVH = container.getHeight();
            js("window.__qcScrolling=1;window.__qcScrollBegin&&window.__qcScrollBegin();");
        } else {
            js("window.__qcScrolling=0;window.__qcScrollEnd&&window.__qcScrollEnd();");
        }
    }

    private void resetGesture() {
        // 拖元素途中被强制复位（切页面 / 双指打断 / 切模式）：先松开左键，别让页面一直以为按键没抬
        endElementDrag(false);
        transition(Event.RESET);                 // 任何状态 → IDLE
        ui.removeCallbacks(longPressTask);
        ui.removeCallbacks(dragHoldTask);
        ui.removeCallbacks(selUpdateTask);
        moved = false;
        doubleTapPress = false;
        lastTapUpAt = 0;
        touchDist = 0;
        twoMaxMove = 0;
        webStreamDownTime = 0;
        selectMoved = false;
        selectByLongPress = false;
        selUpdatePosted = false;
        selAnchorValid = false;
        chainPress = false;
        cursor.invalidate();                     // 起点圆点 / 拖动虚线一并擦掉
        synchronized (scrollLock) {
            scrollDx = 0;
            scrollDy = 0;
        }
        setScrollingFlag(false);
    }

    // ============================================================
    //  双击按住拖动元素（v1.3.2）：滑块、滚动条、拖拽手柄等
    // ============================================================

    /**
     * 开始「按住左键拖元素」：向 WebView 派发一次鼠标左键按下。
     *
     * 用带 TOOL_TYPE_MOUSE + SOURCE_MOUSE 的 MotionEvent（和 hover 事件同一套），
     * 内核把它当成真实鼠标在 (cx, cy) 按下左键：命中光标下的滑块/滚动条/可拖动元素，
     * 之后 MOVE 带着 BUTTON_PRIMARY 拖动，UP 松开。
     * 不用手指触摸流的原因：电脑模式下手指的触摸拖拽会被内核当成「滚动页面/选字」，
     * 而网页里大量可拖动组件只监听鼠标事件（mousedown/mousemove/mouseup）。
     */
    private void beginElementDrag() {
        if (!enabled || copyMode || elemDragging || state != State.DRAG_ELEMENT) {
            return;                                 // 状态机已进入 DRAG_ELEMENT，这里只负责派发鼠标左键按下
        }
        ui.removeCallbacks(dragHoldTask);
        ui.removeCallbacks(longPressTask);
        elemDragging = true;
        elemDragDownTime = SystemClock.uptimeMillis();
        try {
            web.requestFocus();
            MotionEvent down = buildMouse(MotionEvent.ACTION_BUTTON_PRESS, cx, cy,
                    MotionEvent.BUTTON_PRIMARY, elemDragDownTime, elemDragDownTime);
            setActionButton(down, MotionEvent.BUTTON_PRIMARY);
            web.dispatchTouchEvent(down);
            down.recycle();
        } catch (Throwable ignored) {
        }
        cursor.showRipple(cx, cy, true);
        android.util.Log.d("QCMouse", "elem drag down at " + (int) cx + "," + (int) cy);
    }

    /** 拖元素过程中手指移动：光标已经跟手移过，这里把新位置作为「左键按住移动」发给网页 */
    private void dragElementMove() {
        if (!elemDragging) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        try {
            MotionEvent mv = buildMouse(MotionEvent.ACTION_MOVE, cx, cy,
                    MotionEvent.BUTTON_PRIMARY, elemDragDownTime, now);
            web.dispatchTouchEvent(mv);
            mv.recycle();
        } catch (Throwable ignored) {
        }
    }

    /** 结束拖元素：派发鼠标左键松开；resync 时再补一次 hover，让 :hover 回到当前位置的元素上 */
    private void endElementDrag(boolean resync) {
        if (!elemDragging) {
            return;
        }
        elemDragging = false;
        long now = SystemClock.uptimeMillis();
        try {
            MotionEvent up = buildMouse(MotionEvent.ACTION_BUTTON_RELEASE, cx, cy, 0,
                    elemDragDownTime, now);
            setActionButton(up, MotionEvent.BUTTON_PRIMARY);
            web.dispatchTouchEvent(up);
            up.recycle();
        } catch (Throwable ignored) {
        }
        elemDragDownTime = 0;
        if (resync) {
            lastHoverAt = 0;
            syncHover();
        }
        android.util.Log.d("QCMouse", "elem drag up at " + (int) cx + "," + (int) cy);
    }

    /** 拖动选字中：每约一帧刷新一次页面选区（节流，避免每个触摸点都跑一次 JS） */
    private void scheduleSelectionUpdate() {
        if (!selUpdatePosted) {
            selUpdatePosted = true;
            ui.postDelayed(selUpdateTask, 16);
        }
    }

    private void updateSelectionJs() {
        int w = container.getWidth();
        int h = container.getHeight();
        js(String.format(java.util.Locale.US,
                "window.__qcSelUpdate&&window.__qcSelUpdate(%f,%f,%d,%d);",
                cx, cy, w, h));
    }

    /** 进入「按住拖动选字」（复制模式下长按 480ms）：起点取当前光标所在的文字位置 */
    private void beginSelect(boolean byLongPress) {
        if (!enabled) {
            return;
        }
        transition(Event.MOVE_SELECT);           // PRESSED → SELECTING
        selectMoved = false;
        selectByLongPress = byLongPress;
        selectDist = 0;
        chainPress = false;
        syncHover();
        setAnchorAtCursor(true);
    }

    /**
     * 在光标处放下选区起点（复制模式的「可拖动组件」起点）。
     * 页面里记下起点所在的文字位置（__qcSelAnchorAt），界面上画一枚橙色圆点。
     */
    private void setAnchorAtCursor(boolean valid) {
        selAnchorValid = valid;
        anchorX = cx;
        anchorY = cy;
        cursor.invalidate();
        int w = container.getWidth();
        int h = container.getHeight();
        js(String.format(java.util.Locale.US,
                "window.__qcSelAnchorAt&&window.__qcSelAnchorAt(%f,%f,%d,%d);",
                cx, cy, w, h));
    }

    /** 拖动选字松手：把选区文字写进剪贴板并提示（不再弹确认框） */
    private void copySelectionNow() {
        try {
            web.evaluateJavascript("window.__qcSelText?window.__qcSelText():''", value -> {
                String txt = unquote(value);
                if (txt != null && !txt.isEmpty()) {
                    copy(txt);
                    android.util.Log.d("QCMouse", "copied selection len=" + txt.length());
                    host.deskToast("已复制选中文字");
                } else {
                    host.deskToast("拖动位置没有选中文字");
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /**
     * 轻点（单击松开）。
     *
     * 普通模式（复制模式关闭，默认）：
     *   在光标位置派发一次「真实触摸」。
     *   为什么不用网页脚本合成 click：合成事件是不可信的，浏览器只让它冒泡，
     *   不会执行默认行为 —— 输入框不聚焦、不弹输入法、select 不下拉、file 不弹选择器。
     *   而合成的触摸事件走的是 WebView 自己的触摸分发，内核当成真手指处理，
     *   聚焦、输入法、下拉框、上传按钮全都正常（v1.0.30 修正"点不进输入框"）。
     *
     * 复制模式（v1.0.42，功能菜单里手动开启）：
     *   单击松手不往网页派发点击（免得点到链接/按钮把页面点走，起点白放了），
     *   只在光标处放下选区起点（橙色圆点 = 可拖动组件）。
     *   接下来「再次点击并按住拖动」→ 选区从起点拉到光标 → 松手自动复制。
     */
    private void doTap() {
        cursor.showRipple(cx, cy, false);
        if (copyMode) {
            setAnchorAtCursor(true);
            syncHover();
            return;
        }
        tapAt(cx, cy);
        syncHover();
        maybeShowImeForEditable();
        maybeHideImeByHardwareKeyboard();
    }
    private void moveCursor(float dx, float dy) {
        if (cx < 0) {
            placeCursorAtCenter();
            return;
        }
        float nx = cx + dx * GAIN;
        float ny = cy + dy * GAIN;
        int w = container.getWidth();
        int h = container.getHeight();
        float minX = 1;
        float minY = 1;
        float maxX = Math.max(minX, w - 2);
        float maxY = Math.max(minY, h - 2);
        cx = Math.max(minX, Math.min(maxX, nx));
        cy = Math.max(minY, Math.min(maxY, ny));
        cursor.setPosition(cx, cy);
    }

    // ============================================================
    //  鼠标事件：用带 MOUSE 工具类型的 MotionEvent 交给 WebView
    // ============================================================

    private MotionEvent buildMouse(int action, float x, float y, int buttonState,
                                   long down, long when) {
        MotionEvent.PointerProperties pp = new MotionEvent.PointerProperties();
        pp.id = 0;
        pp.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords pc = new MotionEvent.PointerCoords();
        pc.x = x;
        pc.y = y;
        pc.pressure = 1f;
        pc.size = 1f;
        return MotionEvent.obtain(down, when, action, 1,
                new MotionEvent.PointerProperties[]{pp},
                new MotionEvent.PointerCoords[]{pc},
                0, buttonState, 1f, 1f, 0, 0,
                InputDevice.SOURCE_MOUSE, 0);
    }

    /** setActionButton 是 @hide API：用反射设置「本次按下/松开的按键」，失败不影响主流程 */
    private static void setActionButton(MotionEvent ev, int button) {
        try {
            java.lang.reflect.Method m = MotionEvent.class.getMethod("setActionButton", int.class);
            m.invoke(ev, button);
        } catch (Throwable t) {
            android.util.Log.d("QCMouse", "setActionButton fail: " + t);
        }
    }

    /** 光标移动：发 hover 事件，网页里的 :hover 样式、mousemove 脚本都会响应 */
    private void syncHover() {
        long now = SystemClock.uptimeMillis();
        if (now - lastHoverAt < 12) {
            return;                                 // 每帧一次就够，别把页面刷爆
        }
        lastHoverAt = now;
        MotionEvent ev = buildMouse(MotionEvent.ACTION_HOVER_MOVE, cx, cy, 0, now, now);
        try {
            web.onHoverEvent(ev);
        } catch (Throwable ignored) {
        }
        ev.recycle();
    }

    private void js(String code) {
        try {
            web.evaluateJavascript(code, null);
        } catch (Throwable ignored) {
        }
    }

    /** 在光标位置派发一次真实的单击触摸（内核走 tap → click → 聚焦 → 弹输入法） */
    private void tapAt(float x, float y) {
        try {
            web.requestFocus();
            long t = SystemClock.uptimeMillis();
            MotionEvent down = buildFinger(x, y, MotionEvent.ACTION_DOWN, t, t);
            web.dispatchTouchEvent(down);
            down.recycle();
            MotionEvent up = buildFinger(x, y, MotionEvent.ACTION_UP, t, t + 45);
            web.dispatchTouchEvent(up);
            up.recycle();
        } catch (Throwable ignored) {
        }
    }

    private MotionEvent buildFinger(float x, float y, int action, long down, long when) {
        MotionEvent.PointerProperties pp = new MotionEvent.PointerProperties();
        pp.id = 0;
        pp.toolType = MotionEvent.TOOL_TYPE_FINGER;
        MotionEvent.PointerCoords pc = new MotionEvent.PointerCoords();
        pc.x = x;
        pc.y = y;
        pc.pressure = 1f;
        pc.size = 1f;
        return MotionEvent.obtain(down, when, action, 1,
                new MotionEvent.PointerProperties[]{pp},
                new MotionEvent.PointerCoords[]{pc},
                0, 0, 1f, 1f, 0, 0,
                InputDevice.SOURCE_TOUCHSCREEN, 0);
    }


    // ============================================================
    //  双指：把触摸整段转给 WebView（滚动 / 捏合缩放）
    // ============================================================

    /** 合成触摸流自己的 downTime：后续 MOVE/UP 必须和合成 DOWN 用同一个值 */
    private long webStreamDownTime;

    private void startWebStream(MotionEvent e) {
        if (isWebStreaming()) {
            return;
        }
        transition(Event.TWO_PINCH);             // TWO_PENDING → TWO_PINCH（只在这里转移）
        final int count = e.getPointerCount();
        long t = e.getEventTime();
        webStreamDownTime = t;
        // WebView 没收到最初的 DOWN（被手势层吃掉了），这里补一段等价的触摸流：
        // DOWN(第一指) → POINTER_DOWN(第二指)，之后原样转发 MOVE/UP
        web.dispatchTouchEvent(buildTouch(e, MotionEvent.ACTION_DOWN, 1, 0, t, t));
        for (int i = 1; i < count; i++) {
            int action = MotionEvent.ACTION_POINTER_DOWN
                    | (i << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
            web.dispatchTouchEvent(buildTouch(e, action, i + 1, i, t, t));
        }
    }

    private MotionEvent buildTouch(MotionEvent src, int action, int count,
                                   int actionIndex, long down, long when) {
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[count];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[count];
        for (int i = 0; i < count; i++) {
            MotionEvent.PointerProperties pp = new MotionEvent.PointerProperties();
            pp.id = src.getPointerId(i);
            pp.toolType = MotionEvent.TOOL_TYPE_FINGER;
            props[i] = pp;
            MotionEvent.PointerCoords pc = new MotionEvent.PointerCoords();
            src.getPointerCoords(i, pc);
            coords[i] = pc;
        }
        return MotionEvent.obtain(down, when, action, count, props, coords,
                src.getMetaState(), 0, 1f, 1f, 0, 0,
                InputDevice.SOURCE_TOUCHSCREEN, 0);
    }

    private long streamDownTime(MotionEvent e) {
        return webStreamDownTime > 0 ? webStreamDownTime : e.getDownTime();
    }

    private void forwardStream(MotionEvent e) {
        // 手指数量变了（第三根落下/抬起）：先补一个对应的 pointer 事件
        int count = e.getPointerCount();
        MotionEvent ev = buildTouch(e, MotionEvent.ACTION_MOVE, count, 0,
                streamDownTime(e), e.getEventTime());
        web.dispatchTouchEvent(ev);
        ev.recycle();
    }

    private void forwardPointerUp(MotionEvent e) {
        int count = e.getPointerCount();
        int index = e.getActionIndex();
        int action = MotionEvent.ACTION_POINTER_UP
                | (index << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
        MotionEvent ev = buildTouch(e, action, count, index,
                streamDownTime(e), e.getEventTime());
        web.dispatchTouchEvent(ev);
        ev.recycle();
    }

    /** 双指被判定成「点击」时，给内核发 CANCEL，撤销它已经开始的滚动手势 */
    private void cancelWebStream(MotionEvent e) {
        MotionEvent ev = buildTouch(e, MotionEvent.ACTION_CANCEL, e.getPointerCount(), 0,
                streamDownTime(e), e.getEventTime());
        web.dispatchTouchEvent(ev);
        ev.recycle();
    }

    private void forwardUp(MotionEvent e) {
        MotionEvent ev = buildTouch(e, MotionEvent.ACTION_UP, 1, 0,
                streamDownTime(e), e.getEventTime());
        web.dispatchTouchEvent(ev);
        ev.recycle();
        webStreamDownTime = 0;
    }

    /** evaluateJavascript 回传的是带引号的 JSON 字符串，先还原成对象字符串 */
    private String unquote(String value) {
        if (value == null) {
            return "";
        }
        String v = value;
        if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
            v = v.substring(1, v.length() - 1);
            v = v.replace("\\\"", "\"").replace("\\\\", "\\")
                    .replace("\\n", "\n").replace("\\r", "\r")
                    .replace("\\t", "\t").replace("\\/", "/");
            // evaluateJavascript 偶尔会把中文/符号转成反斜杠 u 开头的 Unicode 转义，这里还原
            try {
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("\\\\u([0-9a-fA-F]{4})").matcher(v);
                StringBuffer sb = new StringBuffer();
                while (m.find()) {
                    m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(
                            String.valueOf((char) Integer.parseInt(m.group(1), 16))));
                }
                m.appendTail(sb);
                v = sb.toString();
            } catch (Throwable ignored) {
            }
        }
        if (v.equals("null")) {
            return "";
        }
        return v;
    }

    // ============================================================
    //  选字复制：双击选词已在 v1.0.41 移除；
    //  v1.0.42 起整套手势收进「复制模式」（功能菜单里开）：
    //  单击松开定起点（橙色圆点）→ 再按住拖动选字 → 松手复制
    // ============================================================

    private void copy(String s) {
        try {
            ClipboardManager cm = (ClipboardManager)
                    activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("青橙", s));
            }
        } catch (Throwable ignored) {
        }
    }

    // ============================================================
    //  输入法 / 键盘
    // ============================================================

    /** 点在输入框上时，确保软键盘弹出来（没接硬件键盘的情况） */
    private void maybeShowImeForEditable() {
        if (hasHardwareKeyboard()) {
            return;
        }
        ui.postDelayed(() -> {
            try {
                web.evaluateJavascript(
                        "(function(){var el=document.activeElement;if(!el)return false;"
                                + "var t=el.tagName?el.tagName.toUpperCase():'';"
                                + "return (t==='INPUT'||t==='TEXTAREA'||el.isContentEditable===true);})();",
                        value -> {
                            if ("true".equals(value)) {
                                try {
                                    web.requestFocus();     // 输入法只对着有焦点的视图弹
                                } catch (Throwable ignored) {
                                }
                                InputMethodManager imm = (InputMethodManager)
                                        activity.getSystemService(Context.INPUT_METHOD_SERVICE);
                                if (imm != null) {
                                    imm.showSoftInput(web, InputMethodManager.SHOW_IMPLICIT);
                                }
                            }
                        });
            } catch (Throwable ignored) {
            }
        }, 250);
    }

    /** 接了外接键盘：点输入框后把软键盘收起来，键盘照常能打字 */
    private void maybeHideImeByHardwareKeyboard() {
        if (!hasHardwareKeyboard()) {
            return;
        }
        final InputMethodManager imm = (InputMethodManager)
                activity.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm == null) {
            return;
        }
        for (long delay : new long[]{120, 320, 640}) {
            ui.postDelayed(() -> {
                try {
                    imm.hideSoftInputFromWindow(web.getWindowToken(), 0);
                } catch (Throwable ignored) {
                }
            }, delay);
        }
    }

    private boolean hasHardwareKeyboard() {
        Configuration c = activity.getResources().getConfiguration();
        return c.keyboard != Configuration.KEYBOARD_NOKEYS
                && c.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO;
    }

    // ============================================================
    //  给页面用的小桥：目前只用于确认脚本可用
    // ============================================================

    private final class DeskBridge {
        @JavascriptInterface
        public void log(String s) {
            // 给网页留的自测出口：只记一小段，避免页面乱刷日志
            if (s == null) {
                return;
            }
            String t = s.length() > 200 ? s.substring(0, 200) : s;
            android.util.Log.d("QCMouse", t);
        }

        /** v1.0.41：页面 rAF 滚动循环每帧来取最新双指位移 */
        @JavascriptInterface
        public String pullScroll() {
            return DeskMouse.this.pullScroll();
        }
    }

    void detach() {
        ui.removeCallbacksAndMessages(null);
        // v1.2.0：页面销毁时把注入过的 JS 桥也摘掉，不留可被脚本访问的接口
        try {
            web.removeJavascriptInterface("QCDesk");
        } catch (Throwable ignored) {
        }
        try {
            container.removeView(cursor);
        } catch (Throwable ignored) {
        }
    }
}
