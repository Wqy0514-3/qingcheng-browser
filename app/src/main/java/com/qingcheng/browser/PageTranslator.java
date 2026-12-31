package com.qingcheng.browser;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.WebView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.webkit.JavaScriptReplyProxy;
import androidx.webkit.WebMessageCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import com.qingcheng.browser.core.TranslateConfig;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 网页 AI 翻译的「网页 ↔ App」桥（v1.4.0 新增）。
 *
 * 分工：
 *   - 页面脚本（assets/qc_translate.js）负责找文字、替换显示、还原原文、段落点译；
 *   - 本类负责接收页面的翻译请求，用用户自己配置的 AI 接口翻译，再把译文送回页面；
 *   - 菜单里的「实时翻译 / 段落点译 / 翻译选中文字」也都由这里落到当前网页上。
 *
 * 安全：
 *   - 用 WebViewCompat.addWebMessageListener 而不是 addJavascriptInterface，
 *     只接受顶层主框架、且消息来源 origin 必须与当前页面一致（和 FormFill 同一套校验）；
 *   - 只处理 http / https 网页；密钥只留在 Native 端，页面的任何脚本都拿不到；
 *   - 每次顶层页面开始加载就作废旧页面的在途请求，避免把上一页的译文贴到新页面上。
 */
public final class PageTranslator {

    private static final String BRIDGE_NAME = "QCTranslate";
    private static final String ASSET_JS = "qc_translate.js";
    /** 一次请求最多让 AI 翻多少段（整页翻译每批 ≤12 段；段落点译一个段落也远小于这个数） */
    private static final int MAX_ITEMS_PER_REQ = 50;
    private static final int MAX_CHARS_PER_REQ = 30_000;
    private static final int MAX_SELECTION_CHARS = 3000;

    /** JS 脚本内容只从 assets 读一次 */
    private static volatile String sJsCode;

    private final Activity activity;
    private final WebView web;
    private final TranslateStore store;
    private final Prefs prefs;
    private final Handler main = new Handler(Looper.getMainLooper());

    private boolean installed = false;
    private boolean unsupportedWarned = false;
    private int pageGeneration = 0;

    /** 当前页面是否已经开着整页翻译（和设置里的开关分开记，方便对比后自动同步） */
    private boolean appliedRunning = false;
    private String appliedTarget = "";
    private String appliedSource = "";
    /** 当前页面的「段落点译」是否开启（换页后自动关闭，避免新页面一点就拦截点击） */
    private boolean tapMode = false;
    private boolean pageEligible = false;
    /** 已提醒过「实时翻译开着但没配置 AI」的页面代次，避免每次 onResume 都弹 */
    private int warnedUnconfiguredGen = -1;
    /** 已提醒过「无痕浏览不自动翻译」的页面代次 */
    private int warnedIncognitoGen = -1;

    public PageTranslator(Activity activity, WebView web, TranslateStore store, Prefs prefs) {
        this.activity = activity;
        this.web = web;
        this.store = store;
        this.prefs = prefs;
        install();
    }

    private void install() {
        try {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                installed = false;
                return;
            }
            WebViewCompat.addWebMessageListener(web, BRIDGE_NAME,
                    Collections.singleton("*"),
                    new WebViewCompat.WebMessageListener() {
                        @Override
                        public void onPostMessage(WebView view, WebMessageCompat message,
                                                  Uri sourceOrigin, boolean isMainFrame,
                                                  JavaScriptReplyProxy replyProxy) {
                            handleMessage(view, message, sourceOrigin, isMainFrame);
                        }
                    });
            installed = true;
        } catch (Throwable t) {
            installed = false;
        }
    }

    /** 当前系统 WebView 内核是否支持网页翻译通道 */
    public boolean isSupported() {
        return installed;
    }

    public boolean isTapMode() {
        return tapMode;
    }

    /** 当前页面是不是已经加载好的 http/https 网页 */
    public boolean isPageReady() {
        return installed && pageEligible;
    }

    // ============================================================
    //  页面生命周期
    // ============================================================

    /** 顶层页面开始加载：旧页面的状态全部作废 */
    public void onPageStarted(String url) {
        pageGeneration++;
        tapMode = false;
        appliedRunning = false;
        appliedTarget = "";
        appliedSource = "";
        pageEligible = UrlSafety.isHttpOrHttps(url);
    }

    /** 页面加载完成：注入翻译脚本，并按设置决定是否开始实时翻译 */
    public void onPageFinished(String url) {
        if (!installed) {
            if (store.isRealtimeEnabled() && !unsupportedWarned && UrlSafety.isHttpOrHttps(url)) {
                unsupportedWarned = true;
                toast("当前系统 WebView 内核太旧，不支持网页翻译，请先更新系统 WebView");
            }
            return;
        }
        if (!UrlSafety.isHttpOrHttps(url)) {
            return;
        }
        pageEligible = true;
        eval(injectScript());
        syncWithSettings();
    }

    /** 回到浏览页时调用：设置页可能改过开关或语言 */
    public void onResume() {
        if (installed) {
            syncWithSettings();
        }
    }

    /**
     * 把设置里的开关、源语言、目标语言同步到当前页面：
     *   - 开着实时翻译且配置完整 → 页面没翻就 start，语言变了就还原后重新翻；
     *   - 关掉实时翻译 → stop 并还原原文；
     *   - 段落点译状态顺便同步一次。
     */
    public void syncWithSettings() {
        if (!installed || !pageEligible || web == null) {
            return;
        }
        TranslateStore.Config cfg = store.snapshot();
        pushConfig(cfg);
        boolean incognito = prefs != null && prefs.isIncognito();
        boolean desired = cfg.realtimeEnabled && cfg.isComplete() && !incognito;
        if (cfg.realtimeEnabled && !cfg.isComplete()) {
            if (warnedUnconfiguredGen != pageGeneration) {
                warnedUnconfiguredGen = pageGeneration;
                toast("实时翻译已开启，但还没有配置 AI 翻译，请到「设置 → AI 翻译设置」填写");
            }
        } else if (cfg.realtimeEnabled && incognito && !appliedRunning) {
            // 无痕浏览不自动把整页文字发给 AI；手动点「段落点译 / 翻译选中文字」仍然可以用
            if (warnedIncognitoGen != pageGeneration) {
                warnedIncognitoGen = pageGeneration;
                toast("无痕浏览时不自动翻译网页；需要时可在菜单里用「段落点译」或「翻译选中文字」");
            }
        }
        if (desired) {
            boolean langChanged = appliedRunning
                    && (!appliedTarget.equals(cfg.targetCode) || !appliedSource.equals(cfg.sourceCode));
            if (appliedRunning && langChanged) {
                eval("window.__qcTranslate&&window.__qcTranslate.stop(true);");
                appliedRunning = false;
            }
            if (!appliedRunning) {
                appliedRunning = true;
                appliedTarget = cfg.targetCode;
                appliedSource = cfg.sourceCode;
                eval("window.__qcTranslate&&window.__qcTranslate.start();");
            }
        } else if (appliedRunning) {
            appliedRunning = false;
            eval("window.__qcTranslate&&window.__qcTranslate.stop(true);");
        }
    }

    /** 把语言和点译开关下发给页面脚本 */
    private void pushConfig(TranslateStore.Config cfg) {
        try {
            JSONObject o = new JSONObject();
            o.put("source", cfg.sourceCode);
            o.put("target", cfg.targetCode);
            o.put("tapMode", tapMode);
            eval("window.__qcTranslate&&window.__qcTranslate.setConfig(" + o + ");");
        } catch (Throwable ignored) {
        }
    }

    // ============================================================
    //  菜单动作（由 BrowserActivity 调用）
    // ============================================================

    /** 开启 / 关闭当前页面的「段落点译」 */
    public void setTapMode(boolean on) {
        tapMode = on;
        if (installed && pageEligible) {
            eval("window.__qcTranslate&&window.__qcTranslate.setTapMode(" + (on ? "true" : "false") + ");");
        }
    }

    /**
     * 翻译网页里当前选中的文字，结果用弹窗显示（原文 + 译文 + 复制）。
     * 调用前 BrowserActivity 已确认 AI 配置可用。
     */
    public void translateSelection() {
        if (!installed) {
            toast("当前系统 WebView 内核太旧，不支持网页翻译");
            return;
        }
        if (!pageEligible) {
            toast("请在网页里选中要翻译的文字");
            return;
        }
        final int gen = pageGeneration;
        web.evaluateJavascript(
                "(function(){try{return (window.__qcTranslate&&window.__qcTranslate.selection)"
                        + "?window.__qcTranslate.selection():String(window.getSelection?window.getSelection():'');}"
                        + "catch(e){return '';}})()",
                value -> {
                    if (gen != pageGeneration || isDead()) {
                        return;
                    }
                    String sel = decodeJsString(value).trim();
                    if (sel.isEmpty()) {
                        toast("请先在网页里选中要翻译的文字，再点「翻译选中文字」");
                        return;
                    }
                    if (sel.length() > MAX_SELECTION_CHARS) {
                        toast("选中的文字太长了（最多 " + MAX_SELECTION_CHARS + " 字），请少选一点分段翻译");
                        return;
                    }
                    doTranslateSelection(sel, gen);
                });
    }

    /** 页面里点了「译」悬浮按钮：校验选中的文字后直接翻译并弹窗 */
    private void onSelectionBubble(JSONObject o) {
        String text = o.optString("text", "").trim();
        if (text.isEmpty()) {
            return;
        }
        if (text.length() > MAX_SELECTION_CHARS) {
            toast("选中的文字太长了（最多 " + MAX_SELECTION_CHARS + " 字），请少选一点分段翻译");
            return;
        }
        if (!installed || !pageEligible) {
            return;
        }
        doTranslateSelection(text, pageGeneration);
    }

    private void doTranslateSelection(final String original, final int gen) {
        final TranslateStore.Config cfg = store.snapshot();
        if (!cfg.isComplete()) {
            toast("还没有配置 AI 翻译，请先在「设置 → AI 翻译设置」里填写");
            return;
        }
        toast("正在翻译选中的文字…");
        List<String> texts = new ArrayList<>();
        texts.add(original);
        AiTranslator.translate(cfg, texts, new AiTranslator.Callback() {
            @Override
            public void onSuccess(List<String> translations) {
                if (gen != pageGeneration || isDead()) {
                    return;
                }
                String tr = translations == null || translations.isEmpty() ? "" : translations.get(0);
                eval("window.__qcTranslate&&window.__qcTranslate.hideSelectionButton();");
                showResultDialog(original, tr, cfg);
            }

            @Override
            public void onError(String message) {
                if (isDead()) {
                    return;
                }
                QCDialog.alert(activity, "翻译失败", message, "知道了", null);
            }
        });
    }

    // ============================================================
    //  页面 → App 消息处理
    // ============================================================

    private void handleMessage(WebView view, WebMessageCompat message,
                               Uri sourceOrigin, boolean isMainFrame) {
        try {
            if (!installed || view == null || message == null) {
                return;
            }
            if (message.getType() != WebMessageCompat.TYPE_STRING) {
                return;
            }
            // 只认顶层主框架
            if (!isMainFrame) {
                return;
            }
            // 来源校验：消息来源 origin 必须和 WebView 当前顶层网址的 origin 完全一致
            String srcOrigin = UrlSafety.originOf(sourceOrigin);
            String topOrigin = UrlSafety.originOf(view.getUrl());
            if (srcOrigin == null || topOrigin == null || !srcOrigin.equals(topOrigin)) {
                return;
            }
            String scheme = sourceOrigin.getScheme() == null
                    ? "" : sourceOrigin.getScheme().toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                return;
            }
            String host = sourceOrigin.getHost() == null
                    ? "" : sourceOrigin.getHost().toLowerCase(Locale.ROOT);
            if (host.isEmpty()) {
                return;
            }
            String data = message.getData();
            if (data == null || data.isEmpty() || data.length() > 250_000) {
                return;
            }
            JSONObject o = new JSONObject(data);
            String type = o.optString("type", "");
            if ("req".equals(type)) {
                onTranslateRequest(o);
            } else if ("state".equals(type)) {
                onStateMessage(o);
            } else if ("sel".equals(type)) {
                // 划词翻译：用户选中文字后点了页面上弹出的「译」小按钮
                onSelectionBubble(o);
            }
        } catch (Throwable ignored) {
            // 格式不对或页面已经切走：忽略
        }
    }

    private void onTranslateRequest(JSONObject o) {
        final int id = o.optInt("id", -1);
        if (id <= 0) {
            return;
        }
        final int gen = pageGeneration;
        final JSONArray arr = o.optJSONArray("texts");
        if (arr == null || arr.length() < 1 || arr.length() > MAX_ITEMS_PER_REQ) {
            failRequest(id, "待翻译的段落数量不符合要求");
            return;
        }
        final List<String> texts = new ArrayList<>();
        int total = 0;
        for (int i = 0; i < arr.length(); i++) {
            Object v = arr.opt(i);
            if (!(v instanceof String)) {
                failRequest(id, "待翻译内容格式不对");
                return;
            }
            String t = (String) v;
            if (t.isEmpty() || t.length() > 8000) {
                failRequest(id, "待翻译内容过长或为空");
                return;
            }
            total += t.length();
            texts.add(t);
        }
        if (total > MAX_CHARS_PER_REQ) {
            failRequest(id, "待翻译内容太长，请分段翻译");
            return;
        }
        final TranslateStore.Config cfg = store.snapshot();
        if (!cfg.isComplete()) {
            failRequest(id, "还没有配置 AI 翻译，请到「设置 → AI 翻译设置」填写接口地址和模型名称");
            return;
        }
        if (TranslateConfig.resolveEndpoint(cfg.endpoint).isEmpty()) {
            failRequest(id, "接口地址格式不对，请检查「设置 → AI 翻译设置」");
            return;
        }
        AiTranslator.translate(cfg, texts, new AiTranslator.Callback() {
            @Override
            public void onSuccess(List<String> translations) {
                if (gen != pageGeneration || isDead()) {
                    return;
                }
                applyTranslations(id, translations);
            }

            @Override
            public void onError(String message) {
                if (gen != pageGeneration || isDead()) {
                    return;
                }
                failRequest(id, message);
            }
        });
    }

    private void applyTranslations(int id, List<String> translations) {
        try {
            JSONArray arr = new JSONArray();
            if (translations != null) {
                for (String s : translations) {
                    arr.put(s == null ? "" : s);
                }
            }
            eval("window.__qcTranslate&&window.__qcTranslate.apply(" + id + "," + arr + ");");
        } catch (Throwable ignored) {
            failRequest(id, "翻译结果发送失败");
        }
    }

    private void failRequest(int id, String msg) {
        try {
            String m = msg == null ? "翻译失败" : msg;
            eval("window.__qcTranslate&&window.__qcTranslate.fail(" + id + ","
                    + JSONObject.quote(m) + ");");
        } catch (Throwable ignored) {
        }
    }

    private void onStateMessage(JSONObject o) {
        final String phase = o.optString("phase", "");
        if ("start".equals(phase)) {
            toast("正在翻译当前页面…");
        } else if ("done".equals(phase)) {
            int n = o.optInt("count", 0);
            if (n > 0) {
                toast("翻译完成，共翻译 " + n + " 段");
            }
        } else if ("none".equals(phase)) {
            toast("没有需要翻译的文字（页面可能已经是目标语言）");
        } else if ("error".equals(phase)) {
            String msg = o.optString("msg", "");
            toast(msg.isEmpty() ? "翻译失败，请稍后再试" : "翻译失败：" + msg);
        } else if ("info".equals(phase)) {
            String msg = o.optString("msg", "");
            if (!msg.isEmpty()) {
                toast(msg);
            }
        }
    }

    // ============================================================
    //  翻译结果弹窗
    // ============================================================

    private void showResultDialog(String original, String translation, TranslateStore.Config cfg) {
        try {
            final Dialog dialog = new Dialog(activity);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            View root = LayoutInflater.from(activity).inflate(R.layout.dialog_translate_result, null);
            dialog.setContentView(root);

            ((TextView) root.findViewById(R.id.tv_tr_meta)).setText(
                    cfg.sourceLabel() + " → " + cfg.targetLabel()
                            + (cfg.model.isEmpty() ? "" : " · " + cfg.model));
            ((TextView) root.findViewById(R.id.tv_tr_original)).setText(original);
            ((TextView) root.findViewById(R.id.tv_tr_target_label)).setText("译文（" + cfg.targetLabel() + "）");
            ((TextView) root.findViewById(R.id.tv_tr_translation)).setText(translation);

            root.findViewById(R.id.btn_tr_close).setOnClickListener(v -> dialog.dismiss());
            root.findViewById(R.id.btn_tr_copy).setOnClickListener(v -> {
                copyToClipboard("译文", translation);
                dialog.dismiss();
            });

            dialog.show();
            Window w = dialog.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                int width = (int) (activity.getResources().getDisplayMetrics().widthPixels * 0.88f);
                w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
                w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            }
        } catch (Throwable t) {
            QCDialog.alert(activity, "翻译结果", translation, "知道了", null);
        }
    }

    private void copyToClipboard(String label, String text) {
        try {
            ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(label, text == null ? "" : text));
                toast("已复制译文");
            }
        } catch (Throwable ignored) {
        }
    }

    // ============================================================
    //  杂项
    // ============================================================

    private String injectScript() {
        return loadJs();
    }

    private String loadJs() {
        String cached = sJsCode;
        if (cached != null) {
            return cached;
        }
        try {
            Context app = activity.getApplicationContext();
            try (InputStream in = app.getAssets().open(ASSET_JS)) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) {
                    bos.write(buf, 0, n);
                }
                String s = new String(bos.toByteArray(), StandardCharsets.UTF_8);
                sJsCode = s;
                return s;
            }
        } catch (Throwable t) {
            return "";
        }
    }

    private void eval(String js) {
        if (web == null || js == null || js.isEmpty()) {
            return;
        }
        try {
            web.evaluateJavascript(js, null);
        } catch (Throwable ignored) {
        }
    }

    /** evaluateJavascript 返回的是 JSON 编码的值：把 "\"abc\"" 解回 abc */
    private static String decodeJsString(String value) {
        if (value == null) {
            return "";
        }
        String v = value.trim();
        if (v.isEmpty() || "null".equals(v)) {
            return "";
        }
        try {
            Object o = new JSONTokener(v).nextValue();
            return o instanceof String ? (String) o : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private void toast(String msg) {
        if (msg == null || msg.isEmpty() || activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        main.post(() -> {
            if (!isDead()) {
                Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private boolean isDead() {
        return activity == null || activity.isFinishing() || activity.isDestroyed() || web == null;
    }

    /** 页面销毁时调用：移除消息监听、清掉未执行的回调 */
    public void detach() {
        main.removeCallbacksAndMessages(null);
        if (installed) {
            try {
                WebViewCompat.removeWebMessageListener(web, BRIDGE_NAME);
            } catch (Throwable ignored) {
            }
        }
        installed = false;
        pageEligible = false;
        appliedRunning = false;
    }
}
