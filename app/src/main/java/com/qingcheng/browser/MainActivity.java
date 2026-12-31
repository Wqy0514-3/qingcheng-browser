package com.qingcheng.browser;

import android.Manifest;
import android.app.DownloadManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.WebStorage;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.qingcheng.browser.core.TranslateConfig;

import java.io.File;
import java.util.List;

/**
 * 主界面。
 * 三个页面（首页 / 自定义小程序 / 设置）都放在同一个 Activity 里，
 * 通过显示、隐藏来切换，底部导航条始终显示。
 */
public class MainActivity extends AppCompatActivity {

    // 三个页面的编号
    private static final int TAB_HOME = 0;
    private static final int TAB_MINIAPP = 1;

    // 设置页的编号
    private static final int TAB_SETTINGS = 2;

    // 当前停留在哪个页面
    private int currentTab = TAB_HOME;

    private Prefs prefs;                 // 本地数据仓库
    private TranslateStore translateStore;   // AI 翻译配置（v1.4.0）

    // 页面容器
    private View pageHome, pageMiniApp, pageSettings;

    // 首页控件
    private LinearLayout hero, quickGrid, quickEmpty, recentContainer;
    private View recentSection;          // 「最近访问」整块（可在设置里开关）
    private EditText etSearch;

    // 首页两块内容上一次渲染时的数据指纹：没变化就不重建视图
    private String quickSignature = null;
    private String recentSignature = null;

    // 设置页控件
    private SwitchCompat switchIncognito, switchShowRecent, switchDesktop;
    private SwitchCompat switchFloatBtn, switchBackRefresh, switchAutoUpdate;
    private SwitchCompat switchFullscreen;   // 全屏模式（浏览页隐藏顶部工具条）
    private TextView tvFloatAlpha;
    private TextView tvDownloadCount;
    private TextView tvDefaultBrowser;
    private TextView tvEngineValue, tvHistoryCount;
    // AI 翻译（v1.4.0）
    private SwitchCompat switchRealtimeTranslate;
    private TextView tvTranslateSource, tvTranslateTarget, tvTranslateSummary;
    private boolean suppressRealtimeSwitch;

    // 小程序页控件
    private LinearLayout miniAppList, miniAppEmpty;

    // 扫码启动器：打开青橙自己的扫一扫页面（带相册识别、补光灯）
    private ActivityResultLauncher<Intent> scanLauncher;
    // 相机权限申请器
    private ActivityResultLauncher<String> cameraPermissionLauncher;
    // WiFi 权限申请器（安卓 13+ 是「附近的 WLAN 设备」，更早用定位权限）
    private ActivityResultLauncher<String> wifiPermissionLauncher;
    // 被权限挡住的那个 WiFi 动作，授权回来后接着做
    private Runnable pendingWifiAction;
    // 通知权限申请器
    private ActivityResultLauncher<String> notificationPermissionLauncher;
    // 本次启动是否已经检查过通知权限（避免每次回前台都弹）
    private boolean notificationChecked;

    // 版本更新：本次打开是否已经提示过、以及等回到首页再弹的版本
    private boolean updatePromptShown;
    private UpdateChecker.Info pendingUpdate;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = new Prefs(this);
        translateStore = new TranslateStore(this);
        FaviconLoader.init(this);   // 准备网站图标的磁盘缓存目录

        // ---------- 找到所有需要操作的控件 ----------
        pageHome = findViewById(R.id.page_home);
        pageMiniApp = findViewById(R.id.page_miniapp);
        pageSettings = findViewById(R.id.page_settings);

        hero = findViewById(R.id.hero);
        quickGrid = findViewById(R.id.quick_grid);
        quickEmpty = findViewById(R.id.quick_empty);
        recentContainer = findViewById(R.id.recent_container);
        recentSection = findViewById(R.id.recent_section);
        etSearch = findViewById(R.id.et_search);

        switchIncognito = findViewById(R.id.switch_incognito);
        switchShowRecent = findViewById(R.id.switch_show_recent);
        switchDesktop = findViewById(R.id.switch_desktop);
        switchFloatBtn = findViewById(R.id.switch_float_btn);
        switchBackRefresh = findViewById(R.id.switch_back_refresh);
        switchAutoUpdate = findViewById(R.id.switch_auto_update);
        switchFullscreen = findViewById(R.id.switch_fullscreen);
        tvFloatAlpha = findViewById(R.id.tv_float_alpha);
        tvDownloadCount = findViewById(R.id.tv_download_count);
        tvDefaultBrowser = findViewById(R.id.tv_default_browser);
        tvEngineValue = findViewById(R.id.tv_engine_value);
        tvHistoryCount = findViewById(R.id.tv_history_count);
        switchRealtimeTranslate = findViewById(R.id.switch_realtime_translate);
        tvTranslateSource = findViewById(R.id.tv_translate_source);
        tvTranslateTarget = findViewById(R.id.tv_translate_target);
        tvTranslateSummary = findViewById(R.id.tv_translate_summary);

        miniAppList = findViewById(R.id.miniapp_list);
        miniAppEmpty = findViewById(R.id.miniapp_empty);

        // 让顶部内容避开手机状态栏（时间、电量那一行）
        applyStatusBarPadding();

        // 读取真实版本号填到设置页，不再写死在布局里
        showVersion();

        // ---------- 绑定各种点击事件 ----------
        setupSearchBox();
        setupSettingsRows();
        setupMiniAppPage();

        // 注册扫码回调：扫到的内容就地给出操作（网址直接打开、WiFi 可保存/连接、
        // 文字可以复制或搜索）。扫一扫用我们自己的页面，
        // 这样才有「相册识别」和「补光灯」两个按钮
        scanLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), result -> {
                    if (result.getResultCode() != RESULT_OK || result.getData() == null) {
                        return;   // 用户按了返回，没扫到东西，直接回首页
                    }
                    String content = result.getData().getStringExtra(QrScanActivity.EXTRA_RESULT);
                    if (content == null || content.trim().isEmpty()) {
                        return;
                    }
                    handleScanResult(content);
                });
        cameraPermissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(), granted -> {
                    if (granted) {
                        launchScanner();
                    } else {
                        Toast.makeText(this, "没有相机权限就没法扫码了", Toast.LENGTH_SHORT).show();
                    }
                });
        // WiFi 权限：安卓 13 起是「附近的 WLAN 设备」，更早的版本用定位权限。
        // 权限给下来之后接着执行刚才被挡住的保存/连接动作
        wifiPermissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(), granted -> {
                    Runnable pending = pendingWifiAction;
                    pendingWifiAction = null;
                    if (granted && pending != null) {
                        pending.run();
                    } else if (!granted) {
                        Toast.makeText(this,
                                "没有 WiFi 权限，没法保存或连接这个网络",
                                Toast.LENGTH_SHORT).show();
                    }
                });
        // 通知权限：安卓 13 起要用户明确同意才能发通知
        notificationPermissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(),
                granted -> NotificationHelper.onPermissionResult(this, granted));

        findViewById(R.id.btn_clear_history).setOnClickListener(v -> confirmClearHistory());
        findViewById(R.id.btn_more).setOnClickListener(this::showMoreMenu);
        // 首页的「扫一扫」：直接调起相机扫码（没有中间页面，返回即回首页）
        findViewById(R.id.btn_scan).setOnClickListener(v -> startScanFlow());
        // 快捷入口右上角的「管理」和空状态里的「去添加」都跳到小程序页
        findViewById(R.id.btn_manage_quick).setOnClickListener(v -> showTab(TAB_MINIAPP));
        findViewById(R.id.btn_quick_add).setOnClickListener(v -> showTab(TAB_MINIAPP));

        // 默认停在首页
        showTab(TAB_HOME);

        // 每次新打开浏览器都真实检查一次新版本（后台线程，不挡首页显示；
        // v1.0.19 起不再有 1 小时节流，新版本发布后一打开就能收到提示）
        checkUpdate(false);

        // 首页画完再把网页内核预热起来：等用户点网址时内核已经就绪，
        // 第一次打开网站不会再白屏等半天
        WebViewWarmer.warmUp(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从浏览器页或小程序页回来时，刷新首页数据
        if (prefs != null) {
            rebuildQuickEntries();
            buildRecent();
            applyRecentVisibility();
            refreshEngineValue();
            updateHistoryCount();
            syncTranslateSettings();
        }
        // 有下载完、等着安装的新版本包（比如刚授权完"安装未知应用"回来），
        // 回到界面就自动弹出安装，不用再去下载管理里手动点
        UpdateChecker.resumePendingInstall(this);

        // 每次打开浏览器都检查一下能不能发通知：
        // 没有权限就向系统申请（安卓 13 起是运行时权限）；
        // 用户之前明确关掉过的，就只在本次启动时引导一次，不反复骚扰
        if (!notificationChecked) {
            notificationChecked = true;
            NotificationHelper.ensurePermission(this, notificationPermissionLauncher);
        }
    }

    /**
     * 默认浏览器申请界面的结果回来时（用户选完或点了取消），
     * 刷新设置页里"设为默认浏览器"右边的显示状态。
     */
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == DefaultBrowserHelper.REQUEST_CODE_DEFAULT_BROWSER) {
            // 用户可能同意了（已设置），也可能取消或选了别的浏览器，刷新一下最准
            refreshDefaultBrowserValue();
        }
    }

    // ============================================================
    //  状态栏适配
    // ============================================================

    /**
     * 给顶部区域补上状态栏的高度，避免文字被时间、电量挡住。
     *
     * 这里用系统给的"安全区"数值（Insets），
     * 而不是自己再去读一遍 status_bar_height——
     * 因为系统本身已经帮窗口避开了状态栏，手动再加一次顶部就会空出一大块。
     */
    private void applyStatusBarPadding() {
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main_root),
                (v, windowInsets) -> {
                    // 状态栏 + 导航条 + 刘海挖孔这些不能被内容盖住的区域
                    Insets safe = windowInsets.getInsets(
                            WindowInsetsCompat.Type.systemBars()
                                    | WindowInsetsCompat.Type.displayCutout());

                    // 首页的青绿色区域：整块往下让出状态栏的高度
                    // 同样要写成幂等的，Insets 回调会多次触发，不能每次都累加
                    if (hero.getTag(R.id.tag_original_padding) == null) {
                        hero.setTag(R.id.tag_original_padding, hero.getPaddingTop());
                    }
                    int baseTop = (Integer) hero.getTag(R.id.tag_original_padding);
                    hero.setPadding(hero.getPaddingLeft(), baseTop + safe.top,
                            hero.getPaddingRight(), hero.getPaddingBottom());

                    // 另外两个页面的标题栏是固定高度，要同时把高度撑大
                    addTopInset(findViewById(R.id.settings_header), safe.top);
                    addTopInset(findViewById(R.id.miniapp_header), safe.top);

                    return windowInsets;
                });
    }

    /**
     * 把标题栏往下撑出状态栏的高度。
     * 注意要写成"幂等"的：Insets 回调可能触发多次，
     * 如果每次都往上累加，高度就会越撑越大。
     */
    private void addTopInset(View v, int extra) {
        if (v == null) {
            return;
        }
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        // 记录原始高度，只加一次
        if (v.getTag(R.id.tag_original_height) == null) {
            v.setTag(R.id.tag_original_height, lp.height);
        }
        int base = (Integer) v.getTag(R.id.tag_original_height);
        lp.height = base + extra;
        v.setLayoutParams(lp);
        v.setPadding(v.getPaddingLeft(), extra, v.getPaddingRight(), v.getPaddingBottom());
    }

    /** 把安装包里真实的版本号显示到「设置 → 关于」那一行 */
    private void showVersion() {
        TextView tvVersion = findViewById(R.id.tv_version);
        if (tvVersion == null) {
            return;
        }
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            tvVersion.setText("v" + info.versionName);
        } catch (Exception e) {
            // 极少数机型读不到包信息，就显示一个占位，不影响使用
            tvVersion.setText("v?");
        }
    }

    // ============================================================
    //  页面切换
    // ============================================================

    private void showTab(int tab) {
        currentTab = tab;

        pageHome.setVisibility(tab == TAB_HOME ? View.VISIBLE : View.GONE);
        pageMiniApp.setVisibility(tab == TAB_MINIAPP ? View.VISIBLE : View.GONE);
        pageSettings.setVisibility(tab == TAB_SETTINGS ? View.VISIBLE : View.GONE);

        // 首页是青绿色背景 → 状态栏也要青绿色 + 白色图标
        // 另外两页是浅色背景 → 状态栏浅色 + 深色图标
        boolean lightBackground = (tab != TAB_HOME);
        Window w = getWindow();
        w.setStatusBarColor(ContextCompat.getColor(this, lightBackground ? R.color.bg : R.color.primary));
        WindowInsetsControllerCompat c = WindowCompat.getInsetsController(w, w.getDecorView());
        c.setAppearanceLightStatusBars(lightBackground);

        if (tab == TAB_MINIAPP) {
            rebuildMiniApps();
        } else if (tab == TAB_SETTINGS) {
            refreshEngineValue();
            updateHistoryCount();
            switchIncognito.setChecked(prefs.isIncognito());
            switchShowRecent.setChecked(prefs.isShowRecent());
            switchDesktop.setChecked(prefs.isDesktopMode());
            switchFloatBtn.setChecked(prefs.isFloatButtonShown());
            switchBackRefresh.setChecked(prefs.isBackRefreshMode());
            switchAutoUpdate.setChecked(prefs.isAutoUpdate());
            switchFullscreen.setChecked(prefs.isFullscreenMode());
            refreshFloatAlphaValue();
            refreshCounts();
            syncTranslateSettings();
            // 用户可能刚在系统弹窗里同意设为默认浏览器，回来后要更新显示
            refreshDefaultBrowserValue();
        } else if (tab == TAB_HOME && pendingUpdate != null && !updatePromptShown) {
            // 检查时用户还在别的页，回到首页再弹
            showUpdateDialog(pendingUpdate);
            pendingUpdate = null;
        }
    }

    // ============================================================
    //  版本更新
    // ============================================================

    /** 检查新版本；manual=true 是用户在设置页主动点的，不受"不再提示"限制 */
    private void checkUpdate(boolean manual) {
        if (!manual && !prefs.isAutoUpdate()) {
            return;
        }
        // 手动检查先给个提示：网络慢时用户不至于以为点了没反应
        if (manual) {
            Toast.makeText(this, "正在检查更新…", Toast.LENGTH_SHORT).show();
        }
        UpdateChecker.check(this, manual, info -> {
            if (info == null) {
                if (manual) {
                    Toast.makeText(this, "暂时没有新版本", Toast.LENGTH_SHORT).show();
                }
                return;
            }
            // 自动提示本次只弹一次；手动点「检查」时每次都要给结果
            if (updatePromptShown && !manual) {
                return;
            }
            // 手动检查是用户当场要结果：不管此刻在设置页还是小程序页，
            // 都直接就地弹窗。之前只在首页才弹，在设置页点"版本更新"
            // 会发现新版本却什么都不显示（看起来像点了没反应的 bug）。
            // 只有自动检查才等回到首页再弹。
            if (manual || currentTab == TAB_HOME) {
                showUpdateDialog(info);
            } else {
                pendingUpdate = info;   // 自动检查时用户在别的页，等回到首页再弹
            }
        });
    }

    /** 首页弹窗：立即更新 / 稍后 / 不再提示 */
    private void showUpdateDialog(final UpdateChecker.Info info) {
        updatePromptShown = true;
        String notes = info.notes == null || info.notes.trim().isEmpty()
                ? "新版本已发布，是否立即更新？" : info.notes;
        QCDialog.update(this, "发现新版本 " + info.name, notes,
                () -> UpdateChecker.download(this, info),
                null,
                // 记住用户跳过的是哪个版本（code + 版本名 + 发布时间一起记下）：
                // 之后服务器上任何一项变了（包括同版本号重新上传），都当作新版本重新提示
                () -> UpdateChecker.skip(this, info.code, info.name, info.publishedAt));
    }

    @Override
    public void onBackPressed() {
        // 不在首页时，先回到首页
        if (currentTab != TAB_HOME) {
            showTab(TAB_HOME);
            return;
        }
        super.onBackPressed();
    }

    // ============================================================
    //  搜索
    // ============================================================

    private void setupSearchBox() {
        findViewById(R.id.btn_search).setOnClickListener(v -> doSearch());

        // 长按搜索按钮 → 弹出搜索源选择（内置的 + 自己添加的）
        findViewById(R.id.btn_search).setOnLongClickListener(v -> {
            showEnginePickerForSearch();
            return true;
        });

        // 搜索框左边的放大镜 → 点一下切换搜索源
        findViewById(R.id.btn_engine_switch).setOnClickListener(v -> showEnginePickerForSearch());

        // 键盘上按「搜索/回车」也直接搜索
        etSearch.setOnEditorActionListener((v, actionId, event) -> {
            boolean isSearchKey = actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_GO
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER);
            if (isSearchKey) {
                doSearch();
                return true;
            }
            return false;
        });
    }

    /** 执行搜索：看起来像网址就直接打开，否则交给搜索引擎 */
    private void doSearch() {
        String input = etSearch.getText().toString().trim();
        if (input.isEmpty()) {
            Toast.makeText(this, "请输入要搜索的内容或网址", Toast.LENGTH_SHORT).show();
            return;
        }

        // 收起键盘，避免挡住新打开的页面
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(etSearch.getWindowToken(), 0);
        }

        String url;
        if (looksLikeUrl(input)) {
            url = input.startsWith("http") ? input : "https://" + input;
        } else {
            url = prefs.getCurrentEngine().buildUrl(input);
        }
        openBrowser(url);
    }

    /**
     * 选择用哪个搜索引擎来搜索。
     * 长按搜索按钮、或点搜索框左边的放大镜，都会弹出这个选择框。
     *
     * 列表里第 1 个是"当前正在用的"（前面带一个小圆点），
     * 后面都是备选引擎。选中哪个，哪个就变成当前正在用的。
     */
    private void showEnginePickerForSearch() {
        final List<Prefs.SearchEngine> engines = prefs.getEngines();
        if (engines.isEmpty()) {
            // 极端情况：数据被清空了，直接用百度
            searchWith(Engine.BAIDU.buildUrl(etSearch.getText().toString().trim()));
            return;
        }

        // 把所有引擎的名字拼成一个列表
        String[] names = new String[engines.size()];
        for (int i = 0; i < engines.size(); i++) {
            // 当前正在用的那个前面加个圆点，方便一眼认出来
            names[i] = (i == 0 ? "● " : "") + engines.get(i).name;
        }

        new AlertDialog.Builder(this)
                .setTitle("用哪个搜索引擎")
                .setItems(names, (d, which) -> {
                    // 选中的引擎直接变成"当前正在用的"
                    prefs.setCurrentEngine(which);
                    refreshEngineValue();
                    searchWith(engines.get(which).buildUrl(etSearch.getText().toString().trim()));
                    d.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 打开网页 */
    private void searchWith(String url) {
        if (url == null || url.trim().isEmpty()) {
            Toast.makeText(this, "请输入要搜索的内容", Toast.LENGTH_SHORT).show();
            return;
        }
        // 收起键盘
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(etSearch.getWindowToken(), 0);
        }
        openBrowser(url);
    }

    /** 粗略判断输入的是不是网址：有协议头，或者"没有空格 + 带点号" */
    private boolean looksLikeUrl(String s) {
        if (s.startsWith("http://") || s.startsWith("https://")) {
            return true;
        }
        return !s.contains(" ") && s.contains(".");
    }

    private void openBrowser(String url) {
        Intent it = new Intent(this, BrowserActivity.class);
        it.putExtra(BrowserActivity.EXTRA_URL, url);
        startActivity(it);
    }

    // ============================================================
    //  扫一扫：直接调起相机，扫完就地处理（没有中间页面）
    // ============================================================

    /** 检查相机权限，有就直接开扫，没有就先申请 */
    private void startScanFlow() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            launchScanner();
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA);
        }
    }

    /** 启动青橙自己的扫一扫页面（相册识别 + 补光灯都在那个页面里） */
    private void launchScanner() {
        try {
            scanLauncher.launch(new Intent(this, QrScanActivity.class));
        } catch (Exception e) {
            Toast.makeText(this, "打不开扫码页面", Toast.LENGTH_SHORT).show();
        }
    }

    /** 扫到的内容就地给出操作，不再经过单独的扫一扫页面 */
    private void handleScanResult(String content) {
        String text = content.trim();
        if (text.isEmpty()) {
            Toast.makeText(this, "扫到的内容是空的", Toast.LENGTH_SHORT).show();
            return;
        }

        // ① WiFi 配置：WIFI:S:名字;T:WPA;P:密码;; —— 可以存进系统 WLAN，也可以立刻连
        if (WifiQr.looksLikeWifi(text)) {
            showWifiDialog(WifiQr.parse(text));
            return;
        }

        // ② 网址：直接用青橙打开
        if (text.startsWith("http://") || text.startsWith("https://")) {
            openBrowser(text);
            return;
        }

        // ③ 邮件地址：调起邮件 App，调不起来就复制
        if (text.startsWith("mailto:")) {
            try {
                startActivity(new Intent(Intent.ACTION_SENDTO, Uri.parse(text)));
            } catch (Exception e) {
                copyText(content);
            }
            return;
        }

        // ④ 长得像网址的文字（没写协议头）：问一下要不要当网址打开
        if (!text.contains(" ") && text.contains(".") && text.length() > 4) {
            QCDialog.confirm(this, "扫到网址",
                    "要打开 " + text + " 吗？",
                    "打开", "复制内容",
                    () -> openBrowser("https://" + text),
                    () -> copyText(content));
            return;
        }

        // ⑤ 其它文字：复制，或者拿去搜索
        // 注意：这里不能再用系统的 AlertDialog.setMessage + setItems——
        // 两者一起用时列表会被消息区顶掉，用户只看得到正文和一个「关闭」按钮，
        // 结果就是"扫到的内容复制不了"。用自家的卡片式多选项弹窗。
        QCDialog.actions(this, "扫到内容", text,
                new String[]{"复制内容", "用搜索引擎搜索"},
                which -> {
                    if (which == 0) {
                        copyText(content);
                    } else {
                        openBrowser(prefs.getCurrentEngine().buildUrl(text));
                    }
                }, null);
    }

    // ---------------- WiFi 二维码 ----------------

    /**
     * 扫到 WiFi 二维码：把网络信息摊开给用户看，再让用户选怎么用。
     *
     * 三个选择对应三种真实需求：
     *   - 存进系统 WLAN（以后自己会连，等于帮用户省掉手动输密码）；
     *   - 存进去并且现在就连；
     *   - 只是想把密码复制出来发给别人。
     */
    private void showWifiDialog(final WifiQr.Info info) {
        if (info.ssid == null || info.ssid.trim().isEmpty()) {
            QCDialog.alert(this, "识别失败", "这个二维码里没有 WiFi 名称。", "知道了", null);
            return;
        }
        StringBuilder msg = new StringBuilder();
        msg.append("网络名称：").append(info.ssid);
        msg.append(System.lineSeparator()).append("加密方式：").append(info.typeLabel());
        msg.append(System.lineSeparator()).append("密码：")
                .append(info.isOpen() ? "（无密码）" : info.password);
        if (info.hidden) {
            msg.append(System.lineSeparator())
                    .append("（隐藏网络：保存后不会显示在 WLAN 列表里）");
        }

        QCDialog.actions(this, "扫到 WiFi 二维码", msg.toString(),
                new String[]{
                        "保存到系统 WLAN（推荐）",
                        "保存并立即连接",
                        "复制二维码内容"
                }, which -> {
                    if (which == 0) {
                        saveWifiToSystem(info);
                    } else if (which == 1) {
                        saveAndConnectWifi(info);
                    } else {
                        copyText(info.raw);
                    }
                }, null);
    }
    /** 保存到系统 WLAN 设置（进入该网络范围时会自动连接） */
    private void saveWifiToSystem(final WifiQr.Info info) {
        withWifiPermission(() -> {
            WifiQr.Result r = WifiQr.save(MainActivity.this, info);
            if (!r.ok) {
                QCDialog.alert(MainActivity.this, "没能保存", r.message, "知道了", null);
                return;
            }
            String sep = System.lineSeparator();
            QCDialog.confirm(MainActivity.this, "已保存",
                    r.message + sep + sep + "网络名称：" + info.ssid + sep
                            + "要打开系统的 WLAN 列表看看吗？",
                    "去看看", "先不用",
                    () -> WifiQr.openWifiSettings(MainActivity.this), null);
        });
    }

    /** 先存进系统，再立刻发起一次连接 */
    private void saveAndConnectWifi(final WifiQr.Info info) {
        withWifiPermission(() -> {
            // 先存：这样即使用户在系统弹窗里点了取消，这条 WiFi 也已经留在设置里了
            final WifiQr.Result saved = WifiQr.save(MainActivity.this, info);
            Toast.makeText(MainActivity.this,
                    "正在连接 " + info.ssid + "…", Toast.LENGTH_SHORT).show();
            WifiQr.connect(MainActivity.this, info, new WifiQr.ConnectCallback() {
                @Override
                public void onConnected(String ssid) {
                    QCDialog.alert(MainActivity.this, "已连接",
                            "现在用的是 WiFi：" + ssid, "好", null);
                }

                @Override
                public void onFailed(String message) {
                    String sep = System.lineSeparator();
                    String extra = saved.ok ? "" : sep + sep + saved.message;
                    QCDialog.alert(MainActivity.this, "没有连上",
                            message + extra + sep + sep
                                    + "也可以到「设置 → WLAN」里手动连接。",
                            "知道了", null);
                }
            });
        });
    }

    /**
     * 保存 / 连接 WiFi 需要的权限。
     * 安卓 13 起系统把 WiFi 相关权限换成了「附近的 WLAN 设备」，
     * 更早的版本还是用定位权限。
     */
    private String wifiPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            return Manifest.permission.NEARBY_WIFI_DEVICES;
        }
        if (Build.VERSION.SDK_INT >= 29) {
            return Manifest.permission.ACCESS_FINE_LOCATION;
        }
        return null;   // 更老的系统改 WiFi 只要声明过的普通权限
    }

    /** 有权限就直接做，没有就先申请，授权回来后接着做 */
    private void withWifiPermission(final Runnable action) {
        String perm = wifiPermission();
        if (perm == null
                || ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED) {
            action.run();
            return;
        }
        pendingWifiAction = action;

        // 安卓 12 及以下保存 WiFi 借的是「位置」权限，系统弹窗只写"是否允许访问位置"，
        // 用户很容易以为浏览器在偷偷定位。先自己解释一句，再弹系统框。
        if (Build.VERSION.SDK_INT < 33) {
            QCDialog.confirm(this, "需要一项系统授权",
                    "系统规定：应用要保存 WiFi 连接，必须拿到「位置」权限——"
                            + "因为周围有哪些 WiFi 属于位置信息。\n\n"
                            + "青橙只用它保存你扫到的这个网络，不会记录、不会上传你的位置。",
                    "去授权", "取消",
                    () -> wifiPermissionLauncher.launch(perm), null);
            return;
        }
        wifiPermissionLauncher.launch(perm);
    }

    /** 复制到剪贴板 */
    private void copyText(String text) {
        String value = text == null ? "" : text;
        try {
            ClipboardManager cm =
                    (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) {
                Toast.makeText(this, "这台手机没有剪贴板服务", Toast.LENGTH_SHORT).show();
                return;
            }
            cm.setPrimaryClip(ClipData.newPlainText("青橙扫码结果", value));
            // 把复制到的内容回显一小段：用户能一眼看出确实复制成功，
            // 而不是只看到一个"已复制"却不确定复制了什么
            String shown = value.length() > 18 ? value.substring(0, 18) + "…" : value;
            Toast.makeText(this, "已复制：" + shown, Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(this, "复制失败，可以长按文字手动选择复制",
                    Toast.LENGTH_SHORT).show();
        }
    }

    // ============================================================
    //  搜索引擎（设置页只有一行，点进去是「搜索引擎」管理页）
    // ============================================================

    /** 刷新设置页里"搜索引擎"右边的显示值（当前正在用的那个） */
    private void refreshEngineValue() {
        if (tvEngineValue != null) {
            tvEngineValue.setText(prefs.getCurrentEngine().name);
        }
    }

    /**
     * 刷新「设为默认浏览器」右边的显示。
     * 已经是默认浏览器了就显示"已设置"，没设置就显示"未设置"。
     */
    private void refreshDefaultBrowserValue() {
        if (tvDefaultBrowser != null) {
            tvDefaultBrowser.setText(
                    DefaultBrowserHelper.isDefaultBrowser(this) ? "已设置" : "未设置");
        }
    }

    // ============================================================
    //  首页快捷入口（内容 = 用户自定义的小程序）
    // ============================================================

    private void rebuildQuickEntries() {
        List<Prefs.MiniApp> apps = prefs.getMiniApps();

        // 数据没变就别重建：
        // 每重建一次都要把所有图标视图删掉重造、重新排队下载网站图标。
        // onResume 每次回到首页都会走到这里，之前是"回一次首页重造一遍"，
        // 图标越多越卡。这里用一份数据指纹对比，没变化直接跳过。
        StringBuilder sig = new StringBuilder();
        for (Prefs.MiniApp a : apps) {
            sig.append(a.name).append('\u0001').append(a.url).append('\u0002');
        }
        String signature = apps.size() + "#" + sig;
        quickEmpty.setVisibility(apps.isEmpty() ? View.VISIBLE : View.GONE);
        if (signature.equals(quickSignature)) {
            return;
        }
        quickSignature = signature;

        quickGrid.removeAllViews();

        if (apps.isEmpty()) {
            return;
        }

        final int perRow = 4;   // 每行放 4 个
        LinearLayout row = null;
        for (int i = 0; i < apps.size(); i++) {
            if (i % perRow == 0) {
                // 每到一行的开头，就新建一个横向容器
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) {
                    rlp.topMargin = dp(16);   // 行与行之间留点空隙
                }
                row.setLayoutParams(rlp);
                quickGrid.addView(row);
            }
            row.addView(buildQuickItem(apps.get(i)));
        }

        // 最后一行不满 4 个时，用空白占位撑住，保证图标左对齐
        int remainder = apps.size() % perRow;
        if (remainder != 0 && row != null) {
            for (int i = 0; i < perRow - remainder; i++) {
                View spacer = new View(this);
                spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
                row.addView(spacer);
            }
        }
    }

    /** 生成首页上的一个快捷入口（图标 + 名称） */
    private View buildQuickItem(Prefs.MiniApp app) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER);
        item.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        item.setPadding(0, dp(2), 0, dp(2));

        // 图标 = 网站自带的 favicon，取不到就显示首字
        item.addView(createSiteIcon(app.name, app.url, 44, 13));

        TextView label = new TextView(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        label.setLayoutParams(lp);
        label.setText(app.name);
        label.setTextSize(11);
        label.setTextColor(ContextCompat.getColor(this, R.color.text));
        label.setMaxLines(1);
        label.setEllipsize(TextUtils.TruncateAt.END);
        item.addView(label);

        item.setOnClickListener(v -> openBrowser(app.url));
        return item;
    }

    /**
     * 生成一个「网站图标」方块：
     * 底层是浅色圆角方块 + 网站名首字，上层是网络加载的 favicon。
     * favicon 加载成功后盖住首字；加载失败就一直保留首字。
     */
    private View createSiteIcon(String name, String url, int sizeDp, int radiusDp) {
        FrameLayout box = new FrameLayout(this);
        box.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ContextCompat.getColor(this, R.color.primary_light));
        bg.setCornerRadius(dp(radiusDp));
        box.setBackground(bg);

        // 底层：首字
        TextView letter = new TextView(this);
        letter.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        letter.setGravity(Gravity.CENTER);
        letter.setText(Rows.firstChar(name));
        letter.setTextColor(ContextCompat.getColor(this, R.color.primary));
        letter.setTextSize(sizeDp >= 42 ? 15 : 13);
        letter.setTypeface(null, Typeface.BOLD);
        box.addView(letter);

        // 上层：网络图标（还没下载好时先隐藏）
        ImageView favicon = new ImageView(this);
        int inset = dp(Math.max(4, sizeDp / 7));   // 往里缩一点，不同尺寸的图标看起来才统一
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        flp.setMargins(inset, inset, inset, inset);
        favicon.setLayoutParams(flp);
        favicon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        favicon.setVisibility(View.GONE);
        box.addView(favicon);

        FaviconLoader.load(favicon, url);
        return box;
    }

    // ============================================================
    //  最近访问
    // ============================================================

    private void buildRecent() {
        List<Prefs.HistoryItem> history = prefs.getHistory();

        // 和快捷入口一样：内容没变就不重建视图（每次重建都会重新下载图标）
        StringBuilder sig = new StringBuilder();
        for (Prefs.HistoryItem it : history) {
            sig.append(it.url).append('\u0001').append(it.title).append('\u0002');
        }
        String signature = history.size() + "#" + sig;
        if (signature.equals(recentSignature)) {
            return;
        }
        recentSignature = signature;

        recentContainer.removeAllViews();

        if (history.isEmpty()) {
            // 没有记录时显示一句提示
            TextView empty = new TextView(this);
            empty.setText("还没有浏览记录，搜点什么试试吧");
            empty.setTextSize(12);
            empty.setTextColor(ContextCompat.getColor(this, R.color.sub));
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, dp(20), 0, dp(20));
            recentContainer.addView(empty);
            return;
        }

        int count = Math.min(history.size(), 6);   // 首页最多展示 6 条
        for (int i = 0; i < count; i++) {
            Prefs.HistoryItem item = history.get(i);
            recentContainer.addView(Rows.historyRow(this, item, v -> openBrowser(item.url)));

            if (i < count - 1) {
                // 每行之间加一条浅色分割线
                View line = new View(this);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
                lp.leftMargin = dp(62);
                lp.rightMargin = dp(14);
                line.setLayoutParams(lp);
                line.setBackgroundColor(ContextCompat.getColor(this, R.color.border));
                recentContainer.addView(line);
            }
        }
    }

    /** 点击「清除」：先弹窗确认，再清空 */
    private void confirmClearHistory() {
        new AlertDialog.Builder(this)
                .setTitle("清除浏览记录")
                .setMessage("确定要清空全部浏览记录吗？")
                .setNegativeButton("取消", null)
                .setPositiveButton("清除", (d, w) -> {
                    prefs.clearHistory();
                    buildRecent();
                    updateHistoryCount();
                    Toast.makeText(this, "已清除", Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    // ============================================================
    //  设置页
    // ============================================================

    private void setupSettingsRows() {
        findViewById(R.id.btn_settings_back).setOnClickListener(v -> showTab(TAB_HOME));

        // 搜索引擎：点进去是「搜索引擎」管理页（1 个当前 + 多个备选）
        findViewById(R.id.row_engine).setOnClickListener(v ->
                startActivity(new Intent(this, EnginesActivity.class)));

        // 设为默认浏览器：系统会弹确认框，由用户决定同不同意
        findViewById(R.id.row_default_browser).setOnClickListener(v -> {
            if (DefaultBrowserHelper.isDefaultBrowser(this)) {
                Toast.makeText(this, "青橙浏览器已经是默认浏览器了", Toast.LENGTH_SHORT).show();
                return;
            }
            DefaultBrowserHelper.request(this);
        });
        refreshDefaultBrowserValue();

        // 历史记录：跳到专门的历史记录页
        findViewById(R.id.row_history).setOnClickListener(v ->
                startActivity(new Intent(this, HistoryActivity.class)));

        // 下载管理：跳到下载管理页
        findViewById(R.id.row_downloads).setOnClickListener(v ->
                startActivity(new Intent(this, DownloadsActivity.class)));

        // 版本更新：手动检查一次
        findViewById(R.id.row_update).setOnClickListener(v -> checkUpdate(true));

        // 自动检查更新开关
        switchAutoUpdate.setChecked(prefs.isAutoUpdate());
        switchAutoUpdate.setOnCheckedChangeListener((btn, checked) -> {
            prefs.setAutoUpdate(checked);
            Toast.makeText(this, checked ? "已开启自动检查更新" : "已关闭自动检查更新",
                    Toast.LENGTH_SHORT).show();
        });

        // 关于青橙：跳到关于页（开发者信息、邮箱、官网）
        findViewById(R.id.row_about).setOnClickListener(v ->
                startActivity(new Intent(this, AboutActivity.class)));

        // 无痕浏览开关
        switchIncognito.setChecked(prefs.isIncognito());
        switchIncognito.setOnCheckedChangeListener((btn, checked) -> {
            prefs.setIncognito(checked);
            Toast.makeText(this, checked ? "已开启无痕浏览，将不记录历史" : "已关闭无痕浏览",
                    Toast.LENGTH_SHORT).show();
        });

        // 首页是否显示「最近访问」开关（默认关闭）
        switchShowRecent.setChecked(prefs.isShowRecent());
        switchShowRecent.setOnCheckedChangeListener((btn, checked) -> {
            prefs.setShowRecent(checked);
            applyRecentVisibility();
            Toast.makeText(this, checked ? "首页已显示最近访问" : "首页已隐藏最近访问",
                    Toast.LENGTH_SHORT).show();
        });

        // ===== AI 翻译（v1.4.0）=====
        setupTranslateRows();

        // 电脑版浏览开关（切换入口放在设置里）
        switchDesktop.setChecked(prefs.isDesktopMode());
        switchDesktop.setOnCheckedChangeListener((btn, checked) -> {
            prefs.setDesktopMode(checked);
            Toast.makeText(this, checked
                            ? "已开启电脑版，网页将按电脑宽度排版并强制横屏"
                            : "已关闭电脑版，恢复手机版竖屏浏览",
                    Toast.LENGTH_LONG).show();
        });

        // 网页内悬浮按钮（三个点）的显示开关
        switchFloatBtn.setChecked(prefs.isFloatButtonShown());
        switchFloatBtn.setOnCheckedChangeListener((btn, checked) -> {
            prefs.setFloatButtonShown(checked);
            Toast.makeText(this, checked ? "已显示悬浮按钮" : "已隐藏悬浮按钮",
                    Toast.LENGTH_SHORT).show();
        });

        // 悬浮按钮透明度：点这一行弹出来调
        findViewById(R.id.row_float_alpha).setOnClickListener(v -> showAlphaPicker());
        refreshFloatAlphaValue();

        // 全屏模式开关：开启后浏览页隐藏顶部的网址工具条，网页铺满全屏
        switchFullscreen.setChecked(prefs.isFullscreenMode());
        switchFullscreen.setOnCheckedChangeListener((btn, checked) -> {
            prefs.setFullscreenMode(checked);
            Toast.makeText(this, checked
                            ? "已开启全屏模式，浏览页将隐藏顶部工具条"
                            : "已关闭全屏模式，浏览页恢复显示顶部工具条",
                    Toast.LENGTH_SHORT).show();
        });

        // 返回键：单按刷新、双按后退
        switchBackRefresh.setChecked(prefs.isBackRefreshMode());
        switchBackRefresh.setOnCheckedChangeListener((btn, checked) -> {
            prefs.setBackRefreshMode(checked);
            Toast.makeText(this, checked
                            ? "已开启：按一次返回刷新网页，再按一次后退"
                            : "已关闭：返回键恢复常规行为",
                    Toast.LENGTH_LONG).show();
        });

        // 清除网页缓存
        findViewById(R.id.row_clear_cache).setOnClickListener(v ->
                new AlertDialog.Builder(this)
                        .setTitle("清除网页缓存")
                        .setMessage("会清空网页缓存和本地存储，已保存的小程序不受影响。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("清除", (d, w) -> {
                            clearWebCache();
                            Toast.makeText(this, "缓存已清除", Toast.LENGTH_SHORT).show();
                        })
                        .show());
    }

    // ============================================================
    //  AI 翻译设置（v1.4.0）
    // ============================================================

    /** 绑定 AI 翻译分区的开关、语言选择和接口设置入口 */
    private void setupTranslateRows() {
        // 实时翻译总开关：没配置 AI 时不让打开，直接引导去填地址/密钥/模型
        switchRealtimeTranslate.setOnCheckedChangeListener((btn, checked) -> {
            if (suppressRealtimeSwitch) {
                return;
            }
            if (checked && !translateStore.snapshot().isComplete()) {
                suppressRealtimeSwitch = true;
                switchRealtimeTranslate.setChecked(false);
                suppressRealtimeSwitch = false;
                translateStore.setRealtimeEnabled(false);
                QCDialog.confirm(this, "还没有配置 AI 翻译",
                        "实时翻译需要你自己接入 AI：先填写接口地址、API 密钥和模型名称。\n"
                                + "密钥只加密保存在本机，网页脚本拿不到；待翻译的文字会发送到你在设置里填的接口地址。",
                        "去设置", "取消",
                        () -> startActivity(new Intent(this, TranslateSettingsActivity.class)), null);
                return;
            }
            translateStore.setRealtimeEnabled(checked);
            Toast.makeText(this, checked
                            ? "已开启实时翻译：打开网页会自动翻译整页"
                            : "已关闭实时翻译",
                    Toast.LENGTH_SHORT).show();
        });

        // 源语言
        findViewById(R.id.row_translate_source).setOnClickListener(v -> {
            String[] labels = TranslateConfig.sourceLabels();
            int checked = 0;
            String cur = translateStore.getSourceCode();
            for (int i = 0; i < TranslateConfig.SOURCE_LANGUAGES.length; i++) {
                if (TranslateConfig.SOURCE_LANGUAGES[i].code.equals(cur)) {
                    checked = i;
                    break;
                }
            }
            new AlertDialog.Builder(this)
                    .setTitle("网页原文是什么语言")
                    .setSingleChoiceItems(labels, checked, (d, which) -> {
                        translateStore.setSourceCode(TranslateConfig.SOURCE_LANGUAGES[which].code);
                        refreshTranslateValues();
                        Toast.makeText(this, "源语言：" + TranslateConfig.SOURCE_LANGUAGES[which].label,
                                Toast.LENGTH_SHORT).show();
                        d.dismiss();
                    })
                    .setNegativeButton("取消", null)
                    .show();
        });

        // 目标语言
        findViewById(R.id.row_translate_target).setOnClickListener(v -> {
            String[] labels = TranslateConfig.targetLabels();
            int checked = 0;
            String cur = translateStore.getTargetCode();
            for (int i = 0; i < TranslateConfig.TARGET_LANGUAGES.length; i++) {
                if (TranslateConfig.TARGET_LANGUAGES[i].code.equals(cur)) {
                    checked = i;
                    break;
                }
            }
            new AlertDialog.Builder(this)
                    .setTitle("翻译成什么语言")
                    .setSingleChoiceItems(labels, checked, (d, which) -> {
                        translateStore.setTargetCode(TranslateConfig.TARGET_LANGUAGES[which].code);
                        refreshTranslateValues();
                        Toast.makeText(this, "翻译成：" + TranslateConfig.TARGET_LANGUAGES[which].label,
                                Toast.LENGTH_SHORT).show();
                        d.dismiss();
                    })
                    .setNegativeButton("取消", null)
                    .show();
        });

        // AI 接口设置（接口地址 / API 密钥 / 模型名称 / 测试连接）
        findViewById(R.id.row_translate_settings).setOnClickListener(v ->
                startActivity(new Intent(this, TranslateSettingsActivity.class)));
    }

    /** 把翻译设置里的最新值同步到设置页控件上（不触发开关的变更提示） */
    private void syncTranslateSettings() {
        if (translateStore == null || switchRealtimeTranslate == null) {
            return;
        }
        suppressRealtimeSwitch = true;
        switchRealtimeTranslate.setChecked(translateStore.isRealtimeEnabled());
        suppressRealtimeSwitch = false;
        refreshTranslateValues();
    }

    /** 刷新 AI 翻译分区右边显示的语言和配置状态 */
    private void refreshTranslateValues() {
        if (translateStore == null) {
            return;
        }
        if (tvTranslateSource != null) {
            tvTranslateSource.setText(TranslateConfig.labelOf(translateStore.getSourceCode()));
        }
        if (tvTranslateTarget != null) {
            tvTranslateTarget.setText(TranslateConfig.target(translateStore.getTargetCode()).label);
        }
        if (tvTranslateSummary != null) {
            tvTranslateSummary.setText(translateStore.summary());
        }
    }

    /** 刷新设置页里"悬浮按钮透明度"右边显示的百分比 */
    private void refreshFloatAlphaValue() {
        if (tvFloatAlpha != null) {
            tvFloatAlpha.setText(prefs.getFloatAlpha() + "%");
        }
    }

    /**
     * 刷新「下载管理」右边的数量。
     *
     * 数这个数要把每条记录拿去问系统下载器/相册（一次一条 IPC），
     * 记录多的时候在主线程做就是几百次跨进程调用，设置页会明显卡住，
     * 所以放到后台线程数，数完再回到界面更新文字。
     */
    private void refreshCounts() {
        if (tvDownloadCount == null) {
            return;
        }
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            int n;
            try {
                n = DownloadStore.count(app);
            } catch (Exception e) {
                n = 0;
            }
            final int count = n;
            runOnUiThread(() -> {
                if (tvDownloadCount != null && !isFinishing()) {
                    tvDownloadCount.setText("共 " + count + " 个");
                }
            });
        }, "qc-download-count").start();
    }

    /** 弹出透明度调节对话框 */
    private void showAlphaPicker() {
        View content = LayoutInflater.from(this).inflate(R.layout.dialog_alpha_picker, null);
        SeekBar seek = content.findViewById(R.id.seek_alpha);
        TextView tvValue = content.findViewById(R.id.tv_alpha_value);

        int current = prefs.getFloatAlpha();
        seek.setProgress(current);
        tvValue.setText(current + "%");

        // 拖动时实时更新数字
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                tvValue.setText(progress + "%");
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                // 松手才真正保存，避免拖动过程中写太多次磁盘
                prefs.setFloatAlpha(bar.getProgress());
                refreshFloatAlphaValue();
            }
        });

        // 快捷档位
        content.findViewById(R.id.btn_alpha_30).setOnClickListener(v -> setAlpha(30));
        content.findViewById(R.id.btn_alpha_60).setOnClickListener(v -> setAlpha(60));
        content.findViewById(R.id.btn_alpha_100).setOnClickListener(v -> setAlpha(100));

        new AlertDialog.Builder(this)
                .setTitle("悬浮按钮透明度")
                .setView(content)
                .setPositiveButton("完成", null)
                .show();
    }

    /** 设置成某个透明度，同时刷新对话框里的显示 */
    private void setAlpha(int value) {
        prefs.setFloatAlpha(value);
        refreshFloatAlphaValue();
    }

    /** 按设置决定首页「最近访问」这一整块是显示还是隐藏 */
    private void applyRecentVisibility() {
        if (recentSection != null) {
            recentSection.setVisibility(prefs.isShowRecent() ? View.VISIBLE : View.GONE);
        }
    }

    /** 刷新设置页里"历史记录"右边的条数 */
    private void updateHistoryCount() {
        if (tvHistoryCount != null) {
            tvHistoryCount.setText("共 " + prefs.getHistory().size() + " 条");
        }
    }

    /** 递归删掉缓存目录里的文件，并清空网页本地存储 */
    private void clearWebCache() {
        deleteDir(getCacheDir());
        try {
            WebStorage.getInstance().deleteAllData();
        } catch (Exception ignored) {
            // 极端情况下 WebStorage 需要先初始化 WebView，失败也不影响主流程
        }
    }

    private void deleteDir(File dir) {
        if (dir == null || !dir.exists()) {
            return;
        }
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isDirectory()) {
                    deleteDir(f);
                } else {
                    // 删不掉就算了，不影响使用
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        }
    }

    // ============================================================
    //  自定义小程序
    // ============================================================

    private void setupMiniAppPage() {
        findViewById(R.id.btn_miniapp_back).setOnClickListener(v -> showTab(TAB_HOME));
        findViewById(R.id.btn_add_miniapp).setOnClickListener(v -> showAddMiniAppDialog());
        findViewById(R.id.btn_add_miniapp_bottom).setOnClickListener(v -> showAddMiniAppDialog());
    }

    /** 重新生成小程序卡片列表 */
    private void rebuildMiniApps() {
        miniAppList.removeAllViews();
        List<Prefs.MiniApp> list = prefs.getMiniApps();

        // 没有内容时显示空状态插画
        miniAppEmpty.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);

        for (int i = 0; i < list.size(); i++) {
            miniAppList.addView(buildMiniAppCard(list.get(i), i));
        }
    }

    private View buildMiniAppCard(Prefs.MiniApp app, int index) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        card.setLayoutParams(lp);
        card.setBackgroundResource(R.drawable.bg_card);
        card.setElevation(dp(2));
        card.setPadding(dp(14), dp(12), dp(10), dp(12));

        // 图标同样是网站 favicon
        card.addView(createSiteIcon(app.name, app.url, 42, 12));

        // 名称 + 网址
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(12);
        texts.setLayoutParams(tlp);

        TextView name = new TextView(this);
        name.setText(app.name);
        name.setTextSize(14);
        name.setTextColor(ContextCompat.getColor(this, R.color.text));
        name.setTypeface(null, Typeface.BOLD);
        name.setMaxLines(1);
        name.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(name);

        TextView url = new TextView(this);
        url.setText(app.url);
        url.setTextSize(11);
        url.setTextColor(ContextCompat.getColor(this, R.color.sub));
        url.setMaxLines(1);
        url.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(url);
        card.addView(texts);

        // 右侧更多按钮：点开可以删除
        ImageView more = new ImageView(this);
        more.setLayoutParams(new LinearLayout.LayoutParams(dp(28), dp(28)));
        more.setPadding(dp(4), dp(4), dp(4), dp(4));
        more.setImageResource(R.drawable.ic_more_vert);
        more.setOnClickListener(v -> {
            PopupMenu pm = new PopupMenu(this, v);
            pm.getMenu().add("删除");
            pm.setOnMenuItemClickListener(item -> {
                new AlertDialog.Builder(this)
                        .setTitle("删除小程序")
                        .setMessage("确定删除「" + app.name + "」吗？")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("删除", (d, w) -> {
                            prefs.removeMiniApp(index);
                            rebuildMiniApps();
                            rebuildQuickEntries();
                        })
                        .show();
                return true;
            });
            pm.show();
        });
        card.addView(more);

        // 点卡片本身：打开对应的网页
        card.setOnClickListener(v -> openBrowser(app.url));
        return card;
    }

    /** 弹出「添加小程序」对话框 */
    private void showAddMiniAppDialog() {
        View content = LayoutInflater.from(this).inflate(R.layout.dialog_add_miniapp, null);
        EditText etName = content.findViewById(R.id.et_miniapp_name);
        EditText etUrl = content.findViewById(R.id.et_miniapp_url);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("添加小程序")
                .setView(content)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", null)
                .create();
        dialog.show();

        // 自己接管「保存」的点击，这样输入不合法时可以不关闭弹窗
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = etName.getText().toString().trim();
            String url = etUrl.getText().toString().trim();

            if (name.isEmpty()) {
                Toast.makeText(this, "请填写小程序名称", Toast.LENGTH_SHORT).show();
                return;
            }
            if (url.isEmpty()) {
                Toast.makeText(this, "请填写网址", Toast.LENGTH_SHORT).show();
                return;
            }
            // 用户只填了 www.xxx.com 这种，自动补上 https://
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                url = "https://" + url;
            }
            prefs.addMiniApp(name, url);
            rebuildMiniApps();
            rebuildQuickEntries();
            dialog.dismiss();
            Toast.makeText(this, "已添加", Toast.LENGTH_SHORT).show();
        });
    }

    // ============================================================
    //  其它
    // ============================================================

    /** 右上角三个点：快速跳到设置或小程序页 */
    private void showMoreMenu(View anchor) {
        PopupMenu pm = new PopupMenu(this, anchor);
        pm.getMenu().add("设置");
        pm.getMenu().add("自定义小程序");
        pm.setOnMenuItemClickListener(item -> {
            if ("设置".contentEquals(item.getTitle())) {
                showTab(TAB_SETTINGS);
            } else {
                showTab(TAB_MINIAPP);
            }
            return true;
        });
        pm.show();
    }

    /** dp 转成手机实际的像素值 */
    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }
}
