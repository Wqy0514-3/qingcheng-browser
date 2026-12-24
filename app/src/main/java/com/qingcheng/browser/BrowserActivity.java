package com.qingcheng.browser;

import android.Manifest;
import android.app.Dialog;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.util.Base64;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONObject;

/**
 * 浏览页面：用系统自带的 WebView 内核显示网页。
 * 这里集中处理了四件事：
 *   1. 网页弹窗（alert / confirm / prompt）改用 App 自己的样式；
 *   2. 网页打不开时显示 App 自己的错误页，不用 WebView 自带那张；
 *   3. 网页里的下载链接交给系统下载器，下完可以一键安装；
 *   4. 可以一键切换「电脑版 / 手机版」网站。
 */
public class BrowserActivity extends AppCompatActivity {

    // 打开页面时传入网址用的键名
    public static final String EXTRA_URL = "url";

    // 电脑版（PC 端）浏览时伪装的浏览器标识：Windows + 桌面版 Chrome
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    // 电脑版按多宽的"电脑窗口"来布局：普通电脑浏览器窗口的逻辑宽度。
    // 具体数值和缩放逻辑都在 DesktopFit 里，网址页和 HTML 页共用同一份。

    private WebView webView;
    private ProgressBar progress;
    private View errorPanel;      // 自定义错误页
    private TextView tvErrorDesc;
    private View floatButton;     // 右下角悬浮的"三个点"按钮
    private View browserContent;  // 网页区域（用来避让底部导航条）
    private View topBar;          // 顶部工具条（后退 / 网址 / 三个点）
    private EditText etUrl;       // 顶部工具条里的网址框，可以直接改
    private boolean urlEditing;   // 用户是不是正在改网址（改的时候不要被自动刷新覆盖）

    // ---------- 网页视频全屏 ----------
    // WebView 播放 HTML5 视频，用户点播放器上的「全屏」按钮时，
    // 内核会把一个全屏视图递给 onShowCustomView，由 App 负责展示；
    // 退出全屏时调 onHideCustomView。这两个回调不实现，点全屏就没反应。
    private View customView;                      // 视频全屏时网页递上来的全屏视图
    private WebChromeClient.CustomViewCallback customViewCallback;
    private boolean videoFullscreen;              // 当前是否处于视频全屏状态

    // ---------- 网页文件上传 ----------
    // 网页里 <input type="file"> 点「选择文件/上传」时，内核回调 onShowFileChooser，
    // 把「选完文件要通知网页」的回调存这里；用户选好（或取消）后调它交回结果。
    private ValueCallback<Uri[]> fileChooserCallback;
    private static final int REQUEST_FILE_CHOOSER = 101;

    // ---------- 网页调用麦克风 / 摄像头（v1.0.43） ----------
    // 网页里 navigator.mediaDevices.getUserMedia() 的授权流程全在 WebCapturePermission 里，
    // 这里只持有它，并在 WebChromeClient.onPermissionRequest 里转发一行。
    private WebCapturePermission capturePermission;

    private Prefs prefs;
    private DeskMouse deskMouse;   // 电脑模式的触控板鼠标（手机模式完全不接管触摸）

    // 电脑版主文档统一由 DesktopHtml 在解析前置入桌面视口和桌面身份。
    // 不能只靠加载后的 JS：头部脚本会先按手机宽度做判断并缓存结果。
    private FormFill formFill;     // 按网站记住账号/密码/手机号
    private DownloadManager downloadManager;
    // 记录「下载任务 ID → 下载参数」，下载完成时靠它判断是不是安装包、要不要重试
    private final Map<Long, PendingJob> pendingDownloads = new HashMap<>();
    // 网页里 <a download="中文名"> 给的文件名（网址 → 文件名），用来纠正"中文名变拼音"的问题
    private final Map<String, String> linkNames = new HashMap<>();
    private BroadcastReceiver downloadReceiver;
    // 接收"电脑版开关变化"的广播
    private BroadcastReceiver modeReceiver;

    // ---------- 下载看门狗 ----------
    // 系统下载器遇到网络波动会进入"暂停-等待重试"状态，重试间隔会越等越久，
    // 有时一卡就是很久，甚至最后直接判失败——这就是"下载经常被暂停"的原因。
    // 看门狗定时检查我们发起的下载，发现"暂停很久且没有任何进展"的任务
    // 就自动撤掉重新开始（最多重开 2 次），把卡死的下载救回来。
    private final Handler watchdogHandler = new Handler(Looper.getMainLooper());
    private boolean watchdogRunning;
    // 每个下载上次检查时已下载的字节数（用来判断有没有进展）
    private final Map<Long, Long> watchdogProgress = new HashMap<>();
    // 已经连续多少次检查没有任何进展
    private final Map<Long, Integer> watchdogStall = new HashMap<>();
    // 检查节奏：每 15 秒查一次，连续 20 次（约 5 分钟）没有进展才认为卡死
    private static final long WATCHDOG_INTERVAL = 15_000L;
    private static final int WATCHDOG_STALL_LIMIT = 20;
    // 最近一次加载的网址，出错重试时要用
    private String lastUrl = "";

    // ---------- 电脑版布局自检的延迟任务（v1.2.0 阶段 2） ----------
    // 以前每次 onPageFinished 都往 WebView 里丢 3 个匿名 Runnable（500/2000/5000ms），
    // 页面切走或窗口销毁时没法取消，旧的还在后台对旧页面跑 JS。
    // 现在统一记下来，切页 / 销毁时逐个 removeCallbacks。
    private final java.util.List<Runnable> desktopCheckTasks = new java.util.ArrayList<>();

    // ---------- 加载看门狗（v1.0.36） ----------
    // 网页有时候会「卡在 30% / 40% 一直转」：服务器握手失败、某个资源永远不返回、
    // 证书有问题被内核静默拒绝……这些情况下 onPageFinished 根本不会来，
    // 进度条就一直停在那里，用户看到的就是一个永远打不开的白屏。
    // 这里自己计时：超过 LOAD_TIMEOUT_MS 还没完成，就把进度条收掉并按情况给提示，
    // 至少让用户知道发生了什么、能点「重新加载」。
    private static final long LOAD_TIMEOUT_MS = 25_000L;
    private final Handler loadHandler = new Handler(Looper.getMainLooper());
    private boolean pageLoading = false;      // 当前是否还在加载主文档
    private int lastProgress = 0;             // 内核最后一次报的进度（0~100）
    private long loadStartedAt = 0L;          // 本次加载开始时间（uptime，不受改时间影响）
    // 进度条上一次真正 setProgress 的值：内核会以很小的间隔连续回调，
    // 每次都重绘会让页面刚出现时掉帧，这里合并一下
    private int shownProgress = -1;
    // 当前实际生效的是不是电脑版（用来和设置里的开关对比）
    private boolean appliedDesktop = false;
    // 是否需要在页面加载完后把缓存模式改回正常
    private boolean needRestoreCache = false;
    // 切换模式时屏幕还要转，先把要加载的地址挂在这里，转完再加载
    private String pendingModeUrl = null;
    // 电脑版首帧门控：页面按电脑宽度排好版之前先不显示（避免"先显示一半、过一会才全"）
    private boolean firstPaintPending = false;
    // 首页是不是已经发起加载了（等 WebView 量出宽度再加载，第一帧比例才准）
    private boolean firstPageStarted = false;
    // 拖动悬浮球时用到的临时变量
    private float floatDownX, floatDownY;      // 手指按下的位置
    private float floatStartX, floatStartY;    // 按钮按下时的位置
    private boolean floatMoved = false;        // 本次操作是不是"拖动"而不是"点击"
    // 手指移动超过这么多像素（实际像素）才算拖动
    private static final int TOUCH_SLOP = 12;
    // 系统安全区（状态栏、刘海、导航条）占用的位置，悬浮球要避开
    private float floatSafeLeft = 0f;
    private float floatSafeTop = 0f;
    private float floatSafeRight = 0f;
    private float floatSafeBottom = 0f;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_browser);

        prefs = new Prefs(this);
        downloadManager = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);

        // 真正的网页容器马上要建起来了，首页那个「预热用」的隐藏 WebView 已经没用了。
        // 及时释放它，避免同时存在两个内核页面（低端机上等于白白多占几十 MB，
        // 系统内存紧张时会把我们这个页面回收掉，表现出来就是「开网页白屏」）。
        WebViewWarmer.release();

        webView = findViewById(R.id.webview);
        // 电脑版的初始缩放依赖 WebView 的真实宽度，而 onCreate 时它还没布局
        // （getWidth() 是 0）。等它量出宽度、或者宽度变化（转屏/安全区变化）时
        // 立刻把比例定下来，页面一加载就是完整的一屏。
        webView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (prefs.isDesktopMode() && r - l > 0) {
                DesktopFit.applyInitialScale(webView);
            }
        });
        progress = findViewById(R.id.progress);
        errorPanel = findViewById(R.id.error_panel);
        tvErrorDesc = findViewById(R.id.tv_error_desc);
        floatButton = findViewById(R.id.btn_float);
        browserContent = findViewById(R.id.browser_content);
        topBar = findViewById(R.id.top_bar);
        etUrl = findViewById(R.id.et_url);

        // 让内容避开刘海、底部导航条这些真实安全区
        applyWindowInsets();

        // 隐藏系统状态栏（时间、电量那一行），顶部改用 App 自己的工具条
        hideStatusBar();

        // 顶部工具条：后退键、网址框、三个点
        setupTopBar();

        setupWebView();

        // 电脑模式的「触控板鼠标」：网页上面盖一层手势层，单指移动光标、
        // 轻点左键、长按右键、按住拖动、双指滚动/缩放。手机模式整层隐藏，
        // 触摸照旧全归 WebView，不会影响原来的顺手程度。
        deskMouse = DeskMouse.attach(this, (FrameLayout) browserContent, webView,
                new DeskMouse.Host() {
                    @Override
                    public void deskOpenUrl(String url) {
                        if (url != null && !url.trim().isEmpty()) {
                            webView.loadUrl(url);
                        }
                    }

                    @Override
                    public void deskSaveImage(String src) {
                        deskSaveImageByUrl(src);
                    }

                    @Override
                    public void deskToast(String msg) {
                        uiToast(msg);
                    }
                });
        // setupWebView() 里已经按当前模式设置过一轮，但那时手势层还没挂上，
        // 这里补一次：开的就是电脑模式的话，进来就能看到鼠标箭头
        deskMouse.setEnabled(prefs.isDesktopMode());
        // 「复制模式」是记在设置里的开关（功能菜单里手动开/关），进来时按上次的状态恢复
        deskMouse.setCopyMode(prefs.isDeskCopyMode());

        // 网页调用麦克风 / 摄像头的授权管家。
        // 必须在 onCreate 里建（内部要向页面注册系统权限申请器，晚了会报错）。
        capturePermission = new WebCapturePermission(this);

        // 错误页上的「重新加载」
        findViewById(R.id.btn_retry).setOnClickListener(v -> {
            errorPanel.setVisibility(View.GONE);
            if (!lastUrl.isEmpty()) {
                webView.loadUrl(lastUrl);
            }
        });

        // 先看看是不是"打开本地文件"（从微信等 App 的"其他应用打开"进来的）
        if (forwardToFileIfNeeded(getIntent())) {
            return;
        }

        // 加载传进来的网址
        String url = getIntent().getStringExtra(EXTRA_URL);
        boolean fromExtra = url != null && !url.trim().isEmpty();
        if (!fromExtra) {
            // 被系统当成默认浏览器唤起时，网址是放在 Intent 的 data 里的
            // （比如别的 App 点了一个网页链接）
            Uri data = getIntent().getData();
            // v1.1.0 安全整改：外部 Intent 传入的 data 只允许 http / https；
            // file/content 已由 forwardToFileIfNeeded 转走，
            // javascript:、data:、intent: 等其它协议一律不当作普通网页加载
            if (data != null && UrlSafety.isHttpOrHttps(data.toString())) {
                url = data.toString();
            } else {
                url = null;
            }
        }
        if (url == null || url.trim().isEmpty()) {
            Toast.makeText(this, "只能打开 http / https 网页", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        url = url.trim();
        // EXTRA_URL 也可能被外部应用伪造，同样只接受 http / https
        if (!UrlSafety.isHttpOrHttps(url)) {
            Toast.makeText(this, "只能打开 http / https 网页", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        // 关键顺序：先把请求发出去，再做界面上的收尾工作。
        // loadUrl 只是"把请求排进队列"，调用它之后内核才开始解析域名、建连接；
        // 底下这些摆悬浮球、算安全区的活儿会占掉几十毫秒，
        // 放到 loadUrl 之后做，网页就能早一点开始下载——点开网站感觉更跟手。
        // 电脑版要等 WebView 量出真实宽度再加载：初始缩放是按宽度算的，
        // 在 onCreate 里宽度还是 0，算不出来，第一帧就会先按错误比例画出来。
        loadFirstPage(url);

        // 悬浮球按钮：点开"三个点"菜单；也可以按住拖动，松手会吸附到屏幕边上
        setupFloatButton();
        // 先按设置里的开关决定悬浮球的显隐和透明度。
        // 之前只在 onResume 里做，而下面 restoreFloatPosition 的回调
        // 执行时机更晚，会把它设好的"隐藏"又改回"显示"，
        // 造成"设置里关了悬浮按钮，浏览页里还是会出现"的 bug。
        applyFloatButtonStyle();
        // 恢复上次保存的位置（放在后面，等页面布局完位置才算得准）
        restoreFloatPosition();

        // 按设置决定是否进入全屏（隐藏顶部的网址工具条）
        applyFullscreenMode();
    }

    /**
     * 页面已经在栈顶时又被唤起（singleTop 模式）。
     *
     * 常见场景：在别的 App 里又点了一个网页链接，
     * 或者从下载列表里打开了另一个网页。
     * 这里必须加载新的内容，不然用户看到的还是上一页。
     */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);

        // 又是本地文件 → 转交给文件查看页
        if (forwardToFileIfNeeded(intent)) {
            return;
        }

        String url = intent.getStringExtra(EXTRA_URL);
        boolean fromExtra = url != null && !url.trim().isEmpty();
        if (!fromExtra) {
            Uri data = intent.getData();
            // v1.1.0：外部 Intent 的 data 只允许 http/https 作为网页打开；
            // file/content 已经由 forwardToFileIfNeeded 转给文件查看页，
            // javascript:、data:、intent: 等其它协议一律不当成网页地址
            if (data != null && UrlSafety.isHttpOrHttps(data.toString())) {
                url = data.toString();
            } else {
                url = null;
            }
        }
        if (url == null || url.trim().isEmpty()) {
            Toast.makeText(this, "只能打开 http / https 网页", Toast.LENGTH_SHORT).show();
            return;
        }
        url = url.trim();
        // EXTRA_URL 虽然是 App 内部用的，也可能被外部伪造，同样只认 http/https
        if (!UrlSafety.isHttpOrHttps(url)) {
            Toast.makeText(this, "只能打开 http / https 网页", Toast.LENGTH_SHORT).show();
            return;
        }

        webView.loadUrl(url);
    }

    /**
     * 如果这次打开的是本地文件（图片、PDF、Word 等），转交给文件查看页处理。
     *
     * 浏览页只负责看网页，文件的事交给 FileActivity，
     * 这样浏览页的 intent-filter 里只会有网页相关的声明，
     * 申请"默认浏览器"时才不会被系统判定为不合格。
     *
     * @return 已经转交出去了返回 true
     */
    private boolean forwardToFileIfNeeded(Intent intent) {
        Uri data = intent.getData();
        if (data == null) {
            return false;
        }

        String scheme = data.getScheme();
        // http/https 是网页，不是文件
        if (scheme == null || scheme.equals("http") || scheme.equals("https")) {
            return false;
        }
        // 只认这两种：别的（market:、tel: 等）交给系统
        if (!scheme.equals("file") && !scheme.equals("content")) {
            return false;
        }

        Intent fileIntent = new Intent(this, FileActivity.class);
        // 注意：不能先 setData 再 setType——setType 会清掉 data（安卓的坑），
        // FileActivity 会拿到空地址、提示"没有指定文件"。
        fileIntent.setDataAndType(data, intent.getType());
        // 微信等 App 分享文件时要靠这个标记才能读到内容
        fileIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(fileIntent);
        finish();
        return true;
    }

    /**
     * 隐藏系统的状态栏（就是最上面显示时间、电量、信号的那一条）。
     *
     * 隐藏之后顶部空间就腾出来了，改由 App 自己的工具条来显示
     * 后退键、当前网址和三个点。
     *
     * 说明：只是藏起来，不是彻底禁用。用户从屏幕顶部往下滑，
     * 状态栏还是会临时出现（这是系统的规定，避免用户看不到时间）。
     */
    private void hideStatusBar() {
        Window w = getWindow();
        // 状态栏隐藏后，它的底色和图标看不见，这里保留设置防止滑动时闪白
        w.setStatusBarColor(ContextCompat.getColor(this, R.color.bg));

        WindowInsetsControllerCompat c = WindowCompat.getInsetsController(w, w.getDecorView());
        // 真正执行"隐藏状态栏"
        c.hide(WindowInsetsCompat.Type.statusBars());
        // 用户下滑时状态栏临时出现，过一会儿自动收起
        c.setSystemBarsBehavior(
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        // 临时出现时用深色图标，配合浅色底
        c.setAppearanceLightStatusBars(true);
    }

    /** 顶部工具条：后退键 + 首页键 + 网址框 + 三个点菜单 */
    private void setupTopBar() {
        // 后退：网页还能后退就后退，退无可退就关掉整个浏览页
        findViewById(R.id.btn_top_back).setOnClickListener(v -> handleBack());

        // 首页：浏览网页时一键返回搜索首页
        findViewById(R.id.btn_top_home).setOnClickListener(v -> backToHome());

        // 三个点：弹出浏览菜单（后退 / 前进 / 刷新 / 切换电脑版 / 设为快捷入口）
        findViewById(R.id.btn_top_menu).setOnClickListener(v -> showBrowserMenu(v));

        // 正在改网址的时候做个标记，避免网页加载完成把用户打了一半的字冲掉
        etUrl.setOnFocusChangeListener((v, hasFocus) -> {
            urlEditing = hasFocus;
            if (hasFocus) {
                // 点进来就全选，方便直接覆盖输入新网址
                etUrl.selectAll();
            }
        });

        // 按下键盘上的「前往」或回车键，就打开输入的网址
        etUrl.setOnEditorActionListener((v, actionId, event) -> {
            boolean isGo = actionId == EditorInfo.IME_ACTION_GO
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER);
            if (!isGo) {
                return false;
            }
            openUrlFromBar(etUrl.getText().toString());
            return true;
        });
    }

    /**
     * 用户在网址框里输入内容后按了「前往」。
     *
     * 输入的是网址就直接打开；输入的是普通文字，
     * 就用「当前正在使用的搜索引擎」去搜索。
     */
    private void openUrlFromBar(String input) {
        String text = input == null ? "" : input.trim();
        if (text.isEmpty()) {
            return;
        }

        // 先把键盘收起来，别挡住网页
        hideKeyboard();

        // 输入框失去焦点，这样后续网页加载时可以正常刷新网址显示
        etUrl.clearFocus();
        urlEditing = false;

        String url;
        if (looksLikeUrl(text)) {
            // 看起来是网址：缺协议头就补 https://
            url = text.startsWith("http") ? text : "https://" + text;
        } else {
            // 不是网址：当成搜索词，用当前搜索引擎搜
            url = prefs.getCurrentEngine().buildUrl(text);
        }
        webView.loadUrl(url);
    }

    /**
     * 粗略判断输入的是不是网址：
     * 带 http 开头，或者"没有空格 + 带点号"就算网址。
     */
    private boolean looksLikeUrl(String s) {
        if (s.startsWith("http://") || s.startsWith("https://")) {
            return true;
        }
        return !s.contains(" ") && s.contains(".");
    }

    /** 把网址框里的内容换成当前网页地址（用户正在编辑时不覆盖） */
    private void refreshUrlBar(String url) {
        if (etUrl == null || url == null || url.isEmpty()) {
            return;
        }
        // 用户正在手动输入网址，就别去打断他
        if (urlEditing) {
            return;
        }
        // 内容一样就不用重设，避免光标乱跳
        if (url.equals(etUrl.getText().toString())) {
            return;
        }
        etUrl.setText(url);
        // 光标移到最前面，长网址会自动显示开头部分
        etUrl.setSelection(0);
    }

    /** 收起屏幕键盘 */
    private void hideKeyboard() {
        InputMethodManager imm =
                (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(etUrl.getWindowToken(), 0);
        }
    }

    /** 配置 WebView：开 JS、开本地存储、支持缩放、设置电脑版/手机版标识 */
    private void setupWebView() {
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);          // 绝大多数网站都依赖 JS，必须开
        s.setDomStorageEnabled(true);          // localStorage 等本地存储
        s.setDatabaseEnabled(true);            // 部分老网站需要
        s.setSupportZoom(true);                // 允许双指缩放
        s.setBuiltInZoomControls(true);        // 用网页自带的缩放控件
        // v1.1.0 安全整改：HTTPS 页面默认禁止加载 HTTP 混合内容（脚本/图片/样式都不放行）
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        // 很多网站的"登录""客服""打开 App"按钮是 window.open 出来的，
        // 不打开这个开关点了就没反应
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        // 安全浏览：v1.1.0 起重新启用（旧版为了加载速度关掉了它）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                s.setSafeBrowsingEnabled(true);
            } catch (Throwable ignored) {
                // 个别定制内核没有这个方法，忽略即可
            }
        }
        // v1.1.0 安全整改：浏览页只加载网络网页，关闭 file:// 与 content:// 访问，
        // 网页里的脚本不能借浏览页读本地文件 / 内容提供器；
        // 本地文件统一由 FileActivity 通过虚拟 HTTPS 来源加载（见 LocalAssetServer）
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        applyDisplayMode();                    // 电脑版/手机版的显示方式
        installDesktopFingerprint();           // 电脑模式的「桌面身份」伪装（文档开始脚本）

        // 测试阶段打开 WebView 调试（Chrome 可以远程调试），正式发布可关掉
        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            WebView.setWebContentsDebuggingEnabled(true);
        }

        // 网页里 <a download="青橙浏览器-v1.0.4.apk"> 给的中文文件名，
        // WebView 的下载回调拿不到（只有网址），所以让网页把名字报过来。
        webView.addJavascriptInterface(new LinkNameBridge(), "QCDownload");
        // blob:/data: 内容抓取通道：网页里 JS 生成的图片、文件都靠它传回来
        webView.addJavascriptInterface(new BlobBridge(), "QCBlob");
        // 按网站记住账号/密码/手机号（页面提交时问一句，下次自动填写）
        formFill = new FormFill(this, webView, prefs);

        // 长按图片 → 直接保存到下载目录（包括 blob:/data: 这种"看不见真实地址"的图片）
        webView.setOnLongClickListener(v -> handlePageLongPress());

        // ---------------- 页面跳转与加载状态 ----------------
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                // 电脑模式必须在主文档解析前置入桌面视口和桌面身份。
                // 很多站点在 head 的第一段脚本里读取 innerWidth/clientWidth，
                // 一旦先读到手机宽度，就会把“手机版”判断缓存起来；事后再改 meta
                // 也只能改变最终宽度，换不回已经生成的手机样式（v1.0.40 复现确认）。
                // DesktopHtml 只改文档头，剩余字节继续流式交给内核，不等整份下载完。
                if (prefs.isDesktopMode()) {
                    return DesktopHtml.intercept(request, DESKTOP_UA);
                }
                return null;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);

                // 页面自己产生的这些地址：http/https 当然要 WebView 自己加载，
                // about:/blob:/javascript: 也不能拦截——拦了轻则点了没反应，
                // 重则整页跳走变空白
                if (scheme.isEmpty() || scheme.equals("http") || scheme.equals("https")
                        || scheme.equals("about") || scheme.equals("blob")
                        || scheme.equals("javascript")) {
                    return false;   // 返回 false 表示"就在 WebView 里继续处理"
                }
                // data: 只允许子资源/子框架用；顶层页面直接跳 data: 会变成没有真实
                // 域名、地址栏还显示旧网址的"假页面"，一律拦掉
                if (scheme.equals("data")) {
                    return request.isForMainFrame();
                }
                // v1.1.0 安全整改：网页不允许跳转到 file:// 或 content://，
                // 防止恶意页面读取 App 能访问的本地文件 / 内容提供器
                if (scheme.equals("file") || scheme.equals("content")) {
                    return true;
                }

                // intent:// 是国内 App 最常见的唤端协议（淘宝、闲鱼、B 站、知乎都在用）。
                // 直接当普通网址交给系统会解析失败、异常被吞掉，
                // 用户看到的现象就是"点了没反应"。
                if (scheme.equals("intent")) {
                    openIntentUrl(uri);
                    return true;
                }

                // tel: / mailto: / weixin:// / alipay:// 等，交给系统里有对应 App 的去处理
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW, uri);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                } catch (Exception ignored) {
                    // 没有对应 App 就打不开，忽略即可
                }
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                lastUrl = url;
                errorPanel.setVisibility(View.GONE);    // 开始加载就把错误页收起来
                beginLoadWatch();                        // 开始计时，防止永远卡在某个进度
                // v1.1.0：顶层页面开始加载 → 上一页的自动填写授权立即作废（跨域跳转后旧授权失效）
                if (formFill != null) {
                    formFill.onPageStarted(url);
                }
                // 新页面里还没有「记录鼠标位置」的脚本，重新装一次
                if (deskMouse != null) {
                    deskMouse.onPageStarted();
                }
                // 顶部网址框跟着显示新的网址
                refreshUrlBar(url);
                // v1.2.0：进入新页面，先把上一页排队的布局自检和视口延迟注入全部作废，
                // 免得旧页面的定时任务在新页面上乱跑
                cancelDesktopChecks(view);
                DesktopFit.beginPage(view);
                // 电脑版：尽早把视口改成电脑宽度，页面才能按电脑窗口宽度排版。
                // 这里连续注入几次（页面解析过程中 DOM 会反复重建）
                injectDesktopViewportWithRetry(view);
                // 同时按此刻的实测宽度把初始缩放定下来（这时 WebView 已经布局过，
                // 宽度是准的；页面第一帧就按这个比例画，不会先放大再缩）
                if (prefs.isDesktopMode()) {
                    DesktopFit.applyInitialScale(view);
                }
            }

            @Override
            public void onPageCommitVisible(WebView view, String url) {
                // 第一帧即将显示前再注入一次：这时页面结构已经就绪，
                // 如果 onPageStarted 时期页面还没建 head，这一下能补上
                injectDesktopViewport(view);
                // 电脑版首屏：排好版才显示，避免"先露一半、过一会才全"
                revealWhenDesktopReady();
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                endLoadWatch();
                // 记一条浏览记录（无痕模式下 Prefs 内部会自动跳过）。
                // 放到后台线程写：这一下要读一遍、拼一遍、写一遍本地文件，
                // 页面刚画出来最不该在主线程上做磁盘 IO。
                prefs.addHistoryAsync(view.getTitle() == null ? url : view.getTitle(), url);
                // 有些网站加载完才确定最终地址（会跳转），这里再同步一次
                refreshUrlBar(url);
                // 装上"记住下载文件名"的小钩子（页面里的 <a download="中文名">）
                injectLinkNameHook(view);
                // 电脑版兜底再注入一次：有的页面加载得晚，开始时 head 还没建好
                injectDesktopViewport(view);
                // 再自检一遍：注入没生效（布局仍是手机宽度）就补一次
                verifyDesktopViewport(view);
                // 按此刻真实宽度把整页缩放到刚好铺满（图片/字体加载完还会重排，
                // 所以随后几个时间点各补一次）
                if (prefs.isDesktopMode()) {
                    DesktopFit.fitWithRetry(view);
                    // 装上"弹窗比屏幕高、内容滑不动"的救援脚本
                    DesktopFit.installScrollRescue(view);
                    // 量一下宽度：万一是少数"JS 改不动"的页面，就用改写 HTML 重载一次
                    checkDesktopLayout(view, url);
                }
                // 首屏兜底：加载完一定把页面显示出来
                revealWhenDesktopReady();

                // 这次是强制不走缓存加载的，加载完就恢复正常缓存策略
                if (needRestoreCache) {
                    needRestoreCache = false;
                    view.getSettings().setCacheMode(WebSettings.LOAD_DEFAULT);
                }
                // 电脑模式：给新页面装「鼠标最后经过哪个元素」的记录脚本，
                // 右键菜单（打开链接 / 保存图片）要靠它判断光标下面是啥
                if (deskMouse != null) {
                    deskMouse.onPageFinished();
                }
                // 登录页：装上自动填写 + 提交时抓取账号密码的小脚本
                if (formFill != null) {
                    formFill.onPageFinished();
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                // 只处理主页面加载失败，图片等小资源失败不打扰用户
                if (request.isForMainFrame()) {
                    endLoadWatch();
                    showError(describeNetError(error));
                }
            }

            /**
             * 网站证书有问题（过期、域名不匹配、自签名、系统时间不对……）。
             *
             * v1.1.0 安全整改：证书错误一律终止加载，不再提供「继续访问」。
             * 跳过证书校验等于把页面暴露给中间人窃听/篡改，浏览器不能开这个口子。
             * 同时把原因写清楚，免得用户只看到一片白屏不知道发生了什么。
             */
            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                endLoadWatch();
                try {
                    handler.cancel();
                } catch (Throwable ignored) {
                }
                showError("网站证书有问题，已停止加载：" + describeSslError(error));
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request,
                                            WebResourceResponse errorResponse) {
                // 只有服务器真的出错（5xx）才当成"打不开"。
                // 4xx 是"这个地址没有内容"，网站自己一般会显示一个正经的
                // 404/403 页面（比如"没有权限""页面不存在"），
                // 以前一律盖成青橙的错误页，用户会以为整个网站都挂了。
                if (request.isForMainFrame() && errorResponse.getStatusCode() >= 500) {
                    endLoadWatch();
                    showError("服务器返回错误码 " + errorResponse.getStatusCode()
                            + "，网站暂时不可用");
                }
            }
        });

        // ---------------- 网页弹窗：全部换成 App 自己的样式 ----------------
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                trackProgress(newProgress);
            }

            // 网页里的 alert()
            @Override
            public boolean onJsAlert(WebView view, String url, String message, final JsResult result) {
                QCDialog.alert(BrowserActivity.this, "网页提示", message, "知道了", result::confirm);
                return true;   // 返回 true 表示我们自己处理了，不用系统默认弹窗
            }

            // 网页里的 confirm()
            @Override
            public boolean onJsConfirm(WebView view, String url, String message, final JsResult result) {
                QCDialog.confirm(BrowserActivity.this, "网页提示", message, "确定", "取消",
                        result::confirm, result::cancel);
                return true;
            }

            // 网页里的 prompt()
            @Override
            public boolean onJsPrompt(WebView view, String url, String message, String defaultValue,
                                      final JsPromptResult result) {
                QCDialog.input(BrowserActivity.this, "网页提示", message,
                        defaultValue == null ? "" : defaultValue, "确定", "取消",
                        result::confirm, result::cancel);
                return true;
            }

            // 网页里询问「确定要离开吗」
            @Override
            public boolean onJsBeforeUnload(WebView view, String url, String message, final JsResult result) {
                QCDialog.confirm(BrowserActivity.this, "离开页面", message, "离开", "留下",
                        result::confirm, result::cancel);
                return true;
            }

            // 网页视频全屏：用户点播放器上的「全屏」按钮时内核会回调这里，
            // 把全屏视图交给我们展示（手机版、电脑版都走这条路）
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                enterVideoFullscreen(view, callback);
            }

            // 网页视频退出全屏：用户点「退出全屏」或网页自己请求退出时回调
            @Override
            public void onHideCustomView() {
                exitVideoFullscreen();
            }

            // 网页里 <input type="file"> 点「选择文件/上传」时内核回调这里。
            // WebView 默认不会弹系统文件选择器（这是它的已知限制，不补这句
            // 网页里点上传就是"没反应"），必须在这里自己接起来。
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (fileChooserCallback != null) {
                    // 上一次还没选完又点了一次：先把旧的取消掉，避免回调串了
                    fileChooserCallback.onReceiveValue(null);
                }
                fileChooserCallback = callback;
                showFileChooserMenu(params);
                return true;
            }

            // 网页调用麦克风 / 摄像头（navigator.mediaDevices.getUserMedia）。
            // WebView 不实现这个回调就等于一律拒绝——网页里的录音、拍视频、
            // 视频通话以前全都用不了就是这个原因。具体授权流程见 WebCapturePermission。
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                if (capturePermission != null) {
                    capturePermission.handle(request);
                } else {
                    try {
                        request.deny();
                    } catch (Throwable ignored) {
                    }
                }
            }

            // 网页请求定位（navigator.geolocation）：v1.1.0 统一做来源校验 + 用户授权。
            // 不实现这个回调网页会一直等不到答复，这里明确接起来：
            // 只信任 https / 本机来源，并且必须用户点「允许」才放行。
            @Override
            public void onGeolocationPermissionsShowPrompt(String origin,
                                                           GeolocationPermissions.Callback callback) {
                requestGeolocation(origin, callback);
            }
        });

        // ---------------- 下载 ----------------
        webView.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) ->
                startDownload(url, userAgent, contentDisposition, mimeType));
    }

    // ============================================================
    //  网页定位授权（v1.1.0）
    // ============================================================

    /** 等系统定位权限结果的那一条网页请求（同一时间只保留一条） */
    private GeolocationPermissions.Callback pendingGeoCallback;
    private String pendingGeoOrigin;
    private static final int REQUEST_GEO_LOCATION = 102;

    /** 网页要定位：先校验来源，再问用户，最后才问系统要定位权限 */
    private void requestGeolocation(final String origin, final GeolocationPermissions.Callback callback) {
        if (origin == null || callback == null) {
            return;
        }
        boolean secure = false;
        try {
            secure = UrlSafety.isSecureOrigin(Uri.parse(origin));
        } catch (Throwable ignored) {
        }
        if (!secure) {
            // 非 https（也不是本机）的来源：直接拒绝，连弹窗都不弹
            try {
                callback.invoke(origin, false, false);
            } catch (Throwable ignored) {
            }
            return;
        }
        QCDialog.confirm(this, "网站想获取你的位置",
                origin + " 想获取你的当前位置。\n只有你点「允许」才会授权。",
                "允许", "拒绝",
                () -> grantGeolocation(origin, callback),
                () -> {
                    try {
                        callback.invoke(origin, false, false);
                    } catch (Throwable ignored) {
                    }
                });
    }

    private void grantGeolocation(final String origin, final GeolocationPermissions.Callback callback) {
        boolean granted = ContextCompat.checkSelfPermission(this,
                Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || ContextCompat.checkSelfPermission(this,
                Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        if (granted) {
            try {
                callback.invoke(origin, true, false);
            } catch (Throwable ignored) {
            }
            return;
        }
        // 还没拿到系统定位权限：先把这次网页请求记下来，再向系统申请
        try {
            if (pendingGeoCallback != null) {
                pendingGeoCallback.invoke(pendingGeoOrigin, false, false);
            }
        } catch (Throwable ignored) {
        }
        pendingGeoCallback = callback;
        pendingGeoOrigin = origin;
        try {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION},
                    REQUEST_GEO_LOCATION);
        } catch (Throwable t) {
            pendingGeoCallback = null;
            pendingGeoOrigin = null;
            try {
                callback.invoke(origin, false, false);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_GEO_LOCATION) {
            return;
        }
        GeolocationPermissions.Callback cb = pendingGeoCallback;
        String origin = pendingGeoOrigin;
        pendingGeoCallback = null;
        pendingGeoOrigin = null;
        if (cb == null || origin == null) {
            return;
        }
        boolean granted = false;
        if (grantResults != null) {
            for (int r : grantResults) {
                if (r == PackageManager.PERMISSION_GRANTED) {
                    granted = true;
                    break;
                }
            }
        }
        try {
            cb.invoke(origin, granted, false);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 处理 intent:// 链接。
     *
     * 这种地址里包着一个"要打开哪个 App、带什么参数"的说明，
     * 必须用 Intent.parseUri 解析成真正的 Intent 才能跳转。
     *
     * 手机没装那个 App 时，链接里通常还带一个
     * browser_fallback_url（网页版的兜底地址）——取出来用青橙打开，
     * 用户不至于点了没反应。
     */
    private void openIntentUrl(Uri uri) {
        Intent target = null;
        try {
            target = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME);
            // v1.1.0 安全整改：按 Chrome 的做法收紧 intent:// 的解析结果——
            // 只允许系统按「浏览器可唤起」的规则去匹配外部 App（不需要也不允许指定组件），
            // 防止网页通过 intent:// 精确拉起某个页面、塞任意参数
            target.addCategory(Intent.CATEGORY_BROWSABLE);
            target.setComponent(null);
            target.setSelector(null);
            target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(target);
            return;
        } catch (Exception ignored) {
            // 没装对应 App（或地址写得不对），走下面的兜底
        }
        try {
            if (target == null) {
                target = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME);
            }
            String fallback = target.getStringExtra("browser_fallback_url");
            // 兜底地址也只允许 http / https，防止借兜底跳去 file:// / javascript: 等
            if (fallback != null && UrlSafety.isHttpOrHttps(fallback.trim())) {
                webView.loadUrl(fallback.trim());
            }
        } catch (Exception ignored) {
            // 兜底地址也没有，就什么也不做
        }
    }

    // ============================================================
    //  网页文件上传（<input type="file">）
    // ============================================================

    /** 网页请求选文件时，先问用户「从哪选」：系统文件 / 下载管理里的文件 */
    private void showFileChooserMenu(final WebChromeClient.FileChooserParams params) {
        String hint = "";
        if (params != null && params.isCaptureEnabled()) {
            hint = "这个网站要求拍照或录像";
        }
        QCDialog.actions(this, "选择要上传的文件", hint,
                new String[]{"从系统文件选择", "从下载管理选择"},
                index -> {
                    if (index == 0) {
                        openSystemFilePicker(params);
                    } else {
                        openDownloadPicker();
                    }
                },
                () -> finishFileChooser(null));
    }

    /** 走系统文件选择器（能进相册、下载目录、网盘等所有系统认识的位置） */
    private void openSystemFilePicker(WebChromeClient.FileChooserParams params) {
        Intent intent;
        if (params != null) {
            intent = params.createIntent();
        } else {
            intent = new Intent(Intent.ACTION_GET_CONTENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
        }
        try {
            startActivityForResult(Intent.createChooser(intent, "选择文件"), REQUEST_FILE_CHOOSER);
        } catch (Exception e) {
            Toast.makeText(this, "没有可用的文件选择器", Toast.LENGTH_SHORT).show();
            finishFileChooser(null);
        }
    }

    /** 从青橙自己的「下载管理」里选一个文件上传 */
    private void openDownloadPicker() {
        List<DownloadStore.Entry> list = DownloadStore.visible(this);
        if (list == null || list.isEmpty()) {
            Toast.makeText(this, "下载管理里还没有文件", Toast.LENGTH_SHORT).show();
            finishFileChooser(null);
            return;
        }
        int n = Math.min(list.size(), 30);   // 弹窗里最多列 30 条，够选
        final String[] names = new String[n];
        for (int i = 0; i < n; i++) {
            String nm = list.get(i).name;
            names[i] = (nm == null || nm.isEmpty()) ? "未命名文件" : nm;
        }
        QCDialog.actions(this, "从下载管理选择", null, names,
                index -> finishFileChooser(downloadUriOf(list.get(index))),
                () -> finishFileChooser(null));
    }

    /** 把下载记录转成能交给网页的 content:// 地址（和下载管理页打开文件用的是同一套逻辑） */
    private Uri downloadUriOf(DownloadStore.Entry item) {
        if (item == null) {
            return null;
        }
        if (item.kind == DownloadStore.KIND_DOWNLOAD) {
            if (downloadManager == null) {
                return null;
            }
            Uri uri = downloadManager.getUriForDownloadedFile(item.id);
            // 老系统拿到的是磁盘 file 地址，要先换成 content://
            if (uri != null && "file".equals(uri.getScheme())) {
                try {
                    return FileProvider.getUriForFile(this,
                            getPackageName() + ".fileprovider", new File(uri.getPath()));
                } catch (Exception e) {
                    return uri;
                }
            }
            return uri;
        }
        if (item.uri == null) {
            return null;
        }
        Uri raw = Uri.parse(item.uri);
        if ("file".equals(raw.getScheme())) {
            try {
                return FileProvider.getUriForFile(this,
                        getPackageName() + ".fileprovider", new File(raw.getPath()));
            } catch (Exception e) {
                return null;
            }
        }
        return raw;
    }

    /** 把选好的文件（或「取消了」）交回网页，并清空回调 */
    private void finishFileChooser(Uri uri) {
        if (fileChooserCallback == null) {
            return;
        }
        if (uri == null) {
            fileChooserCallback.onReceiveValue(null);
        } else {
            fileChooserCallback.onReceiveValue(new Uri[]{uri});
        }
        fileChooserCallback = null;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_FILE_CHOOSER) {
            Uri result = null;
            if (resultCode == RESULT_OK && data != null) {
                result = data.getData();
            }
            finishFileChooser(result);
        }
    }

    /**
     * 应用「电脑版 / 手机版」的显示方式。
     *
     * 电脑版（v1.0.26 起的做法）：
     *   1. 强制横屏（横向空间大，网站的电脑版排版才放得下）；
     *   2. 页面按 1280 的"电脑窗口宽度"排版：把 meta viewport 的 width 改成 1280，
     *      并且**一直守着**（页面自己的脚本会把它改回 device-width，见 DesktopFit）；
     *      1280 这个数值很关键：要严格大于网站的移动断点（1080/1024/992/768），
     *      否则页面仍然按手机版排版——这就是上一版"还是手机版、没变化"的原因；
     *   3. 缩放靠 View 级 setInitialScale（加载前就按实测宽度算好，第一帧就是全的），
     *      页面加载完 DesktopFit 再按实测宽度精调一次。
     *
     *   为什么不靠 setLoadWithOverviewMode：它要等页面解析完才定比例，时机不稳；
     *   关掉它、用 setInitialScale 反而更早、更准。
     *
     * 手机版：
     *   1. 竖屏；
     *   2. 页面自动适应屏幕宽度（浏览器的常规体验）；
     *   3. 把 meta 显式改回 device-width，避免残留电脑版视口导致右侧被裁。
     */
    private void applyDisplayMode() {
        boolean desktop = prefs.isDesktopMode();
        WebSettings s = webView.getSettings();

        if (desktop) {
            // 电脑版：布局宽度靠注入的 meta（1280），缩放靠 View 级 setInitialScale。
            s.setUseWideViewPort(true);
            // overview 关掉：它和 View 级缩放同时开时会互相压，
            // 而且它算出来的比例要等页面解析完才定，时机不稳
            s.setLoadWithOverviewMode(false);
            // 初始缩放按当前实测宽度算好（1280 的布局缩到刚好铺满屏幕）。
            // 加载前就定好，页面第一帧就是完整的，不依赖加载后的脚本；
            // 页面的 JS 也改不掉这个比例。
            DesktopFit.applyInitialScale(webView);
            s.setSupportZoom(true);
            s.setBuiltInZoomControls(true);
            s.setDisplayZoomControls(false);  // 不显示屏幕上那个放大/缩小浮动按钮
            s.setUserAgentString(DESKTOP_UA); // 伪装成电脑上的 Chrome
            // 客户端提示头（Client Hints）也伪装成 Windows 桌面 Chrome。
            // 内核除了 UA 还会发 Sec-CH-UA-Mobile: ?1（手机），
            // 很多网站据此直接下发手机版页面——这是「电脑模式还是手机版」的一大来源。
            applyDesktopUserAgentMetadata(s);
            // 强制横屏
            forceOrientation(true);
        } else {
            // 恢复成普通手机的浏览方式
            s.setUseWideViewPort(true);
            s.setLoadWithOverviewMode(true);
            s.setSupportZoom(true);
            s.setBuiltInZoomControls(true);
            s.setDisplayZoomControls(false);
            s.setUserAgentString(null);      // null = 恢复系统默认（手机版）标识
            clearUserAgentMetadata(s);       // 客户端提示头也恢复默认（手机）
            forceOrientation(false);
            // 初始缩放固定 100%（手机版页面的常规体验）
            webView.setInitialScale(100);
            // 清掉电脑版可能留下的整页缩放
            DesktopFit.reset(webView);
        }
        appliedDesktop = desktop;
        // 电脑模式才让触控板鼠标接管触摸；手机模式把整层收起来
        if (deskMouse != null) {
            deskMouse.setEnabled(desktop);
        }
    }

    /**
     * 装上「桌面身份伪装」的文档开始脚本（v1.0.39）。
     *
     * 为什么要在"文档开始"就注入：
     *   页面自己的脚本常常在 head 最上面就判断"这是手机还是电脑"
     *   （navigator.platform / maxTouchPoints / screen.width /
     *    matchMedia('(pointer:coarse)')），判断完还会把结果缓存起来。
     *   等页面加载完我们再改，这些站点早就认定是手机了——
     *   这就是"电脑模式还会显示手机样式"的一大来源。
     *
     *   文档开始脚本（addDocumentStartJavaScript）在页面任何脚本之前执行，
     *   而且**不受页面 CSP 限制**（页面自己写的 script-src 拦不住它）。
     *   内核不支持这个特性时自动跳过，后面还有 HTML 内联注入和
     *   evaluateJavascript 两层兜底。
     */
    private void installDesktopFingerprint() {
        try {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                return;
            }
            Set<String> rules = new HashSet<>();
            rules.add("*");        // 主页面和 iframe 都伪装
            WebViewCompat.addDocumentStartJavaScript(webView, DesktopFingerprint.js(), rules);
        } catch (Throwable ignored) {
            // 个别内核不支持这个特性，忽略即可（还有兜底方案）
        }
    }

    /**
     * 把客户端提示头（Sec-CH-UA-*）也伪装成 Windows 桌面 Chrome。
     *
     * 现在的内核除了 UA 还会额外发一组"客户端提示"请求头，
     * 其中 Sec-CH-UA-Mobile 会直接告诉服务器"这是手机"。
     * 很多网站（尤其是大站）就是看这一个头决定给手机版还是电脑版页面，
     * UA 伪装得再像，这一头漏了也照样给手机版。
     */
    private void applyDesktopUserAgentMetadata(WebSettings s) {
        try {
            androidx.webkit.UserAgentMetadata.Builder b =
                    new androidx.webkit.UserAgentMetadata.Builder();
            List<androidx.webkit.UserAgentMetadata.BrandVersion> brands = Arrays.asList(
                    brand("Chromium", "120", "120.0.0.0"),
                    brand("Google Chrome", "120", "120.0.0.0"),
                    brand("Not_A Brand", "24", "24.0.0.0"));
            b.setBrandVersionList(brands);
            b.setPlatform("Windows");
            b.setPlatformVersion("15.0.0");
            b.setArchitecture("x86");
            b.setBitness(64);
            b.setModel("");
            b.setMobile(false);
            b.setWow64(false);
            b.setFullVersion("120.0.0.0");
            WebSettingsCompat.setUserAgentMetadata(s, b.build());
        } catch (Throwable ignored) {
            // 内核不支持就跳过（UA 伪装本身已经生效）
        }
    }

    private androidx.webkit.UserAgentMetadata.BrandVersion brand(
            String brand, String major, String full) {
        return new androidx.webkit.UserAgentMetadata.BrandVersion.Builder()
                .setBrand(brand)
                .setMajorVersion(major)
                .setFullVersion(full)
                .build();
    }

    /** 切回手机版时把客户端提示头恢复默认 */
    private void clearUserAgentMetadata(WebSettings s) {
        try {
            WebSettingsCompat.setUserAgentMetadata(s, null);
        } catch (Throwable ignored) {
            // 恢复不了就算了（只影响这一组请求头）
        }
    }

    /**
     * 电脑版加载后的布局自检。
     *
     * 主文档已在解析前改好桌面视口，这里只负责处理少数运行期又改写 viewport 的
     * 页面：补注入并重新适配即可，不再整页重载，避免重复请求和滚动位置丢失。
     */
    private void checkDesktopLayout(final WebView view, final String finishedUrl) {
        if (view == null) {
            return;
        }
        // 先取消上一页还没执行的自检任务（同一时间只保留当前页面的这一组）
        cancelDesktopChecks(view);
        for (long delay : new long[]{500, 2000, 5000}) {
            final Runnable task = () -> {
                String now = view.getUrl();
                if (finishedUrl != null && now != null && !finishedUrl.equals(now)) {
                    return; // 用户已经去了别的页面，不打扰新页面
                }
                DesktopFit.verify(view);
            };
            desktopCheckTasks.add(task);
            view.postDelayed(task, delay);
        }
    }

    /** 取消上一页排队的电脑版布局自检任务（切页 / 销毁时调用，v1.2.0） */
    private void cancelDesktopChecks(WebView view) {
        if (view != null) {
            for (Runnable r : desktopCheckTasks) {
                view.removeCallbacks(r);
            }
        }
        desktopCheckTasks.clear();
    }

    /**
     * 电脑版时把页面视口改成 1600 宽，并按 WebView 真实宽度把整页缩放适配。
     *
     * 网址浏览的页面来自网络，没法像本地 HTML 那样直接改源码，
     * 只能在页面渲染过程中用脚本改/插入 meta viewport。
     * 缩放和本地 HTML 页共用 DesktopFit（"网址和 html 同步"），
     * 都是"加载完实测宽度再适配"，不再提前算比例。
     * 手机版直接跳过（页面的手机版视口声明是正确的）。
     */
    private void injectDesktopViewport(WebView view) {
        if (!prefs.isDesktopMode()) {
            return;
        }
        DesktopFit.injectViewport(view);
        DesktopFit.fit(view);
    }

    // ============================================================
    //  首帧门控（v1.0.28）
    // ============================================================

    /**
     * 加载首页：等 WebView 量出真实宽度再发起加载。
     *
     * 为什么要等：电脑版的初始缩放 = 可用宽度 / 1600，onCreate 时 WebView
     * 还没布局（getWidth() 是 0），这时算不出来，页面会先按默认比例画一帧，
     * 用户看到的就是"开始显示不全，过一会才渲染全"。
     * 等布局完成再加载，第一帧的比例就是对的。
     */
    private void loadFirstPage(final String url) {
        if (url == null) {
            return;
        }
        if (webView.getWidth() > 0) {
            startFirstLoad(url);
            return;
        }
        final boolean[] started = {false};
        webView.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b,
                                       int ol, int ot, int or, int ob) {
                if (started[0] || r - l <= 0) {
                    return;
                }
                started[0] = true;
                v.removeOnLayoutChangeListener(this);
                startFirstLoad(url);
            }
        });
        // 兜底：万一没有布局回调，也不能一直不加载
        webView.postDelayed(() -> {
            if (!started[0]) {
                started[0] = true;
                startFirstLoad(url);
            }
        }, 300);
    }

    /** 真正开始加载首页（电脑版先把缩放定好、并暂时藏起来） */
    private void startFirstLoad(String url) {
        if (firstPageStarted || webView == null) {
            return;
        }
        firstPageStarted = true;
        if (prefs.isDesktopMode()) {
            DesktopFit.applyInitialScale(webView);
            // 先别显示：页面头一两百毫秒还是按手机宽度排的版，
            // 这时候露出来就是"只有左边一块"，等排好版再显示（见 revealWhenDesktopReady）
            firstPaintPending = true;
            webView.setAlpha(0f);
        }
        webView.loadUrl(url);
    }

    /**
     * 等页面按电脑宽度排好版，再把网页显示出来。
     *
     * 只对"首屏"生效：之后用户点链接跳转时保持原来的体验
     * （旧页面一直显示到新页面画出来，不会白屏闪一下）。
     */
    private void revealWhenDesktopReady() {
        if (!firstPaintPending || !prefs.isDesktopMode()) {
            return;
        }
        DesktopFit.waitDesktopLayout(webView, () -> {
            if (!firstPaintPending || webView == null) {
                return;
            }
            firstPaintPending = false;
            DesktopFit.fit(webView);
            webView.setAlpha(1f);
        });
    }

    /** 立刻把网页显示出来（加载失败、超时等情况下兜底，别让页面一直藏着） */
    private void revealWebViewNow() {
        firstPaintPending = false;
        if (webView != null) {
            webView.setAlpha(1f);
        }
    }

    /**
     * 开始加载时用：连续注入几次，覆盖整个解析过程。
     *
     * 只打一次不够——注入时页面往往还没建好 head，脚本无处可落。
     * 脚本内部有"只装一次"的判断，重复注入不会叠加定时器。
     */
    private void injectDesktopViewportWithRetry(WebView view) {
        if (!prefs.isDesktopMode()) {
            return;
        }
        DesktopFit.injectViewportWithRetry(view);
    }

    /**
     * 电脑版页面加载完后的自检：布局宽度没到 1280（说明注入没生效）就补注入，
     * 并按实测宽度重新适配一次。
     */
    private void verifyDesktopViewport(WebView view) {
        if (!prefs.isDesktopMode()) {
            return;
        }
        DesktopFit.verify(view);
    }

    /**
     * 强制切换屏幕方向。
     *
     * 只用标准的 setRequestedOrientation，不会去改系统的"自动旋转"开关——
     * 那样会污染用户的全局设置（退出 App 后手机还锁着方向），是不可接受的行为。
     */
    private void forceOrientation(boolean landscape) {
        setRequestedOrientation(landscape
                ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
    }

    /**
     * 进入网页视频全屏。
     *
     * 做四件事：
     *   1. 把网页递上来的全屏视图铺到页面根布局上（黑底，防止露出下面的网页）；
     *   2. 藏起网页区域和顶部工具条；
     *   3. 进入沉浸模式（状态栏、导航条都藏起来，下滑可以临时呼出）；
     *   4. 转成横屏——看电影一般都要横着看（电脑版本来就是横屏，不受影响）。
     */
    private void enterVideoFullscreen(View view, WebChromeClient.CustomViewCallback callback) {
        if (videoFullscreen) {
            // 已经在全屏了（理论上不会发生），礼貌地拒绝，避免叠两层
            try {
                callback.onCustomViewHidden();
            } catch (Exception ignored) {
            }
            return;
        }
        videoFullscreen = true;
        customView = view;
        customViewCallback = callback;

        // 全屏视图铺满整个页面根布局
        view.setBackgroundColor(ContextCompat.getColor(this, android.R.color.black));
        FrameLayout root = findViewById(R.id.browser_root);
        root.addView(view, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 网页区域和顶部工具条都藏起来，只留全屏视频
        browserContent.setVisibility(View.GONE);
        topBar.setVisibility(View.GONE);
        progress.setVisibility(View.GONE);

        // 沉浸模式：状态栏、导航条都藏，从屏幕边缘下滑可以临时呼出
        Window w = getWindow();
        WindowInsetsControllerCompat c = WindowCompat.getInsetsController(w, w.getDecorView());
        c.hide(WindowInsetsCompat.Type.statusBars() | WindowInsetsCompat.Type.navigationBars());
        c.setSystemBarsBehavior(
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);

        // 视频全屏转横屏（退出全屏时再按电脑版/手机版设置恢复）
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }

    /**
     * 退出网页视频全屏，恢复原来的界面。
     *
     * 触发来源有三个：
     *   1. 用户点播放器上的「退出全屏」按钮 → 内核回调 onHideCustomView；
     *   2. 用户按返回键 → onBackPressed 里先退出全屏；
     *   3. 页面关闭/销毁 → onDestroy 里兜底清理。
     */
    private void exitVideoFullscreen() {
        if (!videoFullscreen || customView == null) {
            return;
        }

        // 把全屏视图从根布局上摘下来
        FrameLayout root = findViewById(R.id.browser_root);
        root.removeView(customView);
        customView = null;

        // 告诉内核「全屏已经退了」，它才能恢复网页里的播放器
        if (customViewCallback != null) {
            try {
                customViewCallback.onCustomViewHidden();
            } catch (Exception ignored) {
                // 页面可能刚好被关掉，忽略即可
            }
            customViewCallback = null;
        }
        videoFullscreen = false;

        // 恢复网页区域和顶部工具条（工具条按「全屏模式」设置的开关来显隐）
        browserContent.setVisibility(View.VISIBLE);
        applyFullscreenMode();

        // 恢复屏幕方向：电脑版横屏、手机版竖屏
        forceOrientation(appliedDesktop);

        // 导航条恢复显示（状态栏保持平时「隐藏、可下滑呼出」的行为）
        Window w = getWindow();
        WindowCompat.getInsetsController(w, w.getDecorView())
                .show(WindowInsetsCompat.Type.navigationBars());
    }

    /**
     * 切换电脑版 / 手机版后重新加载当前页面。
     *
     * 有四个坑要处理，否则会出现"切换了没反应"或者"切完显示不全"：
     *   1. 旧页面还留在缓存里 → 先清缓存，并临时用"不读缓存"模式加载；
     *   2. 同一个网址要重新发起请求才生效 → 用 loadUrl 而不是 reload；
     *   3. 很多网站的网址本身带 m. / wap. / 3g. 这类手机版标记，
     *      就算换了标识，打开的还是手机版页面 → 顺便把网址也换成电脑版；
     *   4. **屏幕方向要变的时候，必须等转完再加载**：转屏动画期间加载，
     *      WebView 会按旧方向的宽度算缩放（比如还按横屏 754dp 算），
     *      转成竖屏后比例就错了——页面被放大、右边被裁掉，看着就是"显示不全"。
     */
    private void reloadForModeChange() {
        String url = lastUrl;
        if (url == null || url.isEmpty()) {
            url = webView.getUrl();
        }

        // 先把显示方式（横屏、缩放、浏览器标识）换成新的
        applyDisplayMode();

        // 清掉网页缓存，避免继续用之前那份手机版页面
        webView.clearCache(true);
        webView.clearHistory();

        if (url == null || url.isEmpty()) {
            webView.reload();
            return;
        }

        // 切换到电脑版时，尝试把网址里的手机版标记换成电脑版
        if (prefs.isDesktopMode()) {
            url = toDesktopUrl(url);
        }

        // 屏幕还要转（竖屏↔横屏）：先挂起，等 onConfigurationChanged 里再加载
        int current = getResources().getConfiguration().orientation;
        int target = prefs.isDesktopMode()
                ? Configuration.ORIENTATION_LANDSCAPE
                : Configuration.ORIENTATION_PORTRAIT;
        if (current != target) {
            pendingModeUrl = url;
            // 兜底：万一系统没触发旋转（比如用户锁了方向），到点也得把页面加载出来
            webView.postDelayed(this::flushPendingModeLoad, 900);
            return;
        }

        loadForMode(url);
    }

    /** 真正按当前模式加载页面（强制不读缓存，加载完恢复） */
    private void loadForMode(String url) {
        if (webView == null || url == null) {
            return;
        }
        webView.getSettings().setCacheMode(WebSettings.LOAD_NO_CACHE);
        needRestoreCache = true;
        // 切到电脑版：和首屏一样先藏起来，等按电脑宽度排好版再显示，
        // 否则会先闪一下"手机宽度的小页面"
        if (prefs.isDesktopMode()) {
            DesktopFit.applyInitialScale(webView);
            firstPaintPending = true;
            webView.setAlpha(0f);
        } else {
            revealWebViewNow();
        }
        webView.loadUrl(url);
    }

    /** 转屏完成后把挂起的加载补上 */
    private void flushPendingModeLoad() {
        String url = pendingModeUrl;
        pendingModeUrl = null;
        if (url == null || webView == null) {
            return;
        }
        loadForMode(url);
    }

    /**
     * 把手机版网址换成对应的电脑版网址。
     *
     * 例如：
     *   m.baidu.com   → www.baidu.com
     *   m.163.com     → www.163.com
     *   wap.xxx.com   → www.xxx.com
     *
     * 只处理常见的这几种前缀，其它网址原样返回。
     */
    private String toDesktopUrl(String url) {
        try {
            Uri uri = Uri.parse(url);
            String host = uri.getHost();
            if (host == null || !host.contains(".")) {
                return url;
            }
            // 按顺序尝试这些手机版前缀
            String[] mobilePrefixes = {"m.", "wap.", "3g.", "m2.", "mobile."};
            for (String prefix : mobilePrefixes) {
                if (host.startsWith(prefix)) {
                    String newHost = "www." + host.substring(prefix.length());
                    return uri.buildUpon().authority(newHost).build().toString();
                }
            }
            // 形如 xxx.m.baidu.com 这种二级手机域名，也换掉
            int firstDot = host.indexOf('.');
            if (firstDot > 0) {
                String secondPart = host.substring(firstDot + 1);
                for (String prefix : mobilePrefixes) {
                    if (secondPart.startsWith(prefix)) {
                        String newHost = host.substring(0, firstDot + 1) + "www."
                                + secondPart.substring(prefix.length());
                        return uri.buildUpon().authority(newHost).build().toString();
                    }
                }
            }
        } catch (Exception ignored) {
            // 网址解析失败就用原地址
        }
        return url;
    }

    /**
     * 设置悬浮球按钮的交互：
     *   - 轻轻点一下 → 弹出"三个点"菜单；
     *   - 按住拖动 → 跟着手指走，可以拖到屏幕任意一边；
     *   - 松手 → 自动吸附到左边或右边（离哪边近就靠哪边），并记住位置。
     *
     * 用 OnTouchListener 而不是 OnClickListener，是为了能同时处理"点击"和"拖动"两种手势。
     */
    private void setupFloatButton() {
        floatButton.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        // 记住手指按下的位置和按钮当时的位置
                        floatDownX = event.getRawX();
                        floatDownY = event.getRawY();
                        floatStartX = v.getX();
                        floatStartY = v.getY();
                        floatMoved = false;
                        // 先把上一次"吸附到边上"的动画停掉，
                        // 否则动画还在跑的时候按住按钮，位置会打架
                        v.animate().cancel();
                        // 拖动期间把按钮提到最上层，避免被网页内容盖住
                        v.bringToFront();
                        return true;

                    case MotionEvent.ACTION_MOVE:
                        // 手指移动了多少
                        float dx = event.getRawX() - floatDownX;
                        float dy = event.getRawY() - floatDownY;
                        // 超过这个距离就算"拖动"，不再当作点击
                        if (Math.abs(dx) > TOUCH_SLOP || Math.abs(dy) > TOUCH_SLOP) {
                            floatMoved = true;
                        }
                        if (floatMoved) {
                            // 跟着手指走，同时限制在屏幕范围内
                            v.setX(clampX(floatStartX + dx));
                            v.setY(clampY(floatStartY + dy));
                        }
                        return true;

                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (floatMoved) {
                            // 松手了：吸附到最近的边，并保存位置
                            snapToEdge(v);
                        } else {
                            // 没怎么移动 → 当作点击，弹出菜单
                            showBrowserMenu(v);
                        }
                        return true;

                    default:
                        return false;
                }
            }
        });
    }

    /**
     * 把悬浮球的横向位置限制在屏幕内。
     * 左边要避开刘海/挖孔，右边同理。
     */
    private float clampX(float x) {
        float minX = floatSafeLeft;
        float maxX = browserContent.getWidth() - floatButton.getWidth() - floatSafeRight;
        if (maxX < minX) {
            maxX = minX;
        }
        if (x < minX) {
            return minX;
        }
        if (x > maxX) {
            return maxX;
        }
        return x;
    }

    /** 把悬浮球的纵向位置限制在屏幕内 */
    private float clampY(float y) {
        float minY = floatSafeTop;
        float maxY = browserContent.getHeight() - floatButton.getHeight() - floatSafeBottom;
        if (maxY < minY) {
            maxY = minY;
        }
        if (y < minY) {
            return minY;
        }
        if (y > maxY) {
            return maxY;
        }
        return y;
    }

    /**
     * 松手后把按钮吸附到左边缘或右边缘。
     *
     * 关键：用「手指最后落在屏幕的哪一半」来判断吸哪边，
     * 而不是用按钮当前的位置——这样从右边一路拖到左边，
     * 一定会吸到左边，不会又弹回右边。
     */
    private void snapToEdge(View v) {
        // 手指松开时的横坐标（相对于屏幕），用来判断在哪一半
        float fingerX = floatDownX + (v.getX() - floatStartX);
        float half = browserContent.getWidth() / 2f;
        int side = fingerX < half ? 0 : 1;

        int margin = Rows.dp(this, 12);
        // 左边要避开刘海，右边同理
        float targetX = (side == 0)
                ? floatSafeLeft + margin
                : browserContent.getWidth() - v.getWidth() - floatSafeRight - margin;
        float targetY = clampY(v.getY());

        // 用动画滑过去，看起来更顺滑。
        // 注意：这里动画的是 translationX（相对基准位置的偏移），
        // 不是 getX/setX，所以要先把目标位置换算成偏移量。
        float baseX = v.getLeft();   // 按钮在布局里的基准横坐标
        float baseY = v.getTop();

        v.animate()
                .translationX(targetX - baseX)
                .translationY(targetY - baseY)
                .setDuration(180)
                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                .start();

        // 记住位置：靠哪一边 + 纵向比例
        prefs.setFloatSide(side);
        float maxY = browserContent.getHeight() - v.getHeight()
                - floatSafeTop - floatSafeBottom;
        float usableTop = floatSafeTop;
        float usableHeight = browserContent.getHeight() - floatSafeTop - floatSafeBottom;
        if (usableHeight > 0) {
            prefs.setFloatYRatio((targetY - usableTop) / usableHeight);
        } else {
            prefs.setFloatYRatio(0.88f);
        }
    }

    /**
     * 按上次保存的位置，把悬浮球摆回原处。
     */
    private void restoreFloatPosition() {
        if (floatButton == null || browserContent == null) {
            return;
        }
        // 等布局完成后再摆，浏览器内容这时才有宽高
        browserContent.post(new Runnable() {
            @Override
            public void run() {
                int side = prefs.getFloatSide();
                int margin = Rows.dp(BrowserActivity.this, 12);
                float x = (side == 0)
                        ? floatSafeLeft + margin
                        : browserContent.getWidth() - floatButton.getWidth()
                        - floatSafeRight - margin;
                float usableHeight = browserContent.getHeight()
                        - floatSafeTop - floatSafeBottom;
                float y = floatSafeTop + usableHeight * prefs.getFloatYRatio();
                floatButton.setX(x);
                floatButton.setY(clampY(y));
                // 位置摆好后再显示出来，避免刚打开时闪一下。
                // 这里必须再问一次设置：这个回调在 onResume 之后才执行，
                // 之前无条件设成"显示"，会把 onResume 里按设置隐藏的结果
                // 又覆盖掉（电脑版横屏下悬浮球关不掉就是这个原因）。
                if (prefs.isFloatButtonShown()) {
                    floatButton.setVisibility(View.VISIBLE);
                }
            }
        });
    }

    /**
     * 「⋮」菜单的统一入口（顶栏三个点和右下角悬浮球都走这里）。
     *
     * 两种模式下的菜单长得不一样：
     *   非全屏：顶栏本来就有网址栏，用系统的 PopupMenu 列动作就够了；
     *   全屏：顶栏整行被藏起来，用户既看不到当前网址、也没法输入新网址，
     *        所以这里自己排一个面板，最上面就是一条网址栏。
     */
    private void showBrowserMenu(View anchor) {
        if (prefs.isFullscreenMode()) {
            showFullscreenMenu();
        } else {
            showPopupBrowserMenu(anchor);
        }
    }

    /**
     * 普通（非全屏）模式的菜单：系统 PopupMenu。
     * 里面放的是浏览网页时最常用的几个动作：
     * 后退、前进、刷新、切换电脑版/手机版、设为快捷入口。
     */
    private void showPopupBrowserMenu(View anchor) {
        PopupMenu pm = new PopupMenu(this, anchor);

        // 后退：没有上一页时置灰（变灰表示点不了）
        android.view.MenuItem back = pm.getMenu().add("后退");
        back.setEnabled(webView.canGoBack());

        // 前进：没有下一页时置灰
        android.view.MenuItem forward = pm.getMenu().add("前进");
        forward.setEnabled(webView.canGoForward());

        pm.getMenu().add("刷新");

        // 一键返回搜索首页
        pm.getMenu().add("返回首页");

        // 电脑版 / 手机版切换：菜单上直接显示"点了会变成什么"
        pm.getMenu().add(prefs.isDesktopMode() ? "切换到手机版" : "切换到电脑版");

        // v1.0.42：复制模式只在电脑模式下才有（手机模式触摸全归网页，不需要这层手势）
        if (prefs.isDesktopMode()) {
            pm.getMenu().add(prefs.isDeskCopyMode() ? "关闭复制模式" : "开启复制模式");
        }

        // 分享网页：把当前网址发给微信好友、QQ 好友等
        pm.getMenu().add("分享网页");

        // 设为快捷入口
        pm.getMenu().add("设为快捷入口");

        // 忘掉这个网站存过的账号密码
        pm.getMenu().add("清除本站账号密码");

        pm.setOnMenuItemClickListener(item -> {
            runMenuAction(String.valueOf(item.getTitle()));
            return true;
        });
        pm.show();
    }

    /**
     * 全屏模式下的「⋮」面板：网址栏 + 菜单动作。
     *
     * 全屏模式会把顶部工具条（后退 / 网址 / 三个点那一行）整行藏掉，
     * 网页是大了，但用户看不到网址、也没法输入新网址。
     * 所以这里自己画一个面板：
     *   第一行是网址栏（点一下全选，可以直接改，也可以复制），右边是「前往」；
     *   下面接原来菜单里的那些动作，最后是「退出全屏」。
     * 非全屏模式不用这套（顶栏已经有网址栏了）。
     */
    private void showFullscreenMenu() {
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        // 横屏时屏幕高度只有 390dp 左右，行高和字号都要收一收，
        // 否则「退出全屏」会被挤到屏幕外，用户点不到。
        boolean landscape = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        final int rowH = dp(landscape ? 38 : 44);
        final int rowTextSize = landscape ? 14 : 15;
        final int urlH = dp(landscape ? 34 : 38);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_dialog);
        card.setPadding(0, dp(landscape ? 8 : 12), 0, dp(landscape ? 6 : 8));

        // ---------- 网址栏 ----------
        LinearLayout urlRow = new LinearLayout(this);
        urlRow.setOrientation(LinearLayout.HORIZONTAL);
        urlRow.setGravity(Gravity.CENTER_VERTICAL);
        urlRow.setPadding(dp(12), 0, dp(12), dp(landscape ? 8 : 12));

        final EditText et = new EditText(this);
        String curUrl = webView.getUrl();
        et.setText(curUrl == null ? "" : curUrl);
        // 光标放在开头：长网址一眼看到域名，而不是尾巴
        et.setSelection(0);
        et.setSingleLine(true);
        et.setSelectAllOnFocus(true);
        et.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        et.setImeOptions(EditorInfo.IME_ACTION_GO);
        et.setTextSize(13);
        et.setTextColor(ContextCompat.getColor(this, R.color.text));
        et.setHintTextColor(ContextCompat.getColor(this, R.color.hint));
        et.setHint("输入网址");
        et.setBackgroundResource(R.drawable.bg_input);
        et.setPadding(dp(12), 0, dp(12), 0);
        urlRow.addView(et, new LinearLayout.LayoutParams(0, urlH, 1f));

        TextView btnGo = new TextView(this);
        btnGo.setText("前往");
        btnGo.setTextSize(13);
        btnGo.setTextColor(ContextCompat.getColor(this, R.color.white));
        btnGo.setGravity(Gravity.CENTER);
        btnGo.setBackgroundResource(R.drawable.bg_search_btn);
        LinearLayout.LayoutParams goLp = new LinearLayout.LayoutParams(dp(54), urlH);
        goLp.leftMargin = dp(8);
        urlRow.addView(btnGo, goLp);

        // 回车 / 键盘上的「前往」也直接打开
        Runnable go = () -> {
            String text = et.getText().toString().trim();
            dialog.dismiss();
            if (!text.isEmpty()) {
                openUrlFromBar(text);
            }
        };
        btnGo.setOnClickListener(v -> go.run());
        et.setOnEditorActionListener((v, actionId, event) -> {
            boolean isGo = actionId == EditorInfo.IME_ACTION_GO
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER);
            if (isGo) {
                go.run();
                return true;
            }
            return false;
        });

        card.addView(urlRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(menuDivider());

        // ---------- 菜单动作 ----------
        addMenuRow(card, dialog, "后退", webView.canGoBack(), rowH, rowTextSize);
        addMenuRow(card, dialog, "前进", webView.canGoForward(), rowH, rowTextSize);
        addMenuRow(card, dialog, "刷新", true, rowH, rowTextSize);
        addMenuRow(card, dialog, "返回首页", true, rowH, rowTextSize);
        addMenuRow(card, dialog,
                prefs.isDesktopMode() ? "切换到手机版" : "切换到电脑版", true, rowH, rowTextSize);
        // v1.0.42：复制模式只在电脑模式下才有（手机模式触摸全归网页，不需要这层手势）
        if (prefs.isDesktopMode()) {
            addMenuRow(card, dialog,
                    prefs.isDeskCopyMode() ? "关闭复制模式" : "开启复制模式", true, rowH, rowTextSize);
        }
        addMenuRow(card, dialog, "分享网页", true, rowH, rowTextSize);
        addMenuRow(card, dialog, "设为快捷入口", true, rowH, rowTextSize);
        addMenuRow(card, dialog, "清除本站账号密码", true, rowH, rowTextSize);
        card.addView(menuDivider());
        addMenuRow(card, dialog, "退出全屏", true, rowH, rowTextSize);

        // 内容可能比屏幕高（横屏尤其明显），套一层滚动，保证每一项都点得到
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.addView(card, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        dialog.setContentView(sv);
        dialog.setCanceledOnTouchOutside(true);
        dialog.show();

        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            // 不要一弹出就顶起键盘，横屏时会把菜单挤没
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            int screenW = getResources().getDisplayMetrics().widthPixels;
            int screenH = getResources().getDisplayMetrics().heightPixels;
            int width = Math.min(dp(360), (int) (screenW * 0.92f));
            // 高度按内容实测，但不超过屏幕的 88%（超了就由 ScrollView 滚动）
            int maxH = (int) (screenH * 0.92f);
            sv.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST));
            int height = Math.min(sv.getMeasuredHeight(), maxH);
            w.setLayout(width, height);
        }
        et.clearFocus();
    }

    /** 全屏面板里的一行菜单项 */
    private void addMenuRow(LinearLayout parent, Dialog dialog, String title,
                            boolean enabled, int rowHeight, int textSize) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextSize(textSize);
        tv.setTextColor(ContextCompat.getColor(this,
                enabled ? R.color.text : R.color.icon_gray));
        tv.setGravity(Gravity.CENTER_VERTICAL);
        tv.setPadding(dp(18), 0, dp(18), 0);
        tv.setBackgroundResource(R.drawable.bg_ripple);
        tv.setEnabled(enabled);
        tv.setOnClickListener(v -> {
            dialog.dismiss();
            runMenuAction(title);
        });
        parent.addView(tv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, rowHeight));
    }

    /** 面板里的一条细分隔线 */
    private View menuDivider() {
        View line = new View(this);
        line.setBackgroundColor(ContextCompat.getColor(this, R.color.border));
        line.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        return line;
    }

    /**
     * 菜单动作的统一处理。
     *
     * 非全屏的 PopupMenu 和全屏的自绘面板都调这里，
     * 免得两边各写一份、改一处漏一处。
     */
    private void runMenuAction(String title) {
        if ("后退".equals(title)) {
            // 再判断一次，防止菜单弹出后页面情况变了
            if (webView.canGoBack()) {
                webView.goBack();
            }
        } else if ("前进".equals(title)) {
            if (webView.canGoForward()) {
                webView.goForward();
            }
        } else if ("刷新".equals(title)) {
            webView.reload();
        } else if ("返回首页".equals(title)) {
            backToHome();
        } else if ("切换到手机版".equals(title) || "切换到电脑版".equals(title)) {
            toggleDesktopMode();
        } else if ("开启复制模式".equals(title)) {
            setDeskCopyMode(true);
        } else if ("关闭复制模式".equals(title)) {
            setDeskCopyMode(false);
        } else if ("设为快捷入口".equals(title)) {
            addCurrentPageAsQuickEntry();
        } else if ("分享网页".equals(title)) {
            shareCurrentPage();
        } else if ("清除本站账号密码".equals(title)) {
            clearSiteLogin();
        } else if ("退出全屏".equals(title)) {
            prefs.setFullscreenMode(false);
            applyFullscreenMode();
            Toast.makeText(this, "已退出全屏", Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 分享当前网页：标题 + 网址一起发出去。
     * 微信、QQ 收到后是可点的文字，发给好友或群都行。
     */
    private void shareCurrentPage() {
        String url = webView.getUrl();
        if (url == null || url.trim().isEmpty()) {
            Toast.makeText(this, "当前页面还没有网址", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!ShareUtils.sharePage(this, url, webView.getTitle())) {
            Toast.makeText(this, "手机上没有可以接收分享的应用", Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 清除当前网站保存的账号密码手机号。
     * 按「当前页面主机名」清：同名站点不同页面共用一套，清了就都不会再自动填。
     */
    private void clearSiteLogin() {
        String host = FormBook.hostOf(webView.getUrl());
        if (host.isEmpty()) {
            Toast.makeText(this, "当前页面还没有网址", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!FormBook.has(this, host)) {
            Toast.makeText(this, "本站还没有保存过账号密码", Toast.LENGTH_SHORT).show();
            return;
        }
        QCDialog.confirm(this, "清除登录信息",
                "清掉 " + host + " 保存的账号、密码和手机号？",
                "清除", "取消",
                () -> {
                    FormBook.clear(this, host);
                    Toast.makeText(this, "已清除本站的登录信息", Toast.LENGTH_SHORT).show();
                }, null);
    }

    /**
     * 一键切换电脑版 / 手机版。
     *
     * 改完设置后会发一个广播，本页收到广播就会重新加载当前页面，
     * 所以切完马上生效，不用手动刷新。
     */
    private void toggleDesktopMode() {
        boolean toDesktop = !prefs.isDesktopMode();
        prefs.setDesktopMode(toDesktop);
        // 切回手机版时顺手把「复制模式」关掉：手机版触摸全归网页，不需要它；
        // 留在开着的话，下次再切回电脑版一上来就是橙色箭头，容易让人摸不着头脑。
        if (!toDesktop && prefs.isDeskCopyMode()) {
            prefs.setDeskCopyMode(false);
            if (deskMouse != null) {
                deskMouse.setCopyMode(false);
            }
        }
        Toast.makeText(this,
                toDesktop ? "已切换到电脑版（横屏）" : "已切换到手机版（竖屏）",
                Toast.LENGTH_SHORT).show();
    }

    /**
     * 开关电脑模式的「复制模式」（v1.0.42，功能菜单里的那两项）。
     *
     * 默认关：触控板就是普通鼠标，拖动只移光标，不会选字、不会误复制。
     * 开启后：光标变橙色；单击松开在光标处放下橙色起点（不再点网页），
     *        再按住拖动就能拉出选区，松手自动把选中的文字复制进剪贴板。
     */
    private void setDeskCopyMode(boolean on) {
        prefs.setDeskCopyMode(on);
        if (deskMouse != null) {
            deskMouse.setCopyMode(on);
        }
        Toast.makeText(this,
                on ? "复制模式已开启：先点一下定起点，再按住拖动选字，松手复制"
                        : "复制模式已关闭",
                on ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show();
    }

    /**
     * 把当前网页加进首页的"快捷入口"（和小程序是同一份数据）。
     *
     * 弹窗里默认填上网页标题，用户可以改成自己喜欢的名字。
     */
    private void addCurrentPageAsQuickEntry() {
        final String url = webView.getUrl();
        if (url == null || url.trim().isEmpty()) {
            QCDialog.alert(this, "无法添加", "当前页面还没有网址。", "知道了", null);
            return;
        }
        // 网页标题当默认名字；没有标题就用网址
        String title = webView.getTitle();
        if (title == null || title.trim().isEmpty()) {
            title = url;
        }

        QCDialog.input(this, "设为快捷入口",
                "把这个网址保存到首页快捷入口里，之后一点就能打开。",
                title, "保存", "取消",
                name -> {
                    String finalName = (name == null || name.trim().isEmpty()) ? url : name.trim();
                    prefs.addMiniApp(finalName, url);
                    Toast.makeText(this, "已添加到快捷入口", Toast.LENGTH_SHORT).show();
                },
                null);
    }

    /**
     * 按设置里保存的偏好，更新悬浮球的显示状态和透明度。
     */
    private void applyFloatButtonStyle() {
        if (floatButton == null) {
            return;
        }
        // 显示开关
        floatButton.setVisibility(prefs.isFloatButtonShown() ? View.VISIBLE : View.GONE);

        // 透明度：设置里 0~100，对应 0.0~1.0
        floatButton.setAlpha(prefs.getFloatAlpha() / 100f);
    }

    /**
     * 按设置里的开关应用「全屏模式」。
     *
     * 开启时隐藏顶部的网址工具条（后退 / 网址 / 三个点那一行），
     * 网页铺满整个屏幕；隐藏或显示之后要重新触发一次安全区排版，
     * 网页区域才会重新让出（或收回）刘海、挖孔的位置。
     */
    private void applyFullscreenMode() {
        if (topBar == null) {
            return;
        }
        boolean fullscreen = prefs.isFullscreenMode();
        topBar.setVisibility(fullscreen ? View.GONE : View.VISIBLE);
        View root = findViewById(R.id.browser_root);
        if (root != null) {
            ViewCompat.requestApplyInsets(root);
        }
    }

    // ============================================================
    //  加载看门狗（v1.0.36）：卡在某个进度时的兜底
    // ============================================================

    /** 开始一次主文档加载：重置进度、开始计时 */
    private void beginLoadWatch() {
        pageLoading = true;
        lastProgress = 0;
        shownProgress = -1;
        loadStartedAt = SystemClock.uptimeMillis();
        progress.setIndeterminate(false);
        progress.setProgress(0);
        progress.setVisibility(View.VISIBLE);
        loadHandler.removeCallbacks(loadTimeout);
        loadHandler.postDelayed(loadTimeout, LOAD_TIMEOUT_MS);
    }

    /** 加载正常结束（或已判定失败）：收掉进度条、停止计时 */
    private void endLoadWatch() {
        pageLoading = false;
        loadHandler.removeCallbacks(loadTimeout);
        progress.setIndeterminate(false);
        progress.setVisibility(View.GONE);
    }

    /**
     * 进度更新。
     *
     * 内核在加载过程中会非常密集地回调（有时几十毫秒一次），
     * 每次 setProgress 都要重绘那条进度条；页面此刻正在首屏渲染，
     * 这点无谓的重绘会直接拖慢第一眼的响应。所以只有进度变化超过 2%
     * 才真正更新一次，视觉上看不出差别。
     */
    private void trackProgress(int newProgress) {
        lastProgress = newProgress;
        if (newProgress >= 100) {
            endLoadWatch();
            return;
        }
        if (!pageLoading) {
            // 有些页面（SPA、锚点跳转）不会再触发 onPageStarted，但进度还会回调，
            // 这里补上"加载中"的状态，进度条不会永远藏着
            beginLoadWatch();
        }
        if (shownProgress < 0 || Math.abs(newProgress - shownProgress) >= 2) {
            shownProgress = newProgress;
            progress.setIndeterminate(false);
            progress.setProgress(newProgress);
            progress.setVisibility(View.VISIBLE);
        }
    }

    /**
     * 超时检查：25 秒还没加载完，就认为这次打开失败了。
     *
     * 分两种情况：
     *   - 进度已经过 60%（内容基本出来了）：只把进度条收掉、轻提示一句，
     *     不盖错误页——用户这时已经能看页面了，贸然盖一层反而更烦；
     *   - 仍然停在很低的位置（白屏）：说明主文档根本没下来，显示错误页，
     *     让用户能点「重新加载」。
     */
    private final Runnable loadTimeout = new Runnable() {
        @Override
        public void run() {
            if (!pageLoading || isFinishing() || isDestroyed()) {
                return;
            }
            long elapsed = SystemClock.uptimeMillis() - loadStartedAt;
            if (elapsed < LOAD_TIMEOUT_MS) {
                // 中途又被 beginLoadWatch 重置过，按新的起点重新等
                loadHandler.postDelayed(this, LOAD_TIMEOUT_MS - elapsed);
                return;
            }
            pageLoading = false;
            progress.setVisibility(View.GONE);
            if (lastProgress >= 60) {
                // 页面大体已经能看了，别遮住它
                revealWebViewNow();
                Toast.makeText(BrowserActivity.this,
                        "网络较慢，页面还没完全加载完，可以稍等或刷新试试",
                        Toast.LENGTH_LONG).show();
            } else {
                showError("打开超时（已等待 25 秒）。可能是网络慢、网站无响应，"
                        + "或这个网址需要更长时间");
            }
        }
    };

    /**
     * 把内核的网络错误码翻译成用户能看懂的话。
     * 之前直接把 error.getDescription() 丢给用户，是一串英文（net::ERR_...），
     * 看着像程序崩溃信息。
     */
    private String describeNetError(WebResourceError error) {
        if (error == null) {
            return "无法打开这个网页";
        }
        switch (error.getErrorCode()) {
            case WebViewClient.ERROR_HOST_LOOKUP:
                return "找不到这个网站（域名解析失败）。请检查网址是否写对、网络是否正常";
            case WebViewClient.ERROR_CONNECT:
                return "连接不上服务器。网站可能暂时不可用，或当前网络限制了它";
            case WebViewClient.ERROR_TIMEOUT:
                return "连接超时。网络太慢或网站没有响应";
            case WebViewClient.ERROR_FAILED_SSL_HANDSHAKE:
                return "和网站的安全连接建立失败（证书或加密协议不兼容）";
            case WebViewClient.ERROR_UNSUPPORTED_SCHEME:
                return "这个链接的类型青橙不认识，无法打开";
            case WebViewClient.ERROR_BAD_URL:
                return "网址格式不对，无法打开";
            case WebViewClient.ERROR_FILE_NOT_FOUND:
                return "服务器上找不到这个页面";
            case WebViewClient.ERROR_TOO_MANY_REQUESTS:
                return "请求太频繁，被网站暂时拒绝了，请稍后再试";
            case WebViewClient.ERROR_UNSAFE_RESOURCE:
                return "网站包含不安全的资源，已被拦截";
            default:
                String desc = String.valueOf(error.getDescription());
                return desc.isEmpty() ? "无法打开这个网页" : desc;
        }
    }

    /** 把 SSL 错误翻译成用户能看懂的话 */
    private String describeSslError(SslError error) {
        if (error == null) {
            return "这个网站的安全证书有问题。";
        }
        switch (error.getPrimaryError()) {
            case SslError.SSL_EXPIRED:
                return "这个网站的证书已经过期。";
            case SslError.SSL_NOTYETVALID:
                return "这个网站的证书还没生效（也可能是手机时间不准）。";
            case SslError.SSL_IDMISMATCH:
                return "证书上的域名和这个网址不一致。";
            case SslError.SSL_UNTRUSTED:
                return "证书不是受信任的机构签发的（常见于自建网站、学校/单位内网）。";
            case SslError.SSL_DATE_INVALID:
                return "证书的日期无效，请检查手机的系统时间是否正确。";
            case SslError.SSL_INVALID:
                return "证书内容有错误，无法验证。";
            default:
                return "无法验证这个网站的安全证书。";
        }
    }

    // ============================================================
    //  自定义错误页
    // ============================================================

    /** 用 App 自己的页面告诉用户"打不开"，替代 WebView 自带的错误页 */
    private void showError(String reason) {
        loadHandler.removeCallbacks(loadTimeout);
        pageLoading = false;
        progress.setIndeterminate(false);
        progress.setVisibility(View.GONE);
        // 打不开就别把网页藏着（首屏门控），否则错误页下面是一片空白
        revealWebViewNow();
        StringBuilder sb = new StringBuilder();
        sb.append(reason == null ? "加载失败" : reason);
        if (!lastUrl.isEmpty()) {
            sb.append("\n").append(lastUrl);
        }
        sb.append("\n\n可以点下面的「重新加载」再试一次");
        tvErrorDesc.setText(sb.toString());
        errorPanel.setVisibility(View.VISIBLE);
    }

    // ============================================================
    //  下载与安装
    // ============================================================

    /**
     * 网页里点了下载链接就走这里。
     *
     * 文件名按这个顺序挑，越靠前越可信：
     *   1. 网页 <a download="青橙浏览器-v1.0.4.apk"> 上写的名字——
     *      官网那种"地址是英文、显示是中文"的链接，中文名只在这里有；
     *   2. 服务器响应头 Content-Disposition 里的名字；
     *   3. 下载网址的最后一段（实在没有才用，经常是英文或拼音）。
     */
    private void startDownload(String url, String userAgent, String contentDisposition, String mimeType) {
        if (url == null) {
            return;
        }

        // blob:/data: 开头的链接（网页用 JS 现生成的图片、文件）没有真实网址，
        // 系统下载器下不了。改走"网页里读出内容 → App 直接写文件"的方式保存，
        // 之前版本在这里弹"这种类型的链接不支持直接下载"，导致图片存不了。
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            saveSpecialLink(url, takeLinkName(url));
            return;
        }
        // v1.1.0 安全整改：交给系统下载器的地址只允许 http / https，
        // file://、content://、javascript: 等其它协议一律不处理
        if (!UrlSafety.isHttpOrHttps(url)) {
            return;
        }

        // 网页 <a download="名字"> 给的文件名（取出来就从表里删了，所以只取一次）
        String linkName = takeLinkName(url);
        String wanted = parseFileName(linkName, contentDisposition, url, mimeType);

        // 这是不是"用户明确点了下载"：
        //   网页给链接写了 download 属性，或者服务器标了 Content-Disposition: attachment。
        //   这种就是真下载，直接进下载管理。
        boolean explicitDownload = linkName != null
                || (contentDisposition != null
                && contentDisposition.toLowerCase(Locale.ROOT).contains("attachment"));

        // 其它情况（普通链接指向一个 PDF / 图片 / Word……）：
        // 先在青橙里预览，看完点返回就回到网页；
        // 真要保存，在预览页点右上角「下载」，那一步才进下载管理。
        if (!explicitDownload
                && (url.startsWith("http://") || url.startsWith("https://"))
                && Previewer.isPreviewable(mimeType, FileOpener.extensionOf(wanted))) {
            startPreview(url, wanted, mimeType, userAgent);
            return;
        }

        enqueueDownload(url, userAgent, mimeType, wanted);
    }

    /** 把文件交给系统下载器（进「下载管理」） */
    private void enqueueDownload(String url, String userAgent, String mimeType, String wanted) {
        PendingJob job = new PendingJob();
        job.url = url;
        job.ua = userAgent;
        job.mime = mimeType;
        job.name = availableName(wanted);
        enqueue(job);
    }

    // ============================================================
    //  预览（v1.0.28）：先在 App 里看，不落下载管理
    // ============================================================

    /**
     * 抓下来在青橙里预览。
     *
     * 整个过程只写 App 缓存目录，不碰系统「下载」目录、也不记下载记录——
     * 所以「下载管理」里不会出现"只是看了一眼"的文件。
     * 抓不下来（需要登录、跨域、文件太大）就退回普通下载，不能让用户点了没反应。
     */
    private void startPreview(final String url, final String name,
                              final String mime, final String userAgent) {
        final String ua = (userAgent != null && !userAgent.isEmpty())
                ? userAgent : webView.getSettings().getUserAgentString();
        // Cookie 要在主线程取（CookieManager 是同步接口，放后台线程容易踩坑）
        final String cookie = CookieManager.getInstance().getCookie(url);
        final String referer = lastUrl;

        Toast.makeText(this, "正在打开预览…", Toast.LENGTH_SHORT).show();
        showPreviewBusy(true);
        new Thread(() -> {
            File file = Previewer.fetch(this, url, name, ua, cookie, referer);
            runOnUiThread(() -> {
                showPreviewBusy(false);
                if (file == null || !file.exists()) {
                    Toast.makeText(this, "预览失败，改为下载", Toast.LENGTH_SHORT).show();
                    enqueueDownload(url, ua, mime, name);
                    return;
                }
                openPreview(file, name, mime);
            });
        }, "qc-preview").start();
    }

    /** 用文件查看页打开抓下来的副本（带返回、带「下载」按钮） */
    private void openPreview(File file, String name, String mime) {
        try {
            Intent i = new Intent(this, FileActivity.class);
            // 不能先 setData 再 setType：setType 会把 data 清掉（安卓的坑）
            i.setDataAndType(Uri.fromFile(file), mime == null ? "*/*" : mime);
            i.putExtra(FileActivity.EXTRA_PREVIEW, true);
            i.putExtra(FileActivity.EXTRA_DISPLAY_NAME, name);
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "打不开预览：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    /** 预览抓取时的进度提示（用顶部那条进度条，不弹框挡页面） */
    private void showPreviewBusy(boolean busy) {
        if (progress == null || isFinishing() || isDestroyed()) {
            return;
        }
        if (busy) {
            progress.setIndeterminate(true);
            progress.setVisibility(View.VISIBLE);
        } else {
            progress.setIndeterminate(false);
            progress.setProgress(0);
            progress.setVisibility(View.GONE);
        }
    }

    // ============================================================
    //  blob: / data: 链接的保存（v1.0.6）
    // ============================================================

    /**
     * 长按网页时的处理：长按的是图片就保存它。
     *
     * 返回 true 表示"这个长按我处理了"，网页的文字选择等默认行为不触发。
     */
    private boolean handlePageLongPress() {
        WebView.HitTestResult hit = webView.getHitTestResult();
        if (hit == null) {
            return false;
        }
        int type = hit.getType();
        if (type != WebView.HitTestResult.IMAGE_TYPE
                && type != WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
            return false;
        }
        String src = hit.getExtra();
        if (src == null || src.trim().isEmpty()) {
            uiToast("暂时拿不到这张图片的地址，请重试");
            return true;
        }
        if (src.startsWith("blob:") || src.startsWith("data:")) {
            saveSpecialLink(src, null);
        } else if (UrlSafety.isHttpOrHttps(src)) {
            // 普通 http(s) 图片：交给系统下载器，走原来的下载流程
            PendingJob job = new PendingJob();
            job.url = src;
            job.mime = "image/png";   // 只在文件名没有后缀时用来猜名字
            job.name = availableName(parseFileName(null, null, src, "image/png"));
            enqueue(job);
        } else {
            // file:// / content:// 等本地地址不允许通过下载器保存（v1.1.0）
            uiToast("这张图片的地址不支持保存");
        }
        return true;
    }

    /**
     * 电脑模式右键菜单里的「保存这张图片」。
     *
     * 走的是和长按图片同一套保存逻辑：普通 http(s) 图片交给系统下载器，
     * blob:/data: 这类网页现生成的地址先读成 dataURL 再落盘。
     */
    private void deskSaveImageByUrl(String src) {
        if (src == null || src.trim().isEmpty()) {
            uiToast("暂时拿不到这张图片的地址，请重试");
            return;
        }
        if (src.startsWith("blob:") || src.startsWith("data:")) {
            saveSpecialLink(src, null);
        } else if (UrlSafety.isHttpOrHttps(src)) {
            PendingJob job = new PendingJob();
            job.url = src;
            job.mime = "image/png";
            job.name = availableName(parseFileName(null, null, src, "image/png"));
            enqueue(job);
        } else {
            uiToast("这张图片的地址不支持保存");
        }
    }

    /**
     * 保存 blob:/data: 开头的内容。
     *
     * 背景：很多网站（网盘、在线编辑器、公众号等）的"下载/保存"按钮，
     * 是用 JS 在页面里现生成的 blob: 或 data: 链接——这种链接没有真实网址，
     * 系统下载器根本下不了，旧版只能弹"不支持"。
     *
     * 现在的做法：
     *   1. data: 链接本身就是内容，Java 直接解码；
     *   2. blob: 链接只有页面自己能访问，先在网页里用 JS 读成 dataURL，
     *      通过 QCBlob 通道传回 App，再解码写文件。
     *
     * @param name 网页 <a download="…"> 给的文件名（可能为 null）
     */
    private void saveSpecialLink(String url, String name) {
        if (url.startsWith("data:")) {
            Toast.makeText(this, "正在保存，请稍候…", Toast.LENGTH_SHORT).show();
            final String dataUrl = url;
            final String given = name;
            new Thread(() -> {
                Decoded d = decodeDataUrl(dataUrl);
                if (!d.ok) {
                    uiToast(d.error);
                    return;
                }
                String mime = d.mime;
                if (mime == null || mime.isEmpty() || "application/octet-stream".equals(mime)) {
                    mime = sniffMime(d.bytes);
                }
                saveBytesToDownloads(d.bytes, buildSaveName(given, mime), mime);
            }, "qc-data-save").start();
            return;
        }

        // blob: 内容必须在网页里读出来
        Toast.makeText(this, "正在读取内容，请稍候…", Toast.LENGTH_SHORT).show();
        webView.evaluateJavascript(blobFetchJs(url, name), null);
    }

    /** 组装"网页里读取 blob 内容并回传"的 JS 代码 */
    private String blobFetchJs(String url, String name) {
        return "(function(){try{"
                + "var u=" + JSONObject.quote(url) + ";"
                + "var nm=" + JSONObject.quote(name == null ? "" : name) + ";"
                + "var MAX=20*1024*1024;"
                + "fetch(u).then(function(r){return r.blob();}).then(function(b){"
                + "if(b.size>MAX){window.QCBlob.error('内容超过 20 MB，暂不支持这种方式保存');return;}"
                + "var fr=new FileReader();"
                + "fr.onload=function(){try{window.QCBlob.receive(JSON.stringify({name:nm,mime:b.type,data:fr.result}))}catch(e){}};"
                + "fr.onerror=function(){try{window.QCBlob.error('读取内容失败')}catch(e){}};"
                + "fr.readAsDataURL(b);"
                + "}).catch(function(){try{window.QCBlob.error('读取内容失败，网页可能限制了访问')}catch(e){}});"
                + "}catch(e){try{window.QCBlob.error('读取内容失败')}catch(e2){}}})();";
    }

    /** data: 链接的解码结果 */
    private static class Decoded {
        boolean ok;
        String error;
        byte[] bytes;
        String mime;
    }

    /**
     * 把 data:[mime][;base64],内容 解码成字节。
     * 头部没写 mime 时会由调用方按文件头再猜一次。
     */
    private Decoded decodeDataUrl(String dataUrl) {
        Decoded d = new Decoded();
        if (dataUrl.length() > 48 * 1024 * 1024) {
            d.error = "内容超过大小限制，无法保存";
            return d;
        }
        int comma = dataUrl.indexOf(',');
        if (comma < 5) {
            d.error = "内容格式异常，无法保存";
            return d;
        }
        String header = dataUrl.substring(5, comma);
        String payload = dataUrl.substring(comma + 1);
        String mime = header;
        int semi = mime.indexOf(';');
        if (semi >= 0) {
            mime = mime.substring(0, semi);
        }
        boolean base64 = header.toLowerCase(Locale.ROOT).contains(";base64");
        try {
            if (base64) {
                d.bytes = Base64.decode(payload, Base64.DEFAULT);
            } else {
                d.bytes = URLDecoder.decode(payload, "UTF-8").getBytes(StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            d.error = "内容解码失败，无法保存";
            return d;
        }
        if (d.bytes == null || d.bytes.length == 0) {
            d.error = "内容为空，无法保存";
            return d;
        }
        if (mime == null || !mime.contains("/")) {
            mime = sniffMime(d.bytes);
        }
        d.mime = mime;
        d.ok = true;
        return d;
    }

    /** 按文件头猜图片类型（PNG / JPEG / GIF / WebP / BMP） */
    private String sniffMime(byte[] b) {
        if (b == null || b.length < 4) {
            return "application/octet-stream";
        }
        if ((b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return "image/png";
        }
        if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) {
            return "image/jpeg";
        }
        if (b.length >= 6 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F') {
            return "image/gif";
        }
        if (b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
            return "image/webp";
        }
        if (b[0] == 'B' && b[1] == 'M') {
            return "image/bmp";
        }
        return "application/octet-stream";
    }

    /**
     * 生成保存用的文件名。
     * 网页给的名字优先；没有就按类型生成「图片_20261204_221900.png」这类默认名。
     */
    private String buildSaveName(String given, String mime) {
        String name = (given == null) ? "" : given.trim();
        if (name.isEmpty()) {
            boolean image = mime != null && mime.startsWith("image/");
            name = (image ? "图片_" : "文件_") + saveStamp();
        }
        name = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (name.isEmpty()) {
            name = "文件_" + saveStamp();
        }
        if (!name.contains(".")) {
            name = name + extForMime(mime);
        }
        return name;
    }

    /** 按 MIME 类型挑个像样的后缀 */
    private String extForMime(String mime) {
        if (mime == null) {
            return ".bin";
        }
        switch (mime) {
            case "image/png":
                return ".png";
            case "image/jpeg":
            case "image/jpg":
                return ".jpg";
            case "image/gif":
                return ".gif";
            case "image/webp":
                return ".webp";
            case "image/bmp":
                return ".bmp";
            case "image/svg+xml":
                return ".svg";
            default:
                return guessExtension(mime);
        }
    }

    /** 生成「20261204_221900」这样的时间戳，用于默认文件名 */
    private String saveStamp() {
        return new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(new Date());
    }

    /**
     * 把内容写进「下载」目录并记到下载管理。
     * 必须在后台线程调用：
     *   Android 10+ 走 MediaStore.Downloads（无需权限）；
     *   老系统写 App 私有下载目录（同样无需权限）。
     */
    private void saveBytesToDownloads(byte[] data, String name, String mime) {
        String safeMime = (mime == null || mime.isEmpty()) ? "*/*" : mime;
        if (Build.VERSION.SDK_INT >= 29) {
            String attempt = availableName(name);
            for (int i = 0; i < 5; i++) {
                try {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.MediaColumns.DISPLAY_NAME, attempt);
                    values.put(MediaStore.MediaColumns.MIME_TYPE, safeMime);
                    Uri target = getContentResolver().insert(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (target == null) {
                        attempt = nextName(attempt);
                        continue;
                    }
                    OutputStream os = getContentResolver().openOutputStream(target);
                    if (os == null) {
                        attempt = nextName(attempt);
                        continue;
                    }
                    os.write(data);
                    os.close();
                    DownloadStore.addSaved(this, target.toString(), attempt, safeMime);
                    uiToast("已保存到下载目录：" + attempt);
                    return;
                } catch (Exception e) {
                    // 同名冲突等写入失败，换个名字再试
                    attempt = nextName(attempt);
                }
            }
            uiToast("保存失败，请重试");
            return;
        }

        // 安卓 9 及以下：写 App 私有下载目录，不需要存储权限
        try {
            File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (dir == null) {
                uiToast("保存失败：存储不可用");
                return;
            }
            File target = new File(dir, availableName(name));
            FileOutputStream out = new FileOutputStream(target);
            out.write(data);
            out.close();
            DownloadStore.addSaved(this, Uri.fromFile(target).toString(),
                    target.getName(), safeMime);
            uiToast("已保存到下载目录：" + target.getName());
        } catch (Exception e) {
            uiToast("保存失败：" + e.getMessage());
        }
    }

    /** 在 UI 线程弹个轻提示（保存是在后台线程做的） */
    private void uiToast(String msg) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        runOnUiThread(() -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show());
    }

    /** 把下载任务交给系统下载器 */
    private void enqueue(PendingJob job) {
        try {
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(job.url));
            if (job.mime != null) {
                req.setMimeType(job.mime);
            }
            if (job.ua != null) {
                req.addRequestHeader("User-Agent", job.ua);
            }
            // 带上网页的 Cookie，否则很多需要登录才能下的文件会失败
            String cookie = CookieManager.getInstance().getCookie(job.url);
            if (cookie != null) {
                req.addRequestHeader("Cookie", cookie);
            }
            req.setTitle(job.name);
            req.setDescription("青橙浏览器下载");
            // 下载过程中在通知栏显示进度，下载完点通知就能打开
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setAllowedOverMetered(true);
            req.setAllowedOverRoaming(true);

            if (Build.VERSION.SDK_INT >= 29) {
                // 安卓 10 起可以直接写公共的「下载」目录，不需要存储权限
                req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, job.name);
            } else {
                // 老系统写到 App 自己的目录，同样不需要申请存储权限
                req.setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, job.name);
            }

            long id = downloadManager.enqueue(req);
            pendingDownloads.put(id, job);
            // 记一笔「这是青橙自己下的」，下载管理只认这份记录，
            // 别家应用下的文件一概不显示
            DownloadStore.addDownload(this, id, job.name, job.mime, job.url);
            Toast.makeText(this, "开始下载：" + job.name, Toast.LENGTH_SHORT).show();
            // 有下载在跑了，启动看门狗盯着它，暂停太久自动救回
            startDownloadWatchdog();
        } catch (Exception e) {
            QCDialog.alert(this, "下载失败", "无法开始下载：" + e.getMessage(), "知道了", null);
        }
    }

    // ============================================================
    //  下载看门狗：防止下载卡在"暂停中"再也不动
    // ============================================================

    /** 下载开始后启动看门狗（已经在跑就不重复启动） */
    private void startDownloadWatchdog() {
        if (watchdogRunning) {
            return;
        }
        watchdogRunning = true;
        watchdogHandler.postDelayed(watchdogTick, WATCHDOG_INTERVAL);
    }

    /** 页面离开前台时停掉看门狗（下载本身不受影响，回来时会重新启动） */
    private void stopDownloadWatchdog() {
        watchdogHandler.removeCallbacks(watchdogTick);
        watchdogRunning = false;
    }

    /** 看门狗的心跳：有下载在跑就定时检查一遍，全跑完了就自己停下来 */
    private final Runnable watchdogTick = new Runnable() {
        @Override
        public void run() {
            checkStalledDownloads();
            if (!pendingDownloads.isEmpty()) {
                watchdogHandler.postDelayed(this, WATCHDOG_INTERVAL);
            } else {
                watchdogRunning = false;
            }
        }
    };

    /**
     * 检查我们发起的下载里有没有"卡死"的。
     *
     * 只有"暂停 + 连续约 5 分钟没有任何字节进展"才认为卡死——
     * 短暂停顿（网络切换、等重试）系统自己会恢复，不去打扰；
     * "等待网络恢复"这种正常暂停也不会被重启。
     */
    private void checkStalledDownloads() {
        if (pendingDownloads.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<Long, PendingJob>> it = pendingDownloads.entrySet().iterator();
        while (it.hasNext()) {
            long id = it.next().getKey();
            long[] st = queryDownloadState(id);
            if (st == null) {
                // 下载器里已经没有这条记录（被系统清理），清掉跟踪
                it.remove();
                watchdogStall.remove(id);
                watchdogProgress.remove(id);
                continue;
            }
            int status = (int) st[0];
            int reason = (int) st[1];
            long bytes = st[2];

            if (status == DownloadManager.STATUS_SUCCESSFUL
                    || status == DownloadManager.STATUS_FAILED) {
                // 已完成或已失败，等广播回调去处理
                watchdogStall.remove(id);
                watchdogProgress.remove(id);
                continue;
            }
            // "等待网络恢复 / 排队等 WiFi"是正常暂停（比如暂时没网），
            // 网络恢复后系统会自动继续，不重启
            if (status != DownloadManager.STATUS_PAUSED
                    || reason == DownloadManager.PAUSED_WAITING_FOR_NETWORK
                    || reason == DownloadManager.PAUSED_QUEUED_FOR_WIFI) {
                watchdogStall.remove(id);
                watchdogProgress.remove(id);
                continue;
            }

            // 处于暂停状态：记录进度，连续无进展达到阈值才动手
            Long last = watchdogProgress.get(id);
            if (last == null || last.longValue() != bytes) {
                watchdogProgress.put(id, bytes);
                watchdogStall.put(id, 0);
                continue;
            }
            Integer prev = watchdogStall.get(id);
            int stall = (prev == null ? 0 : prev) + 1;
            watchdogStall.put(id, stall);
            if (stall < WATCHDOG_STALL_LIMIT) {
                continue;
            }

            // 卡了很久（约 5 分钟没有任何进展）：撤掉旧任务重新下载
            PendingJob job = pendingDownloads.get(id);
            it.remove();
            watchdogStall.remove(id);
            watchdogProgress.remove(id);
            restartStalledDownload(job, id);
        }
    }

    /**
     * 把卡死的下载撤掉重新开始。
     *
     * 系统下载器没有公开的"从暂停处续传"接口，重新开始只能从头下载，
     * 所以设了次数上限：一个任务最多自动重启 2 次，避免无限重来。
     */
    private void restartStalledDownload(PendingJob job, long oldId) {
        if (job == null) {
            return;
        }
        try {
            downloadManager.remove(oldId);
            DownloadStore.removeDownload(this, oldId);
        } catch (Exception ignored) {
        }
        if (job.attempt >= 2) {
            Toast.makeText(this, "「" + job.name + "」多次暂停未能继续，已停止，请稍后重试",
                    Toast.LENGTH_LONG).show();
            return;
        }
        job.attempt++;
        Toast.makeText(this, "「" + job.name + "」暂停较久，已自动重新开始下载",
                Toast.LENGTH_SHORT).show();
        enqueue(job);
    }

    /** 查一条下载的当前状态：long[]{状态, 原因, 已下载字节数}；查不到返回 null */
    private long[] queryDownloadState(long id) {
        Cursor c = null;
        try {
            c = downloadManager.query(new DownloadManager.Query().setFilterById(id));
            if (c == null || !c.moveToFirst()) {
                return null;
            }
            return new long[]{
                    c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                    c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)),
                    c.getLong(c.getColumnIndexOrThrow(
                            DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))};
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) {
                c.close();
            }
        }
    }

    /** 一次下载任务的参数，失败自动重试时还要用 */
    private static class PendingJob {
        String url;
        String ua;
        String cd;
        String mime;
        String name;
        int attempt;
    }

    /**
     * 挑文件名。
     *
     * @param linkName 网页 <a download="…"> 上写的名字，没有就是 null
     */
    private String parseFileName(String linkName, String contentDisposition, String url, String mimeType) {
        String name = null;

        // 1. 网页自己写的名字最准（中文名一般在这里）
        if (linkName != null && !linkName.trim().isEmpty()) {
            name = linkName.trim();
        }

        // 2. 服务器响应头里给的文件名
        if (name == null && contentDisposition != null) {
            Matcher m = Pattern.compile("filename\\*?=(?:UTF-8'')?\"?([^\";]+)\"?",
                    Pattern.CASE_INSENSITIVE).matcher(contentDisposition);
            if (m.find()) {
                name = decodeFileName(m.group(1));
            }
        }

        // 3. 实在没有就用网址最后一段
        if (name == null || name.trim().isEmpty()) {
            String seg = Uri.parse(url).getLastPathSegment();
            name = (seg == null || seg.isEmpty()) ? ("download_" + System.currentTimeMillis()) : seg;
            name = decodeFileName(name);
        }

        // 去掉文件名里不能用的字符
        name = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (name.isEmpty()) {
            name = "download_" + System.currentTimeMillis();
        }

        // 没有后缀就按类型补一个
        if (!name.contains(".")) {
            name = name + guessExtension(mimeType);
        }
        return name;
    }

    /**
     * 把 %E9%9D%92 这种编码还原成中文。
     * 国内不少站点的文件名是 GBK 编码的，UTF-8 解不出来就再试一次 GBK。
     */
    private String decodeFileName(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        // 去掉两头可能带的引号
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length() - 1);
        }
        // '+' 在文件名里就是加号，不能被当成空格
        String safe = s.replace("+", "%2B");

        String utf8 = percentDecode(safe, "UTF-8");
        if (utf8 != null && utf8.indexOf('\uFFFD') < 0) {
            return utf8;
        }
        String gbk = percentDecode(safe, "GBK");
        return gbk != null ? gbk : s;
    }

    private String percentDecode(String text, String charset) {
        try {
            return URLDecoder.decode(text, charset);
        } catch (Exception e) {
            return null;
        }
    }

    /** 下载目录里已经有同名文件就加个序号，免得系统下载器直接报"文件已存在" */
    private String availableName(String name) {
        if (Build.VERSION.SDK_INT < 29) {
            return name;
        }
        try {
            File f = DownloadStore.publicDownloadFile(name);
            if (f == null || !f.exists()) {
                return name;
            }
            int dot = name.lastIndexOf('.');
            String base = dot > 0 ? name.substring(0, dot) : name;
            String ext = dot > 0 ? name.substring(dot) : "";
            for (int i = 1; i < 100; i++) {
                String candidate = base + " (" + i + ")" + ext;
                File cf = DownloadStore.publicDownloadFile(candidate);
                if (cf != null && !cf.exists()) {
                    return candidate;
                }
            }
        } catch (Exception ignored) {
            // 读不到目录就按原名下，失败了还有自动重试兜着
        }
        return name;
    }

    /** 重名时在名字后面加序号：a.apk → a (2).apk */
    private String nextName(String name) {
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        Matcher m = Pattern.compile("^(.*) \\((\\d+)\\)$").matcher(base);
        int n = 1;
        if (m.find()) {
            base = m.group(1);
            try {
                n = Integer.parseInt(m.group(2));
            } catch (Exception ignored) {
            }
        }
        return base + " (" + (n + 1) + ")" + ext;
    }

    /** 取出网页刚才报过来的文件名（没有就是 null） */
    private String takeLinkName(String url) {
        if (url == null) {
            return null;
        }
        synchronized (linkNames) {
            return linkNames.remove(normalizeUrl(url));
        }
    }

    /** 比较网址时忽略 #锚点 的差别 */
    private String normalizeUrl(String url) {
        if (url == null) {
            return "";
        }
        String s = url.trim();
        int hash = s.indexOf('#');
        return hash >= 0 ? s.substring(0, hash) : s;
    }

    /**
     * 在网页里装一个小钩子：点带 download 属性的链接时，把文件名报给 App。
     * WebView 的下载回调只给网址，拿不到 <a download> 的值，只能这样补。
     */
    private void injectLinkNameHook(WebView view) {
        String js = "(function(){try{"
                + "if(window.__qcDlHook){return;}window.__qcDlHook=1;"
                + "document.addEventListener('click',function(e){"
                + "var el=e.target;while(el&&el.tagName!=='A'){el=el.parentElement;}"
                + "if(!el){return;}"
                + "var n=el.getAttribute('download');"
                + "if(n){try{QCDownload.suggest(el.href,n);}catch(err){}}"
                + "},true);}catch(err){}})();";
        view.evaluateJavascript(js, null);
    }

    /** 网页 → App 的单向通道：只用来收「下载文件名」 */
    private class LinkNameBridge {
        @JavascriptInterface
        public void suggest(String url, String name) {
            if (url == null || name == null) {
                return;
            }
            String clean = name.trim();
            if (clean.isEmpty()) {
                return;
            }
            synchronized (linkNames) {
                if (linkNames.size() > 60) {
                    linkNames.clear();   // 随便翻网页时别让这张表一直变大
                }
                linkNames.put(normalizeUrl(url), clean);
            }
        }
    }

    /**
     * 网页 → App 的内容通道：接收 blob 内容转成的 dataURL。
     * 由 blobFetchJs 注入的代码调用；收到后解码并保存到下载目录。
     */
    private class BlobBridge {

        @JavascriptInterface
        public void receive(String payload) {
            try {
                JSONObject o = new JSONObject(payload);
                final String dataUrl = o.optString("data", "");
                final String given = o.optString("name", "");
                final String blobMime = o.optString("mime", "");
                if (!dataUrl.startsWith("data:")) {
                    uiToast("内容格式异常，无法保存");
                    return;
                }
                new Thread(() -> {
                    Decoded d = decodeDataUrl(dataUrl);
                    if (!d.ok) {
                        uiToast(d.error);
                        return;
                    }
                    // 网页 blob 自报的类型最准；自报不了（或报成二进制）就按文件头猜
                    String mime = blobMime;
                    if (mime == null || mime.isEmpty()
                            || "application/octet-stream".equals(mime)) {
                        mime = sniffMime(d.bytes);
                    }
                    saveBytesToDownloads(d.bytes, buildSaveName(given, mime), mime);
                }, "qc-blob-save").start();
            } catch (Exception e) {
                uiToast("保存失败：内容解析出错");
            }
        }

        @JavascriptInterface
        public void error(String msg) {
            uiToast(msg == null || msg.isEmpty() ? "保存失败" : msg);
        }
    }

    /** 根据 MIME 类型猜后缀 */
    private String guessExtension(String mime) {
        if (mime == null) {
            return ".bin";
        }
        if (mime.contains("android.package-archive")) {
            return ".apk";
        }
        if (mime.startsWith("image/")) {
            return ".png";
        }
        if (mime.startsWith("video/")) {
            return ".mp4";
        }
        if (mime.startsWith("audio/")) {
            return ".mp3";
        }
        if (mime.contains("pdf")) {
            return ".pdf";
        }
        if (mime.contains("zip")) {
            return ".zip";
        }
        return ".bin";
    }

    /** 下载完成后的处理：apk 就提示安装，其他文件提示打开 */
    private void onDownloadComplete(long id) {
        PendingJob job = pendingDownloads.get(id);
        if (job == null || isFinishing()) {
            // 不是这个页面发起的下载（或者页面刚被系统回收过），
            // 不用弹提示——下载管理里照样能看到这条记录
            return;
        }

        // 查询这次下载的最终状态
        int status = -1;
        int reason = 0;
        String mime = null;
        String localUri = null;
        DownloadManager.Query q = new DownloadManager.Query().setFilterById(id);
        Cursor cursor = downloadManager.query(q);
        if (cursor != null) {
            if (cursor.moveToFirst()) {
                status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON));
                mime = cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_MEDIA_TYPE));
                localUri = cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI));
            }
            cursor.close();
        }

        pendingDownloads.remove(id);

        // 失败自动重试：网络波动、同名文件冲突等都很常见，
        // 自动再试最多 2 次，比直接弹"下载失败"友好得多。
        if (status == DownloadManager.STATUS_FAILED && job.attempt < 2) {
            if (reason == DownloadManager.ERROR_FILE_ALREADY_EXISTS) {
                // 下载目录里已经有同名文件，换个名字再下，用户不用自己改文件名
                job.name = nextName(job.name);
            } else {
                Toast.makeText(this,
                        "「" + job.name + "」下载中断，正在自动重试",
                        Toast.LENGTH_SHORT).show();
            }
            DownloadStore.removeDownload(this, id);
            job.attempt++;
            enqueue(job);
            return;
        }

        if (status != DownloadManager.STATUS_SUCCESSFUL) {
            QCDialog.alert(this, "下载失败", "「" + job.name + "」没有下载完成，请稍后重试。",
                    "知道了", null);
            return;
        }

        // 系统可能给重名文件加了后缀，用磁盘上的真实文件名回填记录，
        // 免得列表里显示的名字和文件对不上
        String diskName = fileNameFromLocalUri(localUri);
        if (diskName != null && !diskName.isEmpty()) {
            job.name = diskName;
            DownloadStore.updateName(this, id, diskName);
        }

        if (job.name.toLowerCase(java.util.Locale.ROOT).endsWith(".apk")) {
            // 安装包：问用户要不要装
            QCDialog.confirm(this, "下载完成",
                    "「" + job.name + "」已下载完成，是否立即安装？",
                    "立即安装", "稍后", () -> installApk(id), null);
        } else {
            // 复制一份，因为后面的 lambda 只能使用不会再被修改的变量
            final String finalMime = mime;
            QCDialog.confirm(this, "下载完成",
                    "「" + job.name + "」已保存到下载目录。",
                    "打开", "关闭", () -> openDownloaded(id, finalMime), null);
        }
    }

    /** 从 file:///storage/emulated/0/Download/中文名.apk 里取出文件名 */
    private String fileNameFromLocalUri(String localUri) {
        if (localUri == null || localUri.isEmpty()) {
            return null;
        }
        try {
            String path = Uri.parse(localUri).getPath();
            if (path == null) {
                return null;
            }
            int idx = path.lastIndexOf('/');
            String name = idx >= 0 ? path.substring(idx + 1) : path;
            return name.isEmpty() ? null : Uri.decode(name);
        } catch (Exception e) {
            return null;
        }
    }

    /** 调起系统的安装界面 */
    private void installApk(long id) {
        Uri uri = downloadManager.getUriForDownloadedFile(id);
        if (uri == null) {
            QCDialog.alert(this, "安装失败", "找不到下载好的安装文件，可能已被删除。", "知道了", null);
            return;
        }

        // 安卓 8.0 起，安装应用需要用户先允许本应用"安装未知应用"
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            QCDialog.confirm(this, "需要授权",
                    "安装应用前，需要允许「青橙浏览器」安装未知来源的应用。",
                    "去开启", "取消", () -> {
                        try {
                            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + getPackageName()));
                            startActivity(i);
                        } catch (Exception e) {
                            try {
                                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES));
                            } catch (Exception ignored) {
                                Toast.makeText(this, "请到系统设置里手动开启安装权限", Toast.LENGTH_LONG).show();
                            }
                        }
                    }, null);
            return;
        }

        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
        } catch (Exception e) {
            QCDialog.alert(this, "安装失败", "无法打开安装界面：" + e.getMessage(), "知道了", null);
        }
    }

    /** 用系统里能打开它的应用打开下载好的文件 */
    private void openDownloaded(long id, String mime) {
        Uri uri = downloadManager.getUriForDownloadedFile(id);
        if (uri == null) {
            QCDialog.alert(this, "打不开", "找不到下载好的文件。", "知道了", null);
            return;
        }
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, mime == null ? "*/*" : mime);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
        } catch (Exception e) {
            QCDialog.alert(this, "打不开", "手机里没有可以打开这种文件的应用。", "知道了", null);
        }
    }

    /** 注册下载完成的广播接收器（只在页面可见时注册，省电） */
    @Override
    protected void onResume() {
        super.onResume();

        // 页面重新回到前台：恢复网页里的动画、定时器。
        // 和 onPause 里的 onPause() 配套，切到别的应用时网页不再空转耗电
        if (webView != null) {
            webView.onResume();
        }

        // 监听"电脑版开关变化"，设置页一改，这里立刻生效
        if (modeReceiver == null) {
            modeReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (Prefs.ACTION_DESKTOP_MODE_CHANGED.equals(intent.getAction())) {
                        reloadForModeChange();
                    }
                }
            };
            ContextCompat.registerReceiver(this, modeReceiver,
                    new IntentFilter(Prefs.ACTION_DESKTOP_MODE_CHANGED),
                    ContextCompat.RECEIVER_NOT_EXPORTED);
        }

        // 用户可能在设置页改了「电脑版浏览」开关，这里回到浏览页时自动生效
        if (prefs != null && prefs.isDesktopMode() != appliedDesktop) {
            reloadForModeChange();
        }

        // v1.0.42：复制模式开关同步一次（值没变时 setCopyMode 会自己立刻返回）
        if (deskMouse != null && prefs != null) {
            deskMouse.setCopyMode(prefs.isDeskCopyMode());
        }

        // 悬浮球的显示状态和透明度，可能在设置页改过
        applyFloatButtonStyle();

        // 全屏模式也可能在设置页改过，回到浏览页时立刻生效
        applyFullscreenMode();

        if (downloadReceiver == null) {
            downloadReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (DownloadManager.ACTION_DOWNLOAD_COMPLETE.equals(intent.getAction())) {
                        long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                        onDownloadComplete(id);
                    }
                }
            };
            IntentFilter filter = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
            // 系统广播需要导出接收，用兼容方法注册可以避开安卓 13+ 的报错
            ContextCompat.registerReceiver(this, downloadReceiver, filter,
                    ContextCompat.RECEIVER_EXPORTED);
        }

        // 回到页面时如果有下载还没完成，重新启动看门狗继续盯
        if (!pendingDownloads.isEmpty()) {
            startDownloadWatchdog();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();

        // 离开前台时让网页停一下（页面不出图、JS 定时器降频），省电也省内存；
        // 回到前台在 onResume 里恢复
        if (webView != null) {
            webView.onPause();
        }

        if (downloadReceiver != null) {
            try {
                unregisterReceiver(downloadReceiver);
            } catch (Exception ignored) {
                // 没注册成功时取消注册会抛异常，忽略即可
            }
            downloadReceiver = null;
        }
        // 页面不在前台就停掉看门狗（下载本身继续跑，回来时看门狗会重新启动）
        stopDownloadWatchdog();
        if (modeReceiver != null) {
            try {
                unregisterReceiver(modeReceiver);
            } catch (Exception ignored) {
                // 同上，忽略
            }
            modeReceiver = null;
        }
    }

    // ============================================================
    //  返回与销毁
    // ============================================================

    /** 返回逻辑：网页能后退就先后退，否则关闭页面 */
    private void handleBack() {
        if (webView.canGoBack()) {
            webView.goBack();
        } else {
            finish();
        }
    }

    /**
     * 一键返回搜索首页。
     *
     * 正常从首页点进来时，浏览页就叠在首页上面，直接关掉本页即可；
     * 被系统当成默认浏览器从外部唤起时，浏览页自己是任务栈的根，
     * 这时要先把首页拉起来，再关掉浏览页。
     */
    private void backToHome() {
        if (isTaskRoot()) {
            Intent home = new Intent(this, MainActivity.class);
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(home);
        }
        finish();
    }

    /** 记录上一次按返回键的时间，用来判断是"单按"还是"双按" */
    private long lastBackPressTime = 0L;

    /** 两次按返回键之间允许的最大间隔（毫秒），超过就算两次独立的操作 */
    private static final long DOUBLE_BACK_WINDOW = 1500L;

    @Override
    public void onBackPressed() {
        // 网页视频全屏中：先退出全屏，不执行网页后退
        if (videoFullscreen) {
            exitVideoFullscreen();
            return;
        }

        // 错误页显示时，按返回键先关掉错误页
        if (errorPanel.getVisibility() == View.VISIBLE) {
            errorPanel.setVisibility(View.GONE);
            return;
        }

        // 开启"单按刷新、双按后退"模式时：
        //   第一次按返回键 → 刷新当前页
        //   短时间内第二次按 → 才执行真正的后退
        if (prefs != null && prefs.isBackRefreshMode()) {
            long now = System.currentTimeMillis();
            if (now - lastBackPressTime < DOUBLE_BACK_WINDOW) {
                // 第二次按：清掉标记，走正常的后退逻辑
                lastBackPressTime = 0L;
                handleBack();
            } else {
                // 第一次按：刷新页面，并提示再按一次可以后退
                lastBackPressTime = now;
                webView.reload();
                Toast.makeText(this, "已刷新，再按一次返回上一页", Toast.LENGTH_SHORT).show();
            }
            return;
        }

        // 普通模式：直接后退
        lastBackPressTime = 0L;
        handleBack();
    }

    @Override
    protected void onDestroy() {
        // 如果还挂在视频全屏里，先正常退出来，避免回调指向已销毁的界面
        if (videoFullscreen) {
            exitVideoFullscreen();
        }
        // 停掉加载看门狗，避免 Activity 已销毁后还去碰进度条和 WebView
        loadHandler.removeCallbacksAndMessages(null);
        // v1.2.0：下载看门狗和电脑版布局自检的延迟任务也一并作废
        watchdogHandler.removeCallbacksAndMessages(null);
        watchdogRunning = false;
        firstPaintPending = false;
        if (webView != null) {
            cancelDesktopChecks(webView);
            DesktopFit.cancelPending(webView);
        }
        // 还挂着的麦克风/摄像头授权请求直接回绝，别让网页内核一直等答复
        if (capturePermission != null) {
            capturePermission.cancelPending();
            capturePermission = null;
        }
        // 还挂着的网页定位请求也回绝掉，避免回调泄漏
        if (pendingGeoCallback != null) {
            try {
                pendingGeoCallback.invoke(pendingGeoOrigin, false, false);
            } catch (Throwable ignored) {
            }
            pendingGeoCallback = null;
            pendingGeoOrigin = null;
        }
        // 移除表单自动填写用的 WebMessage 监听（v1.1.0）
        if (formFill != null) {
            formFill.detach();
            formFill = null;
        }
        // 及时销毁 WebView，避免内存泄漏
        if (deskMouse != null) {
            deskMouse.detach();
            deskMouse = null;
        }
        if (webView != null) {
            // 先摘离窗口再销毁：直接 destroy 会让内核在一个仍然挂着的视图上收尾，
            // 个别机型会留下一个白屏窗口或抛 "WebView was not destroyed" 警告
            try {
                ViewGroup parent = (ViewGroup) webView.getParent();
                if (parent != null) {
                    parent.removeView(webView);
                }
                webView.stopLoading();
                webView.loadUrl("about:blank");
                webView.setWebChromeClient(null);
                webView.setWebViewClient(null);
                webView.destroy();
            } catch (Throwable ignored) {
                // 已经在销毁流程里了，忽略
            }
            webView = null;
        }
        super.onDestroy();
    }

    /**
     * 用系统给的"安全区"来排版，避免内容被状态栏、导航条、刘海挡住。
     *
     * 之前是把状态栏高度手动加一遍，但系统本身已经帮窗口避开了状态栏，
     * 等于加了两次，顶部就空出一大块。
     * 现在改成直接问系统要"刘海/挖孔/导航条"实际占了多少位置，
     * 按真实数值来留白，横屏、竖屏、刘海屏都不会多空白。
     */
    private void applyWindowInsets() {
        final View content = findViewById(R.id.browser_content);
        final View floatBtn = findViewById(R.id.btn_float);
        final View bar = findViewById(R.id.top_bar);

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.browser_root),
                (v, windowInsets) -> {
                    // 状态栏 + 导航条 + 刘海挖孔这些"不能被内容盖住"的区域
                    Insets safe = windowInsets.getInsets(
                            WindowInsetsCompat.Type.systemBars()
                                    | WindowInsetsCompat.Type.displayCutout());

                    // 网页区域：避开底部导航条和左右两侧的挖孔
                    // 全屏模式下顶部工具条是隐藏的，网页直接铺满整屏，
                    // 只让出刘海/挖孔和底部导航条的位置；
                    // 普通模式则贴在工具条下面，顶部不用再让。
                    boolean fullscreen = prefs != null && prefs.isFullscreenMode();
                    if (fullscreen) {
                        content.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                    } else {
                        content.setPadding(safe.left, 0, safe.right, safe.bottom);
                    }

                    // 顶部工具条：高度加上刘海占的位置，左右也让开挖孔
                    // （全屏模式下工具条是 GONE 的，这些值不影响显示，
                    // 退出全屏时这里会重新排版一次）
                    ViewGroup.LayoutParams lp = bar.getLayoutParams();
                    lp.height = Rows.dp(BrowserActivity.this, 48) + safe.top;
                    bar.setLayoutParams(lp);
                    bar.setPadding(Rows.dp(BrowserActivity.this, 6) + safe.left,
                            safe.top,
                            Rows.dp(BrowserActivity.this, 2) + safe.right,
                            0);

                    // 记下安全区，悬浮球拖动时不能进这些区域
                    floatSafeLeft = safe.left;
                    floatSafeTop = safe.top;
                    floatSafeRight = safe.right;
                    floatSafeBottom = safe.bottom;

                    // 悬浮球现在改用「左上角为基准 + 代码算坐标」的方式摆放，
                    // 不再依赖 margin，所以这里不用再设置边距。

                    // 安全区变化（旋转、刘海、导航条）会改变网页区域的可用宽度，
                    // 电脑版要按新宽度重新适配，页面才不会缺一块或者被裁掉
                    if (appliedDesktop && webView != null) {
                        webView.post(() -> DesktopFit.fit(webView));
                    }

                    return windowInsets;
                });
    }

    /**
     * 窗口重新获得焦点时，确保状态栏还是隐藏的。
     * 下拉通知栏、切换到别的界面再回来，系统可能会把状态栏放出来，
     * 这里再收一次，保证一直是隐藏状态。
     */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideStatusBar();
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // 横竖屏切换后重新按新的安全区排一次版
        View root = findViewById(R.id.browser_root);
        if (root != null) {
            ViewCompat.requestApplyInsets(root);
        }
        // 电脑版：屏幕转完、WebView 拿到新的宽度之后再适配一次，
        // 保证页面始终整页铺满，不会因为旋转时机只显示一部分
        final WebView w = webView;
        if (appliedDesktop && w != null) {
            w.postDelayed(() -> {
                // v1.2.0：窗口已销毁或 WebView 已被换掉，不再对旧实例做转屏适配
                if (webView != w) {
                    return;
                }
                // 转屏后可用宽度变了，初始缩放要按新宽度重设一次
                // （页面随后重新加载时第一帧就是对的）
                DesktopFit.applyInitialScale(w);
                injectDesktopViewport(w);
                DesktopFit.fitWithRetry(w);
            }, 150);
        }
        // 切换模式时因为要转屏而挂起的页面，转完立刻加载
        // （在 WebView 拿到新宽度之后加载，缩放比例才是对的）
        if (webView != null) {
            webView.post(this::flushPendingModeLoad);
        }
    }

    /** 把 dp 换算成像素 */
    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
