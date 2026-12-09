package com.qingcheng.browser;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import java.util.List;

/**
 * 「关于青橙」页面。
 * 从「设置 → 关于 → 关于青橙」点进来，
 * 里面写着开发者信息、联系邮箱和官网地址。
 */
public class AboutActivity extends AppCompatActivity {

    // 开发者公司名称
    private static final String DEVELOPER = "蒙阴乾羽网络科技有限公司";
    // 联系邮箱
    private static final String EMAIL = "qy@qycn.cc";
    // 官网域名
    private static final String WEBSITE = "qy69.cn";
    // 官网的完整网址
    private static final String WEBSITE_URL = "https://" + WEBSITE;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_about);

        // 顶部标题栏避开状态栏（用系统给的真实安全区，避免顶部多留空白）
        View root = findViewById(R.id.about_root);
        View header = findViewById(R.id.about_header);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, windowInsets) -> {
            Insets safe = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout());
            ViewGroup.LayoutParams lp = header.getLayoutParams();
            lp.height = Rows.dp(this, 56) + safe.top;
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

        // 返回按钮
        findViewById(R.id.btn_about_back).setOnClickListener(v -> finish());

        // 显示真实版本号
        showVersion();

        // 邮箱：点一下调起邮件 App 写邮件
        findViewById(R.id.row_about_email).setOnClickListener(v -> openEmail());

        // 官网：点一下直接用浏览器打开
        findViewById(R.id.row_about_site).setOnClickListener(v -> openWebsite());
    }

    /** 读取真实版本号填到页面上 */
    private void showVersion() {
        TextView tv = findViewById(R.id.tv_about_version);
        if (tv == null) {
            return;
        }
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            tv.setText("版本 " + info.versionName);
        } catch (Exception e) {
            // 极少数机型读不到包信息，显示个占位，不影响其他内容
            tv.setText("版本 1.0.10");
        }
    }

    /** 点邮箱：手机里有邮件 App 就调起它写邮件，没有就把邮箱复制到剪贴板 */
    private void openEmail() {
        Intent intent = new Intent(Intent.ACTION_SENDTO);
        intent.setData(Uri.parse("mailto:" + EMAIL));
        intent.putExtra(Intent.EXTRA_SUBJECT, "青橙浏览器 反馈");

        // 先看看手机里有没有能处理这个意图的邮件 App
        List<ResolveInfo> handlers =
                getPackageManager().queryIntentActivities(intent, 0);
        if (handlers != null && !handlers.isEmpty()) {
            try {
                startActivity(intent);
                return;
            } catch (Exception ignored) {
                // 万一调不起来，往下走复制邮箱的逻辑
            }
        }

        // 没有邮件 App → 把邮箱复制到剪贴板，并提示用户已经复制好了
        copyToClipboard(EMAIL);
        Toast.makeText(this, "已复制邮箱：" + EMAIL, Toast.LENGTH_SHORT).show();
    }

    /** 把一段文字复制到系统剪贴板 */
    private void copyToClipboard(String text) {
        ClipboardManager cm =
                (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("邮箱", text));
        }
    }

    /**
     * 点官网：用青橙浏览器自己打开。
     *
     * 不跳到外部浏览器——青橙本身就是浏览器，
     * 在自己里面打开还能用上电脑版/手机版切换、无痕浏览这些功能。
     */
    private void openWebsite() {
        Intent intent = new Intent(this, BrowserActivity.class);
        intent.putExtra(BrowserActivity.EXTRA_URL, WEBSITE_URL);
        startActivity(intent);
    }
}
