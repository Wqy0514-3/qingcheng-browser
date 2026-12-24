package com.qingcheng.browser;

import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.webkit.WebViewAssetLoader;

import org.json.JSONArray;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 文件查看页。
 *
 * 专门用来打开本地文件：图片、PDF、Word、Excel、文本、安装包等。
 * 从微信、QQ 之类的地方选「用青橙浏览器打开」就会进到这里。
 *
 * 为什么要单独一个页面？
 *   因为浏览页（BrowserActivity）要能"申请成为默认浏览器"，
 *   而安卓 12 开始系统会检查浏览页的 intent-filter，
 *   上面只允许有网页（http/https）相关的声明。
 *   所以处理文件的活儿挪到这个独立页面，两者互不影响。
 *
 * 本页顶部的三个按钮：
 *   「编辑」：文本类文件（txt、md、json 等）可以在青橙里直接改内容；
 *   「保存」：图片存进手机相册，其它文件存进"下载"目录；
 *   「其他」：把这个文件转交给手机上已安装的对应 App（如 WPS）打开。
 */
public class FileActivity extends AppCompatActivity {

    /** 这个文件是从网页「预览」进来的（不是本地文件）——保存按钮改叫「下载」 */
    public static final String EXTRA_PREVIEW = "qc_preview";
    /** 网页那边给的文件名（file:// 地址问不出中文名，直接传过来最准） */
    public static final String EXTRA_DISPLAY_NAME = "qc_display_name";

    private WebView webView;
    private WebViewAssetLoader assetLoader;   // 本地可信资源：虚拟 HTTPS 来源（v1.1.0）
    private DeskMouse deskMouse;   // 电脑版 HTML 的触控板鼠标（手机版不接管触摸）
    private ProgressBar progress;
    private TextView tvFileName;
    private View btnSave;   // 保存图标
    private View btnEdit;   // 编辑图标（仅文本类显示）

    private Uri fileUri;      // 要打开的文件地址
    private String fileMime;  // 文件类型
    private String fileName;  // 文件名

    private File sourceFile;    // 复制到缓存里的文件副本（保存、编辑都靠它）
    private boolean isImageFile;  // 是不是图片（决定保存去相册还是下载目录）
    private boolean isText;       // 是不是文本类（决定显示不显示"编辑"按钮）
    private boolean editMode;     // 是不是正在编辑中
    private boolean fromPreview;  // 是不是从网页「预览」进来的（这时「保存」= 「下载」）
    private String lastContent;   // 文本类文件的内容（编辑时要回填到编辑器里）
    private Runnable pendingAfterPermission;  // 安卓9以下申请写权限成功后要接着做的事

    // HTML 网页文件专用
    private boolean isHtmlFile;   // 是不是 HTML 网页文件（决定显示"手机/电脑模式"切换按钮）
    private String htmlBaseUrl;   // HTML 所在目录（渲染时页面里的图片、样式等相对路径要用）
    private boolean desktopMode;  // HTML 查看模式：false = 手机版，true = 电脑版
    private boolean pendingRender; // 切模式后等转屏完成再渲染（转屏期间加载比例会算错）
    private int renderSeq = 0;    // 渲染计数：让每次加载的内容字节都不同，WebView 才会真正重绘

    // Word 文档（docx）专用：渲染脚本要从这里拿到文件字节
    private File docxFile;        // 当前要渲染的 docx 文件
    private DocxBridge docxBridge; // 给 docx_view.html 提供文件字节的 JS 桥

    // 电脑版查看时伪装的浏览器标识：Windows + 桌面版 Chrome
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    /**
     * 给 docx 渲染页（assets/docx_view.html）提供文件内容的 JS 桥。
     *
     * 页面加载后调用 QCDoc.readBase64() 拿到文件字节（base64），
     * 交给 mammoth.js 解析成网页。整个流程都在本地完成，不联网。
     */
    private class DocxBridge {
        @android.webkit.JavascriptInterface
        public String readBase64() {
            File f = docxFile;
            if (f == null || !f.exists()) {
                return "";
            }
            // v1.2.0：超过 DOCX 大小上限直接拒绝读取；并在读取循环里再次限长，异常时也保证关流
            if (!FileOpener.isDocxPreviewable(f)) {
                return "";
            }
            FileInputStream in = null;
            try {
                in = new FileInputStream(f);
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                long total = 0;
                int len;
                while ((len = in.read(buffer)) > 0) {
                    total += len;
                    if (total > FileOpener.MAX_DOCX_BYTES) {
                        return "";
                    }
                    bos.write(buffer, 0, len);
                }
                return android.util.Base64.encodeToString(
                        bos.toByteArray(), android.util.Base64.NO_WRAP);
            } catch (Exception e) {
                return "";
            } finally {
                if (in != null) {
                    try {
                        in.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_file);

        webView = findViewById(R.id.file_webview);
        // 电脑版初始缩放要用 WebView 的真实宽度，onCreate 时它还没布局。
        // 量出宽度（或宽度变化）时立刻把比例定下来，页面一出来就是完整的一屏。
        webView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (desktopMode && r - l > 0) {
                DesktopFit.applyInitialScale(webView);
            }
        });
        progress = findViewById(R.id.file_progress);
        tvFileName = findViewById(R.id.tv_file_name);
        btnSave = findViewById(R.id.btn_file_save);
        btnEdit = findViewById(R.id.btn_file_edit);

        // 顶部工具条避开刘海
        View root = findViewById(R.id.file_root);
        View header = findViewById(R.id.file_header);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, windowInsets) -> {
            Insets safe = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout());
            ViewGroup.LayoutParams lp = header.getLayoutParams();
            lp.height = Rows.dp(this, 48) + safe.top;
            header.setLayoutParams(lp);
            header.setPadding(header.getPaddingLeft(), safe.top,
                    header.getPaddingRight(), header.getPaddingBottom());
            return windowInsets;
        });

        // 浅色背景配深色状态栏图标
        Window w = getWindow();
        w.setStatusBarColor(ContextCompat.getColor(this, R.color.bg));
        WindowInsetsControllerCompat c = WindowCompat.getInsetsController(w, w.getDecorView());
        c.setAppearanceLightStatusBars(true);

        findViewById(R.id.btn_file_back).setOnClickListener(v -> finish());
        findViewById(R.id.btn_file_other).setOnClickListener(v -> openWithOtherApp());
        findViewById(R.id.btn_file_share).setOnClickListener(v -> shareCurrentFile());
        // 「手机/电脑模式」切换（仅 HTML 文件显示）
        findViewById(R.id.btn_file_viewmode).setOnClickListener(v -> toggleViewMode());

        // 「保存」：图片进相册，其它文件进下载目录
        btnSave.setOnClickListener(v -> saveFile());
        // 「编辑」：点一下进入编辑，再点一下完成编辑
        btnEdit.setOnClickListener(v -> {
            if (editMode) {
                finishEdit();
            } else {
                enterEditMode();
            }
        });

        setupWebView();

        // 电脑版 HTML 的「触控板鼠标」：和网址浏览页同一套（DeskMouse）。
        // 只有电脑版接管触摸，手机版整层隐藏，手指操作和以前完全一样。
        deskMouse = DeskMouse.attach(this,
                (android.widget.FrameLayout) findViewById(R.id.file_content), webView,
                new DeskMouse.Host() {
                    @Override
                    public void deskOpenUrl(String url) {
                        // 本地页面里的链接：在青橙的浏览页里打开
                        try {
                            startActivity(new Intent(FileActivity.this, BrowserActivity.class)
                                    .putExtra(BrowserActivity.EXTRA_URL, url));
                        } catch (Exception ignored) {
                        }
                    }

                    @Override
                    public void deskSaveImage(String src) {
                        Toast.makeText(FileActivity.this,
                                "保存图片请点右上角「保存」，或到浏览页里保存",
                                Toast.LENGTH_SHORT).show();
                    }

                    @Override
                    public void deskToast(String msg) {
                        Toast.makeText(FileActivity.this, msg, Toast.LENGTH_SHORT).show();
                    }
                });
        deskMouse.setEnabled(desktopMode);

        // 取文件信息
        fileUri = getIntent().getData();
        fileMime = getIntent().getType();
        if (fileUri == null) {
            Toast.makeText(this, "没有指定文件", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        // v1.1.0 安全整改：外部 App / 外部 Intent 传进来的地址先做白名单校验，
        // 只接受系统授权的内容地址（content://）或 App 自己缓存目录里的文件（file://），
        // 不允许借文件查看页读取任意本地敏感文件。
        if (!isAcceptableFileUri(fileUri)) {
            Toast.makeText(this, "不支持的文件地址", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        // 从网页预览进来的：文件名用网页给的（file:// 地址问不出中文名），
        // 「保存」按钮变成「下载」（点它才真的存进下载管理）
        fromPreview = getIntent().getBooleanExtra(EXTRA_PREVIEW, false);
        String givenName = getIntent().getStringExtra(EXTRA_DISPLAY_NAME);
        fileName = (givenName != null && !givenName.trim().isEmpty())
                ? givenName.trim()
                : queryDisplayName(fileUri);
        if (fileName == null || fileName.isEmpty()) {
            fileName = "文件";
        }
        tvFileName.setText(fileName);
        if (fromPreview) {
            applyPreviewStyle();
        }

        openFile();
    }

    /**
     * 预览模式的界面：右上角的「保存」改成「下载」。
     *
     * 用户反馈的原话是"要点击下载时才下载"，所以这里必须是明确的「下载」，
     * 而不是含糊的「保存」——点它才把文件存进下载管理。
     */
    private void applyPreviewStyle() {
        if (btnSave instanceof android.widget.ImageView) {
            ((android.widget.ImageView) btnSave).setImageResource(R.drawable.ic_download);
        }
        btnSave.setContentDescription("下载到下载目录");
        Toast.makeText(this, "预览模式：要保存请点右上角「下载」", Toast.LENGTH_SHORT).show();
    }

    /**
     * 页面关掉时恢复系统界面：屏幕方向交还给系统、通知栏显示回来。
     * 电脑版查看是锁横屏 + 藏通知栏的，不能把这个状态带回首页。
     */
    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (deskMouse != null) {
            deskMouse.detach();
            deskMouse = null;
        }
        // 以前这里没有销毁 WebView：每看一个文件就留下一个内核页面，
        // 浏览十几个 PDF / 图片之后内存会上到几百 MB，再打开网页就容易白屏。
        // 现在和浏览页一样，先摘离窗口再销毁。
        if (webView != null) {
            try {
                DesktopFit.cancelPending(webView);
                // 去掉 docx 桥，防止残留的 JS 接口被后续页面利用
                try {
                    webView.removeJavascriptInterface("QCDoc");
                } catch (Throwable ignored) {
                }
                docxBridge = null;
                assetLoader = null;
                ViewGroup parent = (ViewGroup) webView.getParent();
                if (parent != null) {
                    parent.removeView(webView);
                }
                webView.stopLoading();
                webView.loadUrl("about:blank");
                webView.setWebViewClient(null);
                webView.destroy();
            } catch (Throwable ignored) {
            }
            webView = null;
        }
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        try {
            WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
                    .show(WindowInsetsCompat.Type.statusBars());
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (webView != null) {
            webView.onPause();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
        }
    }

    /** 配置 WebView：本地内容统一通过虚拟 HTTPS 来源加载，不再开放 file:// / content:// 访问 */
    private void setupWebView() {
        assetLoader = LocalAssetServer.build(this);
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);       // 文本编辑、HTML 预览要用到脚本；页面已隔离在虚拟来源里
        // v1.1.0 安全整改：
        //   - 去掉 setAllowFileAccessFromFileURLs / setAllowUniversalAccessFromFileURLs；
        //   - 连 file:// 和 content:// 访问本身都关掉：页面只认 https://appassets.androidplatform.net；
        //   - 导入的恶意 HTML 读不到任何本地文件，只能用 WebResourceResponse 拿白名单目录里的资源。
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                s.setSafeBrowsingEnabled(true);
            } catch (Throwable ignored) {
                // 个别定制内核没有这个方法，忽略即可
            }
        }
        // 双指缩放：supportZoom 不显式打开（默认是 false），
        // 后面的 zoomControls 设了也不会生效——之前"电脑版不能缩放"就是缺这一行
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);

        // 电脑版的整页缩放要等页面加载完、知道真实宽度了才能算，
        // 所以挂一个最简的客户端，只在加载完成时做一次适配
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                // 虚拟 HTTPS 来源的请求由 WebViewAssetLoader 从白名单目录读文件返回；
                // 其它地址返回 null，交给内核按正常网络请求处理
                try {
                    WebResourceResponse local = assetLoader == null
                            ? null : assetLoader.shouldInterceptRequest(request.getUrl());
                    if (local != null) {
                        return local;
                    }
                } catch (Throwable ignored) {
                }
                return null;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String scheme = UrlSafety.schemeOf(uri.toString());
                // 自己的虚拟资源（HTML 里的相对链接等）：留在当前页加载
                if (LocalAssetServer.HOST.equalsIgnoreCase(uri.getHost())) {
                    return false;
                }
                // 本地文件里的外部链接：交给浏览页打开（普通网页界面），
                // 文件预览不充当浏览器，也不允许从预览页跳去本地文件 / content / intent
                if ("http".equals(scheme) || "https".equals(scheme)) {
                    try {
                        startActivity(new Intent(FileActivity.this, BrowserActivity.class)
                                .putExtra(BrowserActivity.EXTRA_URL, uri.toString()));
                    } catch (Exception ignored) {
                    }
                    return true;
                }
                // 页面内部脚本用到的小协议不拦（不影响正常 HTML）
                if ("about".equals(scheme) || "javascript".equals(scheme)
                        || "blob".equals(scheme)) {
                    return false;
                }
                // file:// / content:// / data:// / intent:// 等一律拦截
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                // v1.2.0：进入新页面，上一页的延迟适配任务全部作废
                DesktopFit.beginPage(view);
                // 电脑版：按此刻的实测宽度把初始缩放定下来，页面第一帧就是完整的
                if (desktopMode) {
                    DesktopFit.applyInitialScale(view);
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (desktopMode) {
                    DesktopFit.fitWithRetry(view);
                    if (deskMouse != null) {
                        deskMouse.onPageFinished();
                    }
                }
            }
        });
    }

    /**
     * 外部传进来的文件地址是否允许打开（v1.1.0 安全整改）。
     *
     *   content:// —— 系统 / 其它 App 通过 Intent 临时授权的文件，允许；
     *   file://    —— 只允许 App 自己缓存目录里的文件（内部预览、缓存副本）。
     *                 其它路径（/sdcard、/data/data/... 等）一律拒绝，
     *                 防止外部应用借青橙的阅读能力偷读本地敏感文件；
     *   其它协议   —— 一律拒绝。
     */
    private boolean isAcceptableFileUri(Uri uri) {
        if (uri == null) {
            return false;
        }
        String scheme = UrlSafety.schemeOf(uri.toString());
        if ("content".equals(scheme)) {
            return true;
        }
        if (!"file".equals(scheme)) {
            return false;
        }
        String path = uri.getPath();
        if (path == null || path.isEmpty()) {
            return false;
        }
        try {
            String cache = getCacheDir().getCanonicalPath();
            String prefix = cache.endsWith(File.separator) ? cache : cache + File.separator;
            String p = new File(path).getCanonicalPath();
            return p.startsWith(prefix);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 把导入的 HTML 复制到隔离目录 cache/qc_html（每次先清空，只留当前这一份）。
     * 之后页面只通过虚拟 HTTPS 来源 /html/ 访问它；它和 cache 里其它文件互不可见。
     *
     * @return 复制成功返回 true；失败返回 false（调用方降级为纯文本显示）
     */
    private boolean prepareHtmlPreview(File copy) {
        if (copy == null || !copy.isFile()) {
            return false;
        }
        FileInputStream in = null;
        FileOutputStream out = null;
        try {
            File dir = LocalAssetServer.htmlDir(this);
            LocalAssetServer.clearDir(dir);
            File target = new File(dir, copy.getName());
            if (!target.getCanonicalPath().startsWith(dir.getCanonicalPath() + File.separator)) {
                return false;
            }
            in = new FileInputStream(copy);
            out = new FileOutputStream(target);
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.flush();
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Exception ignored) {
            }
            try {
                if (out != null) out.close();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * 横竖屏切换：重新按新宽度适配一次。
     *
     * 电脑版是锁横屏的，这里主要处理切模式那一下（竖屏 ↔ 横屏）的时机差，
     * 以及用户在电脑版里手动转屏的情况。
     */
    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        View root = findViewById(R.id.file_root);
        if (root != null) {
            ViewCompat.requestApplyInsets(root);
        }
        // 切模式时等转屏完成后才渲染（这时宽度才是新方向的宽度）
        if (pendingRender) {
            pendingRender = false;
            webView.post(() -> {
                if (!editMode) {
                    renderHtmlPage();
                }
            });
        }
        if (desktopMode && webView != null) {
            final WebView w = webView;
            w.postDelayed(() -> {
                // v1.2.0：窗口已销毁就不再对旧 WebView 做适配
                if (webView != w) {
                    return;
                }
                // 转屏后宽度变了，初始缩放按新宽度重设
                DesktopFit.applyInitialScale(w);
                DesktopFit.fitWithRetry(w);
            }, 150);
        }
    }

    /** 向系统问这个文件叫什么名字 */
    private String queryDisplayName(Uri uri) {
        try {
            android.database.Cursor cursor = getContentResolver()
                    .query(uri, null, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(
                        android.provider.OpenableColumns.DISPLAY_NAME);
                if (index >= 0) {
                    String name = cursor.getString(index);
                    cursor.close();
                    return name;
                }
                cursor.close();
            }
        } catch (Exception ignored) {
            // 问不到就用默认名字
        }
        return uri.getLastPathSegment();
    }

    /**
     * 打开这个文件。
     * 文件可能比较大（PDF、Office 文档），所以放到后台线程处理。
     *
     * 各种格式的打开顺序：
     *   APK → 直接进入系统安装流程；
     *   图片 → WebView 显示；
     *   PDF → 逐页渲染成图片显示；
     *   新版 Word/Excel/PPT（docx 等）→ 提取文字显示；
     *   老版 Word/PPT（doc/ppt）→ 从二进制里抓文字显示；
     *   老版 Excel（xls）→ 抓文字，抓不到就转交别的 App；
     *   RTF → 剥掉控制字显示纯文字；
     *   EPUB / OpenDocument → 提取文字显示；
     *   纯文本 → 读出来显示（可以编辑）；
     *   其它（zip、音视频等）→ 转交给能打开它的 App。
     */
    private void openFile() {
        progress.setVisibility(View.VISIBLE);

        final Uri uri = fileUri;
        final String mime = fileMime;
        final String name = fileName;

        new Thread(() -> {
            // 先判断是不是安装包（微信发来的 .apk.1 也要认出来）
            boolean isApk = FileOpener.isApk(mime, FileOpener.extensionOf(name), name);
            // 微信把安装包改名成 xxx.apk.1，这里先还原成 xxx.apk
            final String targetName = isApk ? FileOpener.toApkFileName(name) : name;

            // 先把文件复制到自己能读的地方
            final File copy = FileOpener.copyToCache(this, uri, targetName);
            String ext = FileOpener.extensionOf(targetName);

            // 复制成功就记下来（保存、分享功能都要用），并亮出保存、分享按钮
            if (copy != null) {
                runOnUiThread(() -> {
                    sourceFile = copy;
                    btnSave.setVisibility(View.VISIBLE);
                    findViewById(R.id.btn_file_share).setVisibility(View.VISIBLE);
                });
            }

            // APK 安装包：网页显示不了，直接进入系统安装流程
            if (isApk) {
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    if (copy == null) {
                        QCDialog.alert(this, "安装失败", "读取安装包失败，文件可能已失效。",
                                "知道了", null);
                    } else {
                        installApkFile(copy);
                    }
                });
                return;
            }

            // mp3 / mp4 等音视频：直接用内置播放页播（v1.0.17 新增）
            if (copy != null && FileOpener.isPlayableMedia(mime, ext)) {
                final File mediaFile = copy;
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    MediaActivity.start(this, Uri.fromFile(mediaFile), mime, targetName);
                });
                return;
            }

            // 图片：WebView 可以直接显示，保存时进相册
            if (FileOpener.isImage(mime, ext) && copy != null) {
                // v1.2.0：超大图片先在后台线程缩到安全尺寸，避免 WebView 解码几千万像素的图把渲染进程撑爆
                final File img = FileOpener.prepareImageForView(copy);
                // v1.1.0：图片副本通过虚拟 HTTPS 来源（/files/）加载，不再用 file:// 地址
                final String imgUrl = LocalAssetServer.urlFor(LocalAssetServer.PATH_FILES,
                        LocalAssetServer.filesDir(this), img);
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    if (imgUrl == null) {
                        openWithOtherApp();
                        return;
                    }
                    isImageFile = true;
                    // v1.2.0：改用极简查看页显示图片（黑底居中、按屏宽适配）。
                    // 直接把图片地址当文档 loadUrl 时，部分内核会把宽图排到屏幕外，只剩一片黑。
                    FileOpener.showHtml(webView, FileOpener.imageToHtml(imgUrl),
                            LocalAssetServer.HTML_BASE_URL);
                });
                return;
            }

            // PDF：逐页渲染成图片再显示
            if (FileOpener.isPdf(mime, ext) && copy != null) {
                final File pdf = copy;
                String html = FileOpener.renderPdfToHtml(pdf, getCacheDir());
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    if (html != null) {
                        FileOpener.showHtml(webView, html,
                                LocalAssetServer.HTML_BASE_URL);
                    } else {
                        // 渲染不了（损坏、超过页数/像素上限）就交给别的 App（比如系统自带的 PDF 阅读器）
                        openOtherWithHint();
                    }
                });
                return;
            }

            // 新版 Word（docx）：用 mammoth.js 开源库转成网页，标题/加粗/表格/图片都保留
            if (FileOpener.isDocx(mime, ext) && copy != null) {
                final File docx = copy;
                // v1.2.0：DOCX 超过 50MB 不交给 WebView 渲染（整份 base64 进 JS 会直接 OOM）
                if (!FileOpener.isDocxPreviewable(docx)) {
                    runOnUiThread(() -> {
                        progress.setVisibility(View.GONE);
                        openOtherWithHint();
                    });
                    return;
                }
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    renderDocxWithMammoth(docx);
                });
                return;
            }

            // 新版 Excel / PPT（xlsx / pptx）：把里面的文字提取出来显示
            if (FileOpener.isOfficeXml(mime, ext) && copy != null) {
                final String text = FileOpener.extractOfficeText(copy);
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    if (text != null) {
                        FileOpener.showHtml(webView, FileOpener.textToHtml(text),
                                LocalAssetServer.HTML_BASE_URL);
                    } else {
                        // 提取不出来（文件损坏或超出解析安全阈值）就交给别的 App
                        openOtherWithHint();
                    }
                });
                return;
            }

            // 老版 Word（doc）：v1.0.18 起不内置解析——POI 库体积大、兼容性不稳，
            // 已按用户要求移除。这里明确提示，并给一键"用其它应用打开"（WPS 等）
            if (FileOpener.isDoc(mime, ext)) {
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    QCDialog.confirm(this, "暂不支持查看 doc 格式",
                            "doc 是老版 Word 格式，青橙暂不支持直接查看。\n"
                                    + "可以用手机上已安装的 WPS 等应用打开这个文件。",
                            "用其它应用打开", "取消", this::openWithOtherApp, null);
                });
                return;
            }

            // 老版 Excel / PPT（xls / ppt）：从二进制文件里抓文字
            if (FileOpener.isLegacyOffice(mime, ext) && copy != null) {
                final String text = FileOpener.extractLegacyOfficeText(copy);
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    if (text != null) {
                        FileOpener.showHtml(webView, FileOpener.textToHtml(text),
                                LocalAssetServer.HTML_BASE_URL);
                    } else {
                        openOtherWithHint();
                    }
                });
                return;
            }

            // RTF 富文本：剥掉控制字显示纯文字
            if (FileOpener.isRtf(mime, ext) && copy != null) {
                final String rtf = FileOpener.readText(copy);
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    if (rtf == null) {
                        openOtherWithHint();
                        return;
                    }
                    String text = FileOpener.extractRtfText(rtf);
                    if (text != null) {
                        FileOpener.showHtml(webView, FileOpener.textToHtml(text),
                                LocalAssetServer.HTML_BASE_URL);
                    } else {
                        openOtherWithHint();
                    }
                });
                return;
            }

            // EPUB 电子书：提取正文文字显示
            if (FileOpener.isEpub(mime, ext) && copy != null) {
                final String text = FileOpener.extractEpubText(copy);
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    if (text != null) {
                        FileOpener.showHtml(webView, FileOpener.textToHtml(text),
                                LocalAssetServer.HTML_BASE_URL);
                    } else {
                        openOtherWithHint();
                    }
                });
                return;
            }

            // OpenDocument 文档（odt / ods / odp）：提取文字显示
            if (FileOpener.isOdf(mime, ext) && copy != null) {
                final String text = FileOpener.extractOdfText(copy);
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    if (text != null) {
                        FileOpener.showHtml(webView, FileOpener.textToHtml(text),
                                LocalAssetServer.HTML_BASE_URL);
                    } else {
                        openOtherWithHint();
                    }
                });
                return;
            }

            // 纯文本 / 网页文件：读出来直接显示（这类文件支持在线编辑）
            if (FileOpener.isPlainText(mime, ext) && copy != null) {
                final String content = FileOpener.readText(copy);
                // v1.2.0：HTML 隔离副本的复制与编码放到后台线程（之前在主线程做，大网页会明显卡顿）
                final boolean htmlIsolated = content != null && FileOpener.isHtml(mime, ext)
                        && prepareHtmlPreview(copy);
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    if (content == null) {
                        openOtherWithHint();
                        return;
                    }
                    // 记住内容和"这是文本"标记，编辑功能要用
                    lastContent = content;
                    isText = true;
                    btnEdit.setVisibility(View.VISIBLE);

                    if (FileOpener.isHtml(mime, ext)) {
                        // HTML 文件：原样渲染。
                        // v1.1.0 安全整改：先把这份 HTML 单独复制到隔离目录 cache/qc_html，
                        // 只通过虚拟 HTTPS 来源 /html/ 加载——它读不到其它缓存文件，更读不到本地文件；
                        // 里面的脚本、表单、外链都按不可信网页对待（外链跳转交给浏览页打开）。
                        if (htmlIsolated) {
                            isHtmlFile = true;
                            htmlBaseUrl = LocalAssetServer.HTML_BASE_URL;
                            // HTML 才有"手机/电脑模式"切换
                            findViewById(R.id.btn_file_viewmode).setVisibility(View.VISIBLE);
                            renderHtmlPage();
                        } else {
                            // 隔离副本都放不下：退化成纯文本显示，绝不回退到 file:// 渲染
                            FileOpener.showHtml(webView, FileOpener.textToHtml(content),
                                    LocalAssetServer.HTML_BASE_URL);
                        }
                    } else {
                        FileOpener.showHtml(webView, FileOpener.textToHtml(content),
                                LocalAssetServer.HTML_BASE_URL);
                    }
                });
                return;
            }

            // 其它类型（zip、mp4 等）：交给能打开它的 App
            runOnUiThread(() -> {
                progress.setVisibility(View.GONE);
                openWithOtherApp();
            });
        }).start();
    }

    /** 解析失败或超出安全阈值：先提示用户，再转交其它应用打开（v1.2.0） */
    private void openOtherWithHint() {
        try {
            Toast.makeText(this, FileOpener.MSG_PARSE_LIMIT, Toast.LENGTH_LONG).show();
        } catch (Exception ignored) {
        }
        openWithOtherApp();
    }

    // ============================================================
    //  保存：图片 → 相册；其它 → 下载目录
    // ============================================================

    /** 「保存」按钮：编辑中先收下编辑内容，再决定存哪 */
    private void saveFile() {
        if (sourceFile == null) {
            Toast.makeText(this, "文件还没准备好，稍后再试", Toast.LENGTH_SHORT).show();
            return;
        }
        // 正在编辑：先从编辑器里取出最新内容写回文件。
        // 保存 = 收下修改 + 立刻回到渲染后的页面（改完代码点保存马上就能看到效果）
        if (editMode) {
            webView.evaluateJavascript("getEditorContent()", value -> {
                try {
                    // 编辑器没加载完会拿到 "null"，不能把这几个字符写进文件
                    if (value == null || "null".equals(value)) {
                        Toast.makeText(this, "还没准备好，请稍后再试",
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    // evaluateJavascript 返回的是 JSON 字符串，包了一层引号，这里解开
                    String content = new JSONArray("[" + value + "]").getString(0);
                    // 把编辑后的内容写回缓存副本（统一按 UTF-8 存）
                    FileOutputStream fos = new FileOutputStream(sourceFile);
                    fos.write(content.getBytes("UTF-8"));
                    fos.close();
                    lastContent = content;

                    // 退出编辑模式，回到只读显示
                    editMode = false;
                    ((android.widget.ImageView) btnEdit).setImageResource(R.drawable.ic_edit);
                    btnEdit.setContentDescription("编辑");
                    if (isHtmlFile) {
                        // HTML：按网页重新渲染（保持当前的手机/电脑模式）
                        findViewById(R.id.btn_file_viewmode).setVisibility(View.VISIBLE);
                        renderHtmlPage();
                    } else {
                        FileOpener.showHtml(webView, FileOpener.textToHtml(content),
                                LocalAssetServer.HTML_BASE_URL);
                    }

                    doSave(sourceFile);
                } catch (Exception e) {
                    Toast.makeText(this, "读取编辑内容失败", Toast.LENGTH_SHORT).show();
                }
            });
            return;
        }
        doSave(sourceFile);
    }

    /** 真正执行保存：图片进相册，其它进下载目录 */
    private void doSave(File file) {
        if (isImageFile) {
            saveImageToGallery(file);
        } else {
            saveToDownloads(file);
        }
    }

    /** 图片保存到手机相册 */
    private void saveImageToGallery(File img) {
        // 安卓 10 及以上：走 MediaStore，不用申请任何权限
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
                values.put(MediaStore.Images.Media.MIME_TYPE, guessImageMime(fileName));
                Uri target = getContentResolver().insert(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (target == null) {
                    Toast.makeText(this, "保存失败，请重试", Toast.LENGTH_SHORT).show();
                    return;
                }
                OutputStream os = getContentResolver().openOutputStream(target);
                FileInputStream in = new FileInputStream(img);
                byte[] buffer = new byte[8192];
                int len;
                while ((len = in.read(buffer)) > 0) {
                    os.write(buffer, 0, len);
                }
                in.close();
                os.close();
                Toast.makeText(this, "已保存到相册", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "保存失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
            return;
        }
        // 安卓 9 及以下：直接写公共图片目录，需要"写外部存储"权限
        if (!ensureWritePermission()) {
            pendingAfterPermission = () -> saveImageToGallery(img);
            return;
        }
        try {
            File dir = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_PICTURES), "青橙浏览器");
            if (!dir.exists() && !dir.mkdirs()) {
                Toast.makeText(this, "保存失败，请重试", Toast.LENGTH_SHORT).show();
                return;
            }
            File target = new File(dir, fileName);
            copyFile(img, target);
            // 通知系统相册扫描这个新文件，不然相册里看不到
            MediaScannerConnection.scanFile(this,
                    new String[]{target.getAbsolutePath()}, null, null);
            Toast.makeText(this, "已保存到相册", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "保存失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    /** 其它文件保存到系统"下载"目录 */
    private void saveToDownloads(File file) {
        // 安卓 10 及以上：走 MediaStore，不用申请任何权限
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
                values.put(MediaStore.Downloads.MIME_TYPE, fileMime == null ? "*/*" : fileMime);
                Uri target = getContentResolver().insert(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (target == null) {
                    Toast.makeText(this, "保存失败，请重试", Toast.LENGTH_SHORT).show();
                    return;
                }
                OutputStream os = getContentResolver().openOutputStream(target);
                FileInputStream in = new FileInputStream(file);
                byte[] buffer = new byte[8192];
                int len;
                while ((len = in.read(buffer)) > 0) {
                    os.write(buffer, 0, len);
                }
                in.close();
                os.close();
                // 记到下载管理的存档里（下载管理只认这份记录）
                DownloadStore.addSaved(this, target.toString(), fileName,
                        fileMime == null ? "*/*" : fileMime);
                Toast.makeText(this, "已保存到下载目录", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                // 同名文件可能已经存在导致报错，提示用户
                Toast.makeText(this, "保存失败（可能已有同名文件）", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        // 安卓 9 及以下：直接写公共下载目录，需要"写外部存储"权限
        if (!ensureWritePermission()) {
            pendingAfterPermission = () -> saveToDownloads(file);
            return;
        }
        try {
            File dir = Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS);
            File target = new File(dir, fileName);
            copyFile(file, target);
            DownloadStore.addSaved(this, Uri.fromFile(target).toString(), fileName,
                    fileMime == null ? "*/*" : fileMime);
            Toast.makeText(this, "已保存到下载目录", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "保存失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    /** 把一个文件复制成另一个文件 */
    private void copyFile(File from, File to) throws Exception {
        FileInputStream in = new FileInputStream(from);
        FileOutputStream out = new FileOutputStream(to);
        byte[] buffer = new byte[8192];
        int len;
        while ((len = in.read(buffer)) > 0) {
            out.write(buffer, 0, len);
        }
        in.close();
        out.close();
    }

    /** 按扩展名猜图片的类型（相册保存需要） */
    private String guessImageMime(String name) {
        String ext = FileOpener.extensionOf(name);
        if (ext.equals("png")) return "image/png";
        if (ext.equals("gif")) return "image/gif";
        if (ext.equals("webp")) return "image/webp";
        if (ext.equals("bmp")) return "image/bmp";
        if (ext.equals("svg")) return "image/svg+xml";
        return "image/jpeg";   // 默认按 jpg 处理
    }

    /**
     * 安卓 9 及以下保存文件需要"写外部存储"权限，这里负责检查和申请。
     *
     * @return 已经有权限返回 true；正在向用户申请返回 false（申请通过后会自动继续）
     */
    private boolean ensureWritePermission() {
        if (ContextCompat.checkSelfPermission(this,
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            return true;
        }
        requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
        return false;
    }

    /** 权限申请结果：通过的话就把刚才没做完的保存继续做掉 */
    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 1) {
            if (grantResults.length > 0
                    && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                if (pendingAfterPermission != null) {
                    pendingAfterPermission.run();
                    pendingAfterPermission = null;
                }
            } else {
                Toast.makeText(this, "没有存储权限，无法保存文件", Toast.LENGTH_LONG).show();
            }
        }
    }

    // ============================================================
    //  手机/电脑模式切换（仅 HTML 网页文件）
    // ============================================================

    /** 点一下切换按钮：手机版 ↔ 电脑版，切完重新渲染页面 */
    private void toggleViewMode() {
        desktopMode = !desktopMode;
        applyViewMode();
        // 屏幕方向要变（竖屏↔横屏）就先别渲染：转屏动画期间加载的话，
        // WebView 会按旧方向的宽度算缩放，转完就"页面被放大、右边被裁掉"。
        // 等 onConfigurationChanged 里再渲染，比例才是对的。
        int current = getResources().getConfiguration().orientation;
        int target = desktopMode
                ? Configuration.ORIENTATION_LANDSCAPE
                : Configuration.ORIENTATION_PORTRAIT;
        if (current != target) {
            pendingRender = true;
            // 兜底：万一系统没转（用户锁了方向），到点也得把页面渲染出来
            webView.postDelayed(() -> {
                if (webView == null) {
                    return;
                }
                if (pendingRender) {
                    pendingRender = false;
                    if (!editMode) {
                        renderHtmlPage();
                    }
                }
            }, 900);
        } else if (!editMode) {
            renderHtmlPage();
        }
        Toast.makeText(this,
                desktopMode ? "已切换到电脑版（横屏）" : "已切换到手机版",
                Toast.LENGTH_SHORT).show();
    }

    /**
     * 把 WebView 的浏览器标识、视口和屏幕方向设置成当前模式对应的样子。
     *
     * 逐项对齐网址浏览页（BrowserActivity.applyDisplayMode），两边必须是同一套：
     *   手机版：宽视口 + 按概览缩放（页面自己的 viewport 声明正常生效）+ 竖屏；
     *   电脑版：桌面浏览器标识 + 1280 布局宽度 + WebView 原生整页自适应 + 横屏。
     */
    private void applyViewMode() {
        WebSettings s = webView.getSettings();
        WindowInsetsControllerCompat bars = WindowCompat
                .getInsetsController(getWindow(), getWindow().getDecorView());
        if (desktopMode) {
            s.setUserAgentString(DESKTOP_UA);   // 伪装成电脑上的 Chrome
            // 和真电脑一样的页面比例：内容按 1280 桌面宽度布局（普通电脑窗口的宽度），
            // 再用 View 级初始缩放把它缩到刚好铺满屏幕——加载前就定好，
            // 页面第一帧就是完整的，不会先按 100% 铺出来（"放大、只看到左边一块"）
            s.setUseWideViewPort(true);
            // overview 关掉：和 View 级缩放同开会互相压，且它的比例要等页面解析完
            s.setLoadWithOverviewMode(false);
            DesktopFit.applyInitialScale(webView);
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            // 电脑版横屏全屏显示：藏起通知栏（状态栏），从屏幕顶部下滑可临时呼出
            bars.setSystemBarsBehavior(WindowInsetsControllerCompat
                    .BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            bars.hide(WindowInsetsCompat.Type.statusBars());
            ((android.widget.ImageView) findViewById(R.id.btn_file_viewmode))
                    .setImageResource(R.drawable.ic_phone);   // 图标变成"手机"= 点它切回手机版
            findViewById(R.id.btn_file_viewmode).setContentDescription("切换到手机模式");
        } else {
            s.setUserAgentString(null);         // null = 恢复系统默认（手机版）标识
            s.setUseWideViewPort(true);         // 和网址浏览手机版一样：viewport 声明正常生效
            s.setLoadWithOverviewMode(true);
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            bars.show(WindowInsetsCompat.Type.statusBars());
            ((android.widget.ImageView) findViewById(R.id.btn_file_viewmode))
                    .setImageResource(R.drawable.ic_desktop); // 图标变成"电脑"= 点它切到电脑版
            findViewById(R.id.btn_file_viewmode).setContentDescription("切换到电脑模式");
            // 初始缩放固定 100%（网址浏览页也是这个值）
            webView.setInitialScale(100);
            // 清掉电脑版可能留下的整页缩放
            DesktopFit.reset(webView);
        }
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        // 电脑版才让触控板鼠标接管触摸；编辑源码时整层也必须收起来，
        // 否则手势层挡在文本框上面，光标点不进代码里
        if (deskMouse != null && !editMode) {
            deskMouse.setEnabled(desktopMode);
        }
    }

    /**
     * 用 mammoth.js 开源库渲染 docx 文档。
     *
     * assets/docx_view.html 是青橙自带的渲染页：它通过 QCDoc 桥拿到文件字节，
     * 在页面里用 mammoth 解析成带标题、加粗、表格、图片的网页显示。
     * 整个过程离线完成，不把文档内容发到任何服务器。
     */
    private void renderDocxWithMammoth(File docx) {
        docxFile = docx;
        if (docxBridge == null) {
            docxBridge = new DocxBridge();
            webView.addJavascriptInterface(docxBridge, "QCDoc");
        }
        // 内置渲染页也走虚拟 HTTPS 来源（/assets/），不再用 file:///android_asset/
        webView.loadUrl(LocalAssetServer.ASSET_DOCX_VIEW);
    }

    /** 按当前模式（手机版/电脑版）渲染 HTML 文件内容 */
    private void renderHtmlPage() {
        if (lastContent == null) {
            return;
        }
        applyViewMode();
        // 电脑版：先把源码里的 viewport 改成 1280（本地文件能直接改，第一帧就是电脑排版），
        // 缩放等加载完按 WebView 实测宽度适配——和网址浏览页共用 DesktopFit
        String html = desktopMode
                ? DesktopFit.applyViewportToHtml(lastContent)
                : lastContent;
        loadUnique(html, htmlBaseUrl);
    }

    /**
     * 把一段 HTML 加载进 WebView，并保证"一定真的加载"。
     *
     * loadDataWithBaseURL 有个老毛病：两次给的内容一字不差时，
     * WebView 会认为"页面没变"而不重绘——表现就是改了代码点完成，
     * 页面纹丝不动。这里给每次加载都塞一个递增的隐藏注释，
     * 内容必然字节不同，修改后的代码就一定能刷出来。
     */
    private void loadUnique(String html, String baseUrl) {
        renderSeq++;
        String marked = html + "\n<!--qc_render_" + renderSeq + "-->";
        FileOpener.showHtml(webView, marked, baseUrl);
    }

    // ============================================================
    //  在线编辑：文本类文件可以直接在青橙里改内容
    // ============================================================

    /**
     * 进入编辑模式：把文件内容放进一个大文本框里。
     * 整个编辑器是青橙自己生成的一个网页，安全可控。
     */
    private void enterEditMode() {
        if (!isText || lastContent == null) {
            return;
        }
        editMode = true;
        // 编辑源码：触点要直接落到文本框上，手势层先收起来
        if (deskMouse != null) {
            deskMouse.setEnabled(false);
        }
        ((android.widget.ImageView) btnEdit).setImageResource(R.drawable.ic_check);
        btnEdit.setContentDescription("完成编辑");
        // 编辑的是源码文本框，"手机/电脑模式"切换没意义，先藏起来
        findViewById(R.id.btn_file_viewmode).setVisibility(View.GONE);
        // 生成编辑器网页：一个占满屏幕的文本框
        String html = "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<style>"
                + "html,body{margin:0;padding:0;height:100%;background:#fff;}"
                + "textarea{width:100%;height:100%;border:none;outline:none;"
                + "padding:12px;box-sizing:border-box;font-size:14px;"
                + "line-height:1.6;color:#222;resize:none;}"
                + "</style></head><body>"
                + "<textarea id=\"editor_text\" spellcheck=\"false\">"
                + FileOpener.escapeHtml(lastContent)
                + "</textarea>"
                + "<script>"
                + "function getEditorContent(){"
                + "return document.getElementById('editor_text').value;"
                + "}"
                + "</script></body></html>";
        loadUnique(html, LocalAssetServer.HTML_BASE_URL);
    }

    /** 完成编辑：取出文本框内容写回文件，并询问是否保存到下载目录 */
    private void finishEdit() {
        webView.evaluateJavascript("getEditorContent()", value -> {
            try {
                // 编辑器页面还没加载完时 getEditorContent 不存在，会返回 "null"，
                // 这时不能把字符串 "null" 写进文件（会弄坏文件），提示后留在编辑模式
                if (value == null || "null".equals(value)) {
                    Toast.makeText(this, "还没准备好，请稍后再点完成",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                // evaluateJavascript 返回的是 JSON 字符串，包了一层引号，这里解开
                String content = new JSONArray("[" + value + "]").getString(0);
                // 写回缓存副本（统一按 UTF-8 存）
                FileOutputStream fos = new FileOutputStream(sourceFile);
                fos.write(content.getBytes("UTF-8"));
                fos.close();
                lastContent = content;

                // 退出编辑模式，回到只读显示
                editMode = false;
                ((android.widget.ImageView) btnEdit).setImageResource(R.drawable.ic_edit);
                btnEdit.setContentDescription("编辑");

                if (isHtmlFile) {
                    // HTML：按网页重新渲染（切回之前的手机/电脑模式），
                    // 之前这里错把源码当纯文本显示，导致编辑后"退不回渲染后的网页"
                    findViewById(R.id.btn_file_viewmode).setVisibility(View.VISIBLE);
                    renderHtmlPage();
                } else {
                    loadUnique(FileOpener.textToHtml(content),
                            LocalAssetServer.HTML_BASE_URL);
                }

                // 询问用户：修改后的内容要不要顺手存一份到下载目录
            QCDialog.confirm(this, "保存修改", "再存一份到下载目录？",
                    "保存", "不用", () -> doSave(sourceFile), null);
            } catch (Exception e) {
                Toast.makeText(this, "保存修改失败", Toast.LENGTH_SHORT).show();
            }
        });
    }

    /**
     * 分享当前查看的文件到微信、QQ 等。
     *
     * 优先用已复制到缓存里的副本（文件名可能是还原过的，比如 .apk.1 → .apk），
     * 缓存副本不在了就退回原始地址。
     */
    private void shareCurrentFile() {
        Uri uri;
        if (sourceFile != null && sourceFile.exists()) {
            try {
                uri = FileProvider.getUriForFile(this,
                        getPackageName() + ".fileprovider", sourceFile);
            } catch (Exception e) {
                uri = fileUri;
            }
        } else {
            uri = fileUri;
        }
        if (uri == null) {
            Toast.makeText(this, "文件还没准备好，稍后再试", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean ok = ShareUtils.shareFile(this, uri, fileMime, fileName);
        if (!ok) {
            Toast.makeText(this, "手机上没有可以接收分享的应用", Toast.LENGTH_SHORT).show();
        }
    }

    /** 把这个文件转交给手机上已安装的对应 App 打开 */
    private void openWithOtherApp() {
        if (fileUri == null) {
            return;
        }
        // 安卓 7 起不能把 file:// 地址交给别的应用（会抛 FileUriExposedException），
        // 要先经 FileProvider 换成 content://。网页预览进来的文件就是 file:// 地址。
        Uri target = fileUri;
        if ("file".equals(fileUri.getScheme()) && sourceFile != null && sourceFile.exists()) {
            try {
                target = FileProvider.getUriForFile(this,
                        getPackageName() + ".fileprovider", sourceFile);
            } catch (Exception ignored) {
                // 换不了就还用原地址，交给下面的失败提示
            }
        }
        if (!FileOpener.openExternally(this, target, fileMime)) {
            QCDialog.alert(this, "无法打开", "没有找到能打开这个文件的应用",
                    "知道了", null);
        }
    }

    /**
     * 安装 APK 安装包。
     *
     * 从微信里收到的安装包（可能是 xxx.apk.1 这种改名的），
     * 选"用青橙浏览器打开"后，文件名已经被还原成 .apk，
     * 这里直接交给系统安装器。
     */
    private void installApkFile(File apkFile) {
        // 快速校验一下：APK 本质是 zip 包，文件头必须是 "PK"
        if (!FileOpener.looksLikeZip(apkFile)) {
            QCDialog.alert(this, "无法安装",
                    "这个文件不是有效的安装包（可能已经损坏，或者本来就不是 APK）。",
                    "知道了", null);
            return;
        }

        // 安卓 8.0 起，安装应用需要用户先允许本应用"安装未知来源的应用"
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            QCDialog.confirm(this, "需要授权",
                    "安装应用前，需要允许「青橙浏览器」安装未知来源的应用。",
                    "去开启", "取消", () -> {
                        try {
                            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + getPackageName())));
                        } catch (Exception e) {
                            try {
                                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES));
                            } catch (Exception ignored) {
                                Toast.makeText(this, "请到系统设置里手动开启安装权限",
                                        Toast.LENGTH_LONG).show();
                            }
                        }
                    }, null);
            return;
        }

        // 安卓 7 以后不能把 file:// 地址交给别的应用，
        // 要用 FileProvider 转成 content:// 再共享出去
        Uri apkUri;
        try {
            apkUri = FileProvider.getUriForFile(this,
                    getPackageName() + ".fileprovider", apkFile);
        } catch (Exception e) {
            QCDialog.alert(this, "安装失败", "无法读取安装包文件。", "知道了", null);
            return;
        }

        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(apkUri, "application/vnd.android.package-archive");
        // 授予安装器临时读取权限
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
        } catch (Exception e) {
            QCDialog.alert(this, "安装失败",
                    "无法打开安装界面，可能是安装包已经损坏或不是有效的 APK。",
                    "知道了", null);
        }
    }
}
