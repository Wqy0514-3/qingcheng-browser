package com.qingcheng.browser;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.View;
import android.webkit.WebView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.qingcheng.browser.core.DiagnosticReport;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 诊断信息页（v1.3.0 阶段 3）。
 *
 * 把排查问题时最常问的信息集中展示并可一键复制：
 *   应用版本、手机系统与屏幕、WebView 内核版本、电脑模式统一配置（DesktopProfile）、
 *   首屏适配状态（DesktopFit）、鼠标状态机当前状态（DeskMouse）、更新源与安全基线。
 * 所有数据只在本机读取，不上传任何服务器；不申请额外权限。
 */
public class DiagActivity extends AppCompatActivity {

    private TextView tvDiag;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_diag);

        tvDiag = findViewById(R.id.tv_diag);
        findViewById(R.id.btn_diag_back).setOnClickListener(v -> finish());
        findViewById(R.id.btn_diag_copy).setOnClickListener(v -> copyAll());
        findViewById(R.id.btn_diag_refresh).setOnClickListener(v -> render());

        render();
    }

    private void render() {
        tvDiag.setText(buildReport(this));
    }

    private void copyAll() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("青橙诊断信息", tvDiag.getText()));
                Toast.makeText(this, "诊断信息已复制", Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable t) {
            Toast.makeText(this, "复制失败", Toast.LENGTH_SHORT).show();
        }
    }

    /** 拼装完整诊断文本（纯排版逻辑在 core.DiagnosticReport，单元测试覆盖） */
    static String buildReport(Context ctx) {
        List<DiagnosticReport.Item> items = new ArrayList<>();

        // 1) 应用
        String verName = "";
        long verCode = 0;
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            verName = pi.versionName == null ? "" : pi.versionName;
            verCode = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
        } catch (Throwable ignored) {
        }
        items.add(new DiagnosticReport.Item("应用", "版本", verName + " (" + verCode + ")"));
        items.add(new DiagnosticReport.Item("应用", "包名", ctx.getPackageName()));
        items.add(new DiagnosticReport.Item("应用", "检测时间",
                new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date())));

        // 2) 设备与屏幕
        items.add(new DiagnosticReport.Item("设备与屏幕", "系统",
                "Android " + Build.VERSION.RELEASE + "（API " + Build.VERSION.SDK_INT + "）"));
        items.add(new DiagnosticReport.Item("设备与屏幕", "机型",
                (Build.MANUFACTURER == null ? "" : Build.MANUFACTURER) + " " + (Build.MODEL == null ? "" : Build.MODEL)));
        try {
            DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            int wDp = (int) (dm.widthPixels / dm.density);
            int hDp = (int) (dm.heightPixels / dm.density);
            items.add(new DiagnosticReport.Item("设备与屏幕", "屏幕",
                    dm.widthPixels + "×" + dm.heightPixels + " px（约 " + wDp + "×" + hDp
                            + " dp，密度 " + String.format(Locale.US, "%.2f", dm.density) + "）"));
        } catch (Throwable ignored) {
            items.add(new DiagnosticReport.Item("设备与屏幕", "屏幕", "读取失败"));
        }

        // 3) WebView 内核
        String engine = "系统内置（Android 7 无法读取版本号）";
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                android.content.pm.PackageInfo wv = WebView.getCurrentWebViewPackage();
                if (wv != null) {
                    engine = (wv.packageName == null ? "" : wv.packageName) + " "
                            + (wv.versionName == null ? "" : wv.versionName);
                }
            }
        } catch (Throwable ignored) {
        }
        items.add(new DiagnosticReport.Item("WebView 内核", "当前内核", engine));

        // 4) 电脑模式（阶段 3 统一配置）
        Prefs prefs = new Prefs(ctx);
        boolean desktop = false;
        boolean copyMode = false;
        try {
            desktop = prefs.isDesktopMode();
            copyMode = prefs.isDeskCopyMode();
        } catch (Throwable ignored) {
        }
        items.add(new DiagnosticReport.Item("电脑模式", "开关", desktop ? "已开启" : "未开启（手机版）"));
        items.add(new DiagnosticReport.Item("电脑模式", "复制模式", copyMode ? "已开启" : "未开启"));
        items.add(new DiagnosticReport.Item("电脑模式", "统一配置 Profile", DesktopProfile.summary()));
        items.add(new DiagnosticReport.Item("电脑模式", "视口声明", DesktopProfile.viewportContent()));
        items.add(new DiagnosticReport.Item("电脑模式", "User-Agent", DesktopProfile.userAgent()));
        items.add(new DiagnosticReport.Item("电脑模式", "文档开始脚本",
                DesktopProfile.isDocumentStartScriptSupported() ? "支持（身份伪装在页面脚本前生效）"
                        : "不支持（已走 HTML 注入兜底）"));
        items.add(new DiagnosticReport.Item("电脑模式", "首屏适配（最近一次）", DesktopFit.diagnosticsSummary()));

        // 5) 鼠标状态机（阶段 3）
        items.add(new DiagnosticReport.Item("鼠标状态机", "最近状态", DeskMouse.lastState()));
        items.add(new DiagnosticReport.Item("鼠标状态机", "说明",
                "IDLE=空闲 PRESSED=按下 DRAG_CURSOR=拖光标 SELECTING=选字 TWO_PENDING=双指待定 "
                        + "TWO_SCROLL=双指滚动 TWO_PINCH=捏合/转交内核"));

        // 6) 更新与安全基线
        items.add(new DiagnosticReport.Item("更新与安全", "更新检查地址", UpdateChecker.CHECK_URL));
        items.add(new DiagnosticReport.Item("更新与安全", "更新校验",
                "HTTPS + 域名白名单（" + android.text.TextUtils.join(", ", com.qingcheng.browser.core.UpdatePolicy.ALLOWED_HOSTS)
                        + "）+ APK 下载后校验 SHA-256"));
        items.add(new DiagnosticReport.Item("更新与安全", "安全基线",
                "安全浏览开启 · 混合内容禁止 · file:// 与 content:// 禁止加载 · 本地资源走虚拟 HTTPS · 更新与预览链路强制 HTTPS"));
        items.add(new DiagnosticReport.Item("更新与安全", "数据出境", "无（不采集、不上传，全部信息只在本机读取）"));

        return DiagnosticReport.format(items);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        tvDiag = null;
    }
}