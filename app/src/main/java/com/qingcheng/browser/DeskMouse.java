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

import org.json.JSONObject;

/**
 * 电脑模式的「触控板鼠标」（v1.0.29 新增）。
 *
 * 为什么需要它：电脑模式的页面是按 1600 的电脑窗口宽度排版的，元素又小又密，
 * 手机上用手指直接点经常点不中；而且真电脑的网页大量依赖 hover、右键、
 * 文字选中拖拽这些鼠标行为，手指根本表达不出来。
 *
 * 现在在网页上面盖一层透明的手势层，把单指手势翻译成鼠标事件：
 *   单指滑动 —— 光标按比例跟着移动（触控板式相对位移，手指不会被光标的箭头挡住）；
 *               滑动只移动光标，绝不选字（v1.0.30 修正：以前被误判成拖拽划选）；
 *   轻点     —— 光标位置左键单击（派发真实触摸，输入框能聚焦、能弹输入法）；
 *   双击     —— 选中光标下的一个词，再弹「复制」确认（点复制才真正复制，
 *               避免选字/复制太敏感、误触）；
 *   长按     —— 光标位置右键菜单（打开/复制链接、保存/复制图片、复制选中的文字、刷新）；
 *   双指点击 —— 右键单击（撤销内核里那次手势，直接弹右键菜单）；
 *   双指滑动 —— 滚动「光标所在位置」的那一层。做法：把双指位移交给网页脚本，
 *               脚本从光标下的元素往上找第一个真正能滚的容器（弹窗、列表、
 *               页面），直接改它的 scrollTop —— 弹窗里滚弹窗，弹到底才链到页面。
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

    /** 上层页面要做的事：打开链接 / 保存图片 / 提示 */
    public interface Host {
        void deskOpenUrl(String url);

        void deskSaveImage(String src);

        void deskToast(String msg);
    }

    // 触控板手感：手指移动 1dp，光标移动 2dp。太小够不着，太大不好瞄。
    private static final float GAIN = 2.0f;
    // 一次「轻点」允许的最大位移（超过就算拖动光标，不点击）
    private static final int TAP_SLOP_DP = 10;
    // 按住不动多久算「长按右键」
    private static final long LONG_PRESS_MS = 480;
    // 轻点持续超过这个时间就不当点击了（防止长按后松手又点一下）
    private static final long TAP_MAX_MS = 300;
    // 两次轻点间隔小于这个时间算双击
    private static final long DOUBLE_TAP_MS = 320;
    // 双指按下后位移小于这个距离、时间短于下面这个值，就算「双指点击 = 右键」
    private static final int TWO_TAP_SLOP_DP = 14;
    private static final long TWO_TAP_MAX_MS = 340;
    // 双指手势分类容差：中心位移或两指间距变化超过它才判定是「滑动」还是「捏合」
    private static final int TWO_CLASSIFY_SLOP_DP = 8;
    // 双指手势的三种形态：还没定 / 滚动光标区域 / 捏合缩放
    private static final int TWO_MODE_NONE = 0;
    private static final int TWO_MODE_SCROLL = 1;
    private static final int TWO_MODE_PINCH = 2;
    // 双指滚动攒多久送进网页一次（16ms ≈ 每帧，太频繁纯耗电）
    private static final long SCROLL_FLUSH_MS = 16;

    private final Activity activity;
    private final FrameLayout container;
    private final WebView web;
    private final Host host;
    private final CursorView cursor;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final float density;

    private boolean enabled;
    private boolean externalMouseSeen;     // 见过真实鼠标事件，箭头交给系统画

    // 光标位置（容器坐标，左上角为原点；这是箭头尖的位置）
    private float cx = -1;
    private float cy = -1;

    // 当前手势状态
    private long downTime;
    private float downX, downY;            // 手指按下位置
    private float lastX, lastY;            // 上一次手指位置
    private float touchDist;               // 从上一次移动算起的累计位移
    private boolean moved;                 // 本次手势是否已超出点击容差
    private boolean rightFired;            // 长按/双指右键已触发
    private boolean webStreaming;          // 触控已整段转给 WebView（双指）
    private boolean doublePending;         // 上一次轻点在等第二次
    private long lastTapTime;
    private float lastTapX, lastTapY;
    private long lastHoverAt;

    // 双指手势：用来区分「双指点击」（右键）和「双指滑动」（滚动/缩放）
    private float twoStartX, twoStartY;
    private float twoMaxMove;
    private long twoStartTime;
    private boolean twoGesture;            // 本次手势出现过双指
    private int twoMode = TWO_MODE_NONE;   // 双指形态：滚动 / 捏合
    private float twoLastCx, twoLastCy;    // 双指中心（滚动模式逐帧算位移用）
    private float twoStartDist;            // 双指起始间距（区分捏合用）

    // 双指滚动：把双指位移攒起来交给网页脚本，由脚本在「光标位置」
    // 往上找真正能滚的容器（弹窗、列表、页面）直接改 scrollTop。
    private float scrollDx, scrollDy;      // 攒下的位移（容器物理像素）
    private boolean scrollFlushPosted;     // 是否已排了「送进网页」的定时
    private boolean trackerInstalled;      // 记录鼠标位置的脚本是否已装好（装过就不重复注入）
    private boolean scrollingFlagged;      // 是否已经告诉页面「正在滑动」

    private final Runnable longPressTask = new Runnable() {
        @Override
        public void run() {
            if (enabled && !moved && !webStreaming) {
                rightFired = true;
                showRightClickMenu();
            }
        }
    };

    /** 把攒下的双指位移送进网页：由脚本在光标处找可滚容器并滚动 */
    private final Runnable scrollFlush = new Runnable() {
        @Override
        public void run() {
            scrollFlushPosted = false;
            float dx = scrollDx;
            float dy = scrollDy;
            scrollDx = 0;
            scrollDy = 0;
            if (dx == 0 && dy == 0) {
                return;
            }
            int vw = container.getWidth();
            int vh = container.getHeight();
            js(String.format(java.util.Locale.US,
                    "window.__qcScrollAt&&window.__qcScrollAt(%f,%f,%f,%f,%d,%d);",
                    dx, dy, cx, cy, vw, vh));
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

    /** 页面加载完成时调一次：装一个只记录「鼠标最后经过的元素」的小脚本，右键菜单要用 */
    public void onPageFinished() {
        trackerInstalled = false;
        if (enabled) {
            injectTracker();
        }
    }

    /** 页面开始加载时调一次：新页面里还没有那个脚本，要重新装 */
    public void onPageStarted() {
        trackerInstalled = false;
    }

    private void injectTracker() {
        if (trackerInstalled) {
            return;                      // 已经装过了，别再重复注入（每次注入都要重新解析一遍脚本）
        }
        trackerInstalled = true;
        try {
            web.evaluateJavascript(
                    "(function(){if(window.__qcDeskHook)return;window.__qcDeskHook=1;"
                            + "window.__qcDeskEl=null;window.__qcDeskX=0;window.__qcDeskY=0;"
                            + "document.addEventListener('mousemove',function(e){"
                            + "window.__qcDeskEl=e.target;window.__qcDeskX=e.clientX;"
                            + "window.__qcDeskY=e.clientY;},true);"
                            // 双击选词：选中光标位置下的一个词（英文/数字按整词，
                            // 中文按连续汉字、限 8 字避免选一整句），返回选中的文字。
                            // 注意只负责"选中"，复制由 Java 侧弹确认框再决定，
                            // 这样双击不会误复制（用户反馈选字/复制太敏感）。
                            + "window.__qcSelectWord=function(){"
                            + "try{"
                            + "var x=window.__qcDeskX||0,y=window.__qcDeskY||0;"
                            + "if(!document.caretRangeFromPoint)return '';"
                            + "var r=document.caretRangeFromPoint(x,y);"
                            + "if(!r)return '';"
                            + "var n=r.startContainer,o=r.startOffset;"
                            + "if(!n||n.nodeType!==3)return '';"
                            + "var s=n.nodeValue||'';"
                            + "if(o<0||o>s.length)return '';"
                            + "var isw=function(c){if(!c)return false;var u=c.charCodeAt(0);"
                            + "return (u>=48&&u<=57)||(u>=65&&u<=90)||(u>=97&&u<=122)"
                            + "||u===95||u===45;};"
                            + "var isCJK=function(c){if(!c)return false;var u=c.charCodeAt(0);"
                            + "return (u>=0x4e00&&u<=0x9fff)||(u>=0x3400&&u<=0x4dbf);};"
                            + "var a=o,b=o;"
                            + "while(a>0){var c1=s.charAt(a-1);if(isw(c1)||isCJK(c1))a--;else break;}"
                            + "while(b<s.length){var c2=s.charAt(b);if(isw(c2)||isCJK(c2))b++;else break;}"
                            + "if(a===b)return '';"
                            + "var ch=s.charAt(o)||s.charAt(a)||'';"
                            + "if(isCJK(ch)&&(b-a)>8){b=a+8;}"
                            + "var rng=document.createRange();"
                            + "rng.setStart(n,a);rng.setEnd(n,b);"
                            + "var sel=window.getSelection();"
                            + "sel.removeAllRanges();sel.addRange(rng);"
                            + "return sel.toString();"
                            + "}catch(e){return '';}};"
                            // 双指滚动：在光标位置（物理坐标实时换算成 CSS 坐标）往上找
                            // 第一个真正能滚的容器，直接改它的 scrollTop。
                            // 关键：overflow 为 hidden 的容器（el-scrollbar 那类）也认，
                            // 内核触摸滚动会跳过它、只滚外层页面，所以这里自己滚。
                            //
                            // 性能（v1.0.39）：以前每帧都重新 elementFromPoint + 逐层
                            // getComputedStyle 找容器，一帧要读几千个元素的样子和位置，
                            // 页面越重越卡（用户说的"双指滑动有的网页很慢"）。
                            // 现在：第一次找到的容器缓存起来（window.__qcScrollTarget），
                            // 之后每帧只改它的 scrollTop；只有滚到头了才重新找。
                            + "window.__qcScrollAt=function(dx,dy,cx,cy,vw,vh){"
                            + "try{"
                            + "var vv=window.visualViewport||null;"
                            + "var lw=window.innerWidth||document.documentElement.clientWidth||1;"
                            + "var lh=window.innerHeight||document.documentElement.clientHeight||1;"
                            + "var kx=(vw>0)?(lw/vw):1;if(!(kx>0))kx=1;"
                            + "var ky=(vh>0)?(lh/vh):1;if(!(ky>0))ky=1;"
                            + "var ox=vv?vv.offsetLeft:0,oy=vv?vv.offsetTop:0;"
                            + "var x=cx*kx+ox,y=cy*ky+oy;"
                            + "var sx=-dx*kx,sy=-dy*ky;"
                            + "var vert=Math.abs(sy)>=Math.abs(sx);"
                            + "var amt=vert?sy:sx;"
                            // 1) 先用上一次找到的容器（省掉每帧 elementFromPoint + getComputedStyle）
                            + "var t=window.__qcScrollTarget;"
                            + "if(t&&t.isConnected){"
                            // 只读 scrollTop：它不会触发布局重算；
                            // scrollHeight/clientHeight 会强制重排，页面重的时候很贵，
                            // 所以把「还能滚多少」缓存起来，隔十几帧再校一次。
                            + "var cur=vert?t.scrollTop:t.scrollLeft;"
                            + "var max=window.__qcScrollMax;"
                            + "if(max===null||max===undefined){"
                            + "max=vert?(t.scrollHeight-t.clientHeight):(t.scrollWidth-t.clientWidth);"
                            + "window.__qcScrollMax=max;}"
                            + "if(max>2&&((amt>0&&cur<max-1)||(amt<0&&cur>1))){"
                            + "if(vert)t.scrollTop+=amt;else t.scrollLeft+=amt;"
                            + "window.__qcScrollFrames=(window.__qcScrollFrames||0)+1;"
                            + "if(window.__qcScrollFrames%15===0){"
                            + "window.__qcScrollMax=vert?(t.scrollHeight-t.clientHeight)"
                            + ":(t.scrollWidth-t.clientWidth);}"
                            + "return 'CACHED';"
                            + "}"
                            + "window.__qcScrollTarget=null;window.__qcScrollMax=null;"
                            + "}"
                            // 2) 重新找（只在手势开始或滚到头时执行一次）
                            + "var el=document.elementFromPoint(x,y);"
                            + "var n=0;"
                            + "while(el&&el!==document.documentElement&&el!==document.body&&n++<40){"
                            + "var max2=vert?(el.scrollHeight-el.clientHeight):(el.scrollWidth-el.clientWidth);"
                            // 先用尺寸筛一遍：明显不能滚的容器直接跳过，不去算它的样式
                            + "if(max2>2){"
                            + "var cs=null;try{cs=getComputedStyle(el);}catch(e){break;}"
                            + "if(cs){"
                            + "var ov=vert?cs.overflowY:cs.overflowX;"
                            + "var cur2=vert?el.scrollTop:el.scrollLeft;"
                            + "var can=(ov==='auto'||ov==='scroll'||ov==='overlay'||ov==='hidden');"
                            + "if(can&&((amt>0&&cur2<max2-1)||(amt<0&&cur2>1))){"
                            + "if(vert)el.scrollTop+=amt;else el.scrollLeft+=amt;"
                            + "window.__qcScrollTarget=el;"
                            + "return (el.className&&el.className.split)?(el.tagName+'.'+String(el.className).split(' ')[0]):el.tagName;"
                            + "}"
                            + "}"
                            + "}"
                            + "el=el.parentElement;"
                            + "}"
                            + "var se=document.scrollingElement||document.documentElement;"
                            + "if(se){"
                            + "if(vert)se.scrollTop+=amt;else se.scrollLeft+=amt;"
                            // 页面本身也是滚动容器，一样缓存起来，别每帧重找
                            + "window.__qcScrollTarget=se;"
                            + "window.__qcScrollMax=vert?(se.scrollHeight-se.clientHeight)"
                            + ":(se.scrollWidth-se.clientWidth);"
                            + "}"
                            + "return 'PAGE';"
                            + "}catch(e){return null;}};})();", null);
        } catch (Throwable ignored) {
        }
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
        private final Path arrow = new Path();
        private float rippleX, rippleY, rippleR;
        private int rippleAlpha;

        CursorView(Context ctx) {
            super(ctx);
            arrowFill.setColor(Color.WHITE);
            arrowFill.setStyle(Paint.Style.FILL);
            arrowEdge.setColor(0xCC202020);
            arrowEdge.setStyle(Paint.Style.STROKE);
            arrowEdge.setStrokeWidth(1.4f * ctx.getResources().getDisplayMetrics().density);
            ripplePaint.setStyle(Paint.Style.STROKE);
            ripplePaint.setStrokeWidth(2f * ctx.getResources().getDisplayMetrics().density);
            buildArrowPath(22f * ctx.getResources().getDisplayMetrics().density);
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
            int save = canvas.save();
            canvas.translate(cx, cy);
            // 先画一圈淡阴影，白色箭头压在深色/浅色页面上都看得清
            arrowEdge.setShadowLayer(2.5f * getResources().getDisplayMetrics().density,
                    0, 1, 0x55000000);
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
                rightFired = false;
                webStreaming = false;
                twoMaxMove = 0;
                twoGesture = false;
                twoMode = TWO_MODE_NONE;
                ui.removeCallbacks(longPressTask);
                ui.postDelayed(longPressTask, LONG_PRESS_MS);
                return true;
            }
            case MotionEvent.ACTION_POINTER_DOWN: {
                // 第二根手指落下：先不急着交出触摸，等手指动起来再判定是
                // 「滑动」（滚光标所在区域）还是「捏合」（缩放页面）。
                // 同时记下「双指起点」，松手时如果几乎没动，就当作双指点击 = 右键。
                ui.removeCallbacks(longPressTask);
                moved = true;
                twoGesture = true;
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
                if (webStreaming) {
                    trackTwoFingerMove(e);
                    forwardStream(e);
                    return true;
                }
                if (twoGesture && e.getPointerCount() >= 2) {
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
                }
                if (!moved) {
                    return true;                          // 还没到点击容差，连光标都不动
                }
                // 单指滑动 = 只移动光标。以前这里会把慢速滑动当成「按住拖拽划选」，
                // 结果一移光标就选出一片文字，v1.0.30 起彻底去掉。
                moveCursor(dx, dy);
                syncHover();
                return true;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                if (webStreaming) {
                    forwardPointerUp(e);
                } else if (twoGesture) {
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
                setScrollingFlag(false);
                if (webStreaming) {
                    // 双指几乎没动、时间又短 → 双指点击。先给内核发 CANCEL 撤销这次手势
                    //（否则它可能判成一次点击/惯性），再弹右键菜单。
                    boolean twoTap = twoMaxMove < TWO_TAP_SLOP_DP * density
                            && (e.getEventTime() - twoStartTime) <= TWO_TAP_MAX_MS;
                    if (twoTap) {
                        cancelWebStream(e);
                        webStreaming = false;
                        rightFired = true;
                        resetGesture();
                        showRightClickMenu();
                    } else {
                        forwardUp(e);
                        webStreaming = false;
                    }
                    return true;
                }
                if (twoGesture) {
                    // 滚动模式不走到这（位移已经交给网页脚本滚完就结束）；
                    // 这里只在「双指原地点击 = 右键」时收尾。
                    boolean twoTap = twoMaxMove < TWO_TAP_SLOP_DP * density
                            && (e.getEventTime() - twoStartTime) <= TWO_TAP_MAX_MS;
                    if (twoTap && !rightFired) {
                        rightFired = true;
                        showRightClickMenu();
                    }
                    resetGesture();
                    return true;
                }
                final long held = e.getEventTime() - downTime;
                if (rightFired) {
                    rightFired = false;                  // 右键菜单已经弹过，松手不再点击
                    return true;
                }
                if (!moved && held <= TAP_MAX_MS) {
                    doTap();
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                ui.removeCallbacks(longPressTask);
                setScrollingFlag(false);
                if (webStreaming) {
                    cancelWebStream(e);
                    webStreaming = false;
                }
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
        if (twoMode == TWO_MODE_NONE) {
            if (centerMove < slop && spread < slop) {
                return;                          // 还没动起来，先不动手
            }
            // 只有间距变化是主要特征时才算捏合；否则一律当滚动
            boolean pinch = spread > slop * 1.5f && spread > centerMove * 2.5f;
            twoMode = pinch ? TWO_MODE_PINCH : TWO_MODE_SCROLL;
            if (twoMode == TWO_MODE_PINCH) {
                twoLastCx = cxm;
                twoLastCy = cym;
                startWebStream(e);
                return;
            }
            // 进入滚动：把从手势开始到现在的累计位移攒下来，稍后交给网页脚本滚。
            scrollDx += cxm - twoLastCx;
            scrollDy += cym - twoLastCy;
            twoLastCx = cxm;
            twoLastCy = cym;
            setScrollingFlag(true);
            scheduleScrollFlush();
            return;
        }
        if (twoMode == TWO_MODE_PINCH) {
            // 已经交回 WebView 缩放了，保持原样
            forwardStream(e);
            twoLastCx = cxm;
            twoLastCy = cym;
            return;
        }
        // 滚动模式：把这一帧的双指位移攒下来，交给网页脚本滚光标下的容器
        scrollDx += cxm - twoLastCx;
        scrollDy += cym - twoLastCy;
        twoLastCx = cxm;
        twoLastCy = cym;
        scheduleScrollFlush();
    }

    /** 有位移就排一个「送进网页」的定时（每帧最多一次） */
    private void scheduleScrollFlush() {
        if (!scrollFlushPosted) {
            scrollFlushPosted = true;
            ui.postDelayed(scrollFlush, SCROLL_FLUSH_MS);
        }
    }

    /**
     * 告诉页面「用户正在滑动」。
     *
     * 页面里那些自动扫描 DOM 的脚本（弹窗救援就是其中一个）看到这个标记
     * 就会先歇一歇——扫描要读几千个元素的样子和位置，正好和滚动的重排抢主线程，
     * 页面越重越卡（用户反馈的"双指滑动有的网页很慢"）。
     */
    private void setScrollingFlag(boolean on) {
        if (on == scrollingFlagged) {
            return;
        }
        scrollingFlagged = on;
        js(on ? "window.__qcScrolling=1;" : "window.__qcScrolling=0;");
    }

    private void resetGesture() {
        ui.removeCallbacks(longPressTask);
        moved = false;
        rightFired = false;
        webStreaming = false;
        touchDist = 0;
        twoMaxMove = 0;
        twoGesture = false;
        twoMode = TWO_MODE_NONE;
        scrollDx = 0;
        scrollDy = 0;
        setScrollingFlag(false);
    }

    /**
     * 轻点：在光标位置派发一次「真实触摸」。
     *
     * 为什么不用网页脚本合成 click：合成事件是不可信的，浏览器只让它冒泡，
     * 不会执行默认行为 —— 输入框不聚焦、不弹输入法、select 不下拉、file 不弹选择器。
     * 而合成的触摸事件走的是 WebView 自己的触摸分发，内核当成真手指处理，
     * 聚焦、输入法、下拉框、上传按钮全都正常（v1.0.30 修正"点不进输入框"）。
     *
     * 双击：选中光标下的一个词，再弹「复制」确认——只有用户点「复制」才真正复制，
     * 选字/复制不再像以前那样"一点/一拖就选中一片、还容易误复制"。
     */
    private void doTap() {
        long now = SystemClock.uptimeMillis();
        boolean isDouble = doublePending
                && (now - lastTapTime) <= DOUBLE_TAP_MS
                && Math.abs(lastTapX - cx) < 40 * density
                && Math.abs(lastTapY - cy) < 40 * density;
        doublePending = false;
        lastTapTime = now;
        lastTapX = cx;
        lastTapY = cy;

        if (isDouble) {
            // 双击 = 选中光标下的一个词，选完弹「复制」确认，用户点复制才真正复制。
            // 以前选字/复制太敏感：双击就选一片、拖动又划选、右键菜单里随时能复制，
            // 现在统一改成「双击选词 + 明确确认」这一条路。
            syncHover();
            cursor.showRipple(cx, cy, true);
            web.evaluateJavascript(
                    "window.__qcSelectWord?window.__qcSelectWord():''",
                    value -> {
                        String word = unquote(value);
                        if (word != null && !word.isEmpty()) {
                            showCopyConfirm(word);
                        }
                    });
            maybeShowImeForEditable();
            return;
        }
        tapAt(cx, cy);
        cursor.showRipple(cx, cy, false);
        doublePending = true;
        ui.postDelayed(() -> doublePending = false, DOUBLE_TAP_MS);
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

    private void startWebStream(MotionEvent e) {
        if (webStreaming) {
            return;
        }
        webStreaming = true;
        final int count = e.getPointerCount();
        long t = e.getEventTime();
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

    private void forwardStream(MotionEvent e) {
        // 手指数量变了（第三根落下/抬起）：先补一个对应的 pointer 事件
        int count = e.getPointerCount();
        MotionEvent ev = buildTouch(e, MotionEvent.ACTION_MOVE, count, 0,
                e.getDownTime(), e.getEventTime());
        web.dispatchTouchEvent(ev);
        ev.recycle();
    }

    private void forwardPointerUp(MotionEvent e) {
        int count = e.getPointerCount();
        int index = e.getActionIndex();
        int action = MotionEvent.ACTION_POINTER_UP
                | (index << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
        MotionEvent ev = buildTouch(e, action, count, index,
                e.getDownTime(), e.getEventTime());
        web.dispatchTouchEvent(ev);
        ev.recycle();
    }

    /** 双指被判定成「点击」时，给内核发 CANCEL，撤销它已经开始的滚动手势 */
    private void cancelWebStream(MotionEvent e) {
        MotionEvent ev = buildTouch(e, MotionEvent.ACTION_CANCEL, e.getPointerCount(), 0,
                e.getDownTime(), e.getEventTime());
        web.dispatchTouchEvent(ev);
        ev.recycle();
    }

    private void forwardUp(MotionEvent e) {
        MotionEvent ev = buildTouch(e, MotionEvent.ACTION_UP, 1, 0,
                e.getDownTime(), e.getEventTime());
        web.dispatchTouchEvent(ev);
        ev.recycle();
    }

    // ============================================================
    //  长按 = 右键菜单
    // ============================================================

    private void showRightClickMenu() {
        cursor.showRipple(cx, cy, true);
        final String js =
                "(function(){var el=window.__qcDeskEl;if(!el)return '';"
                        + "var a=null,img=null;"
                        + "try{a=el.closest?el.closest('a'):null;}catch(e){}"
                        + "try{img=(el.tagName==='IMG')?el:(el.querySelector?el.querySelector('img'):null);}"
                        + "catch(e){}"
                        + "var txt='';try{txt=(el.innerText||el.textContent||'').replace(/\\s+/g,' ').trim();}"
                        + "catch(e){}"
                        + "if(txt.length>120)txt=txt.substring(0,120);"
                        + "var inp='';try{"
                        + "var t=el.tagName?el.tagName.toUpperCase():'';"
                        + "if(t==='INPUT'||t==='TEXTAREA'||el.isContentEditable)inp=t||'EDITOR';"
                        + "}catch(e){}"
                        + "var sel='';try{sel=String(window.getSelection()||'').trim();}catch(e){}"
                        + "if(sel.length>4000)sel=sel.substring(0,4000);"
                        + "return JSON.stringify({href:a?(a.href||''):'',"
                        + "src:img?(img.currentSrc||img.src||''):'',"
                        + "text:txt,input:inp,sel:sel});})();";
        try {
            web.evaluateJavascript(js, value -> {
                String json = unquote(value);
                showMenuFromHit(json);
            });
        } catch (Throwable t) {
            showMenuFromHit("");
        }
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
                    .replace("\\n", "\n").replace("\\/", "/");
        }
        if (v.equals("null")) {
            return "";
        }
        return v;
    }

    private void showMenuFromHit(String json) {
        String href = "";
        String src = "";
        String sel = "";
        try {
            if (json != null && !json.isEmpty()) {
                JSONObject o = new JSONObject(json);
                href = o.optString("href", "");
                src = o.optString("src", "");
                sel = o.optString("sel", "");
            }
        } catch (Throwable ignored) {
        }

        final java.util.ArrayList<String> items = new java.util.ArrayList<>();
        final java.util.ArrayList<String> acts = new java.util.ArrayList<>();
        if (!href.isEmpty()) {
            items.add("打开链接");
            acts.add("open");
            items.add("复制链接地址");
            acts.add("copy_href");
        }
        if (!src.isEmpty()) {
            items.add("保存这张图片");
            acts.add("save_img");
            if (!src.startsWith("data:")) {
                items.add("复制图片地址");
                acts.add("copy_src");
            }
        }
        if (!sel.isEmpty()) {
            items.add("复制选中的文字");
            acts.add("copy_sel");
        }
        items.add("复制网页地址");
        acts.add("copy_page_url");
        items.add("刷新页面");
        acts.add("reload");
        if (items.isEmpty()) {
            return;
        }
        final String fHref = href;
        final String fSrc = src;
        final String fSel = sel;
        QCDialog.actions(activity, "网页右键",
                fHref.isEmpty() ? "光标位置" : shortUrl(fHref),
                items.toArray(new String[0]),
                index -> {
                    String act = acts.get(index);
                    switch (act) {
                        case "open":
                            host.deskOpenUrl(fHref);
                            break;
                        case "copy_href":
                            copy(fHref);
                            host.deskToast("已复制链接");
                            break;
                        case "save_img":
                            host.deskSaveImage(fSrc);
                            break;
                        case "copy_src":
                            copy(fSrc);
                            host.deskToast("已复制图片地址");
                            break;
                        case "copy_sel":
                            copy(fSel);
                            host.deskToast("已复制选中文字");
                            break;
                        case "copy_page_url":
                            copy(web.getUrl());
                            host.deskToast("已复制网页地址");
                            break;
                        case "reload":
                            web.reload();
                            break;
                        default:
                            break;
                    }
                }, null);
    }

    private String shortUrl(String url) {
        String u = url;
        if (u.length() > 60) {
            u = u.substring(0, 57) + "…";
        }
        return u;
    }

    /** 双击选词后弹「复制」确认：用户点复制才真正复制，避免误触 */
    private void showCopyConfirm(final String word) {
        String preview = word.length() > 24 ? word.substring(0, 24) + "…" : word;
        QCDialog.actions(activity, "已选中文字", "「" + preview + "」",
                new String[]{"复制"},
                index -> {
                    if (index == 0) {
                        copy(word);
                        host.deskToast("已复制");
                    }
                },
                null);
    }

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
    }

    void detach() {
        ui.removeCallbacksAndMessages(null);
        try {
            container.removeView(cursor);
        } catch (Throwable ignored) {
        }
    }
}
