package com.qingcheng.browser;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.webkit.WebSettings;
import android.webkit.WebView;

/**
 * WebView 内核预热。
 *
 * 为什么需要它：
 *   安卓的网页内核（Chromium）不是 App 一启动就在跑的，第一次创建 WebView 时
 *   才去加载 so、起渲染进程，冷机要几百毫秒到一两秒。这段时间用户看到的就是
 *   「点了网址，屏幕白着、半天不出来」——也就是反馈里的「有的网站好久才能打开」。
 *
 * 做法：
 *   首页显示完（不抢首屏）之后，用 Application 上下文建一个 1x1、不显示、
 *   也不加到任何窗口上的 WebView，让它加载一个极小的空白页。内核初始化、
 *   渲染进程启动在这一步就完成了；用户真正点开网址时，这些准备工作已经做完，
 *   页面能更快开始下载和渲染。
 *
 * 说明：
 *   - 只持有 Application 上下文，不会泄漏 Activity；
 *   - 只建一个，重复调用直接跳过；
 *   - 任何机型上建 WebView 失败都静默放弃，绝不能因此让 App 起不来。
 */
public final class WebViewWarmer {

    /** 预热用的 WebView，进程内只留这一个（只持有 Application 上下文，不会泄漏 Activity） */
    @SuppressLint("StaticFieldLeak")
    private static WebView warmer;
    /** 是否已经安排过（避免反复排队） */
    private static boolean started;
    /** 还没执行的那次预热（释放时要能取消掉，否则会白建一个隐藏 WebView） */
    private static Runnable pending;
    /** 预热实例的存活超时任务（v1.2.0：超过 KEEP_MS 没被用到就自动释放） */
    private static Runnable expiry;
    /** 主线程 Handler，预热和取消都走它 */
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** 延后多久开始预热：先让首页把首帧画出来，别和首页抢 CPU */
    private static final long START_DELAY = 300L;
    /** 预热实例最长保留多久：用户迟迟没进浏览页就自动释放，不长期占着一个隐藏内核页面 */
    private static final long KEEP_MS = 120_000L;

    private WebViewWarmer() {
    }

    /** 安排超时释放：到点还没被浏览页 release() 掉就自动释放 */
    private static void scheduleExpiry() {
        cancelExpiry();
        expiry = () -> {
            expiry = null;
            release();
        };
        MAIN.postDelayed(expiry, KEEP_MS);
    }

    private static void cancelExpiry() {
        if (expiry != null) {
            MAIN.removeCallbacks(expiry);
            expiry = null;
        }
    }

    /**
     * 释放预热用的 WebView。
     *
     * 浏览页真正创建 WebView 之后，这个隐藏实例就没有意义了，
     * 留着只会让进程里同时存在两个内核页面。销毁它不会让内核退出，
     * 后续新建的 WebView 依然是热的（这才是预热的目的）。
     */
    public static void release() {
        cancelExpiry();
        // 还没开始预热（用户点得很快）：把排队的任务取消，别再建了
        if (pending != null) {
            MAIN.removeCallbacks(pending);
            pending = null;
        }
        WebView w = warmer;
        warmer = null;
        started = false;
        if (w == null) {
            return;
        }
        try {
            w.stopLoading();
            w.setWebViewClient(null);
            w.setWebChromeClient(null);
            w.loadUrl("about:blank");
            w.destroy();
        } catch (Throwable ignored) {
            // 个别机型销毁时会抛异常，忽略即可，不影响正常浏览
        }
    }

    /** 在首页启动时调用一次即可（内部会自己延后、自己防重） */
    public static void warmUp(Context context) {
        if (started || context == null) {
            return;
        }
        // v1.2.0：低内存机型跳过预热——多留一个隐藏 WebView 反而更容易把首页挤到后台被杀
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null && am.isLowRamDevice()) {
                return;
            }
        } catch (Throwable ignored) {
        }
        started = true;
        final Context app = context.getApplicationContext();
        pending = () -> {
            pending = null;
            create(app);
        };
        MAIN.postDelayed(pending, START_DELAY);
    }

    /** 真正创建预热用的 WebView（必须在主线程） */
    private static void create(Context app) {
        if (warmer != null) {
            return;
        }
        try {
            WebView w = new WebView(app);
            WebSettings s = w.getSettings();
            // 和浏览页保持同样的基础开关，让内核按同一套配置初始化
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setDatabaseEnabled(true);
            s.setCacheMode(WebSettings.LOAD_DEFAULT);
            // 安全浏览：v1.1.0 安全整改后和浏览页保持一致，重新启用
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    s.setSafeBrowsingEnabled(true);
                } catch (Throwable ignored) {
                    // 个别定制内核没有这个方法，忽略
                }
            }
            w.setVisibility(View.INVISIBLE);
            w.layout(0, 0, 1, 1);
            // 加载一个极小的空白页，触发内核和渲染进程初始化
            w.loadDataWithBaseURL(null,
                    "<!DOCTYPE html><html><head><meta charset=\"utf-8\"></head><body></body></html>",
                    "text/html", "utf-8", null);
            warmer = w;
            // 到点还没进浏览页就自动释放（v1.2.0）
            scheduleExpiry();
        } catch (Throwable t) {
            // 预热只是为了更快，失败了就当没这回事
            warmer = null;
            started = false;
        }
    }
}
