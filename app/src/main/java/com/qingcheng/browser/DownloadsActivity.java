package com.qingcheng.browser;

import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 下载管理页。
 *
 * 只显示「青橙浏览器自己下载 / 自己保存」的文件——记录存在 {@link DownloadStore} 里，
 * 不去翻系统「下载」文件夹，也不碰微信、QQ 等其它应用下的东西。
 * 按类型分好类：全部 / 图片 / 视频 / 安装包 / 文档。
 * 每一条都能「打开」（安装包则是「安装」）或「删除」。
 */
public class DownloadsActivity extends AppCompatActivity {

    // 分类编号
    private static final int TAB_ALL = 0;
    private static final int TAB_IMAGE = 1;
    private static final int TAB_VIDEO = 2;
    private static final int TAB_APK = 3;
    private static final int TAB_OTHER = 4;

    // 当前的分类
    private int currentTab = TAB_ALL;

    private DownloadManager downloadManager;
    private LinearLayout tabBar;      // 顶部的分类按钮
    private LinearLayout listView;    // 下载列表
    private View emptyView;           // 空状态

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_downloads);

        downloadManager = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
        tabBar = findViewById(R.id.type_tabs);
        listView = findViewById(R.id.downloads_list);
        emptyView = findViewById(R.id.downloads_empty);

        // 顶部标题栏避开状态栏
        View root = findViewById(R.id.downloads_root);
        View header = findViewById(R.id.downloads_header);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, windowInsets) -> {
            Insets safe = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout());
            ViewGroup.LayoutParams lp = header.getLayoutParams();
            lp.height = Rows.dp(DownloadsActivity.this, 56) + safe.top;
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

        findViewById(R.id.btn_downloads_back).setOnClickListener(v -> finish());
        findViewById(R.id.btn_clear_downloads).setOnClickListener(v -> confirmClearAll());

        // 老版本只把记录留在系统下载器里，这里补一次本地存档，免得升级后列表变空。
        // 这个动作要读本地记录、再逐条问系统下载器，放到后台做，
        // 页面先显示出来，不因为「整理旧记录」卡住打开速度。
        final DownloadManager dm = downloadManager;
        new Thread(() -> {
            try {
                DownloadStore.migrateLegacy(getApplicationContext(), dm);
            } catch (Exception ignored) {
            }
            runOnUiThread(this::buildTabs);
        }, "qc-dl-migrate").start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 每次回到这个页面都重新读一次，下载中的文件进度会更新
        refreshList();
    }

    // ============================================================
    //  顶部分类按钮
    // ============================================================

    /** 生成顶部的分类切换按钮 */
    private void buildTabs() {
        tabBar.removeAllViews();
        String[] names = {"全部", "图片", "视频", "安装包", "文档"};
        int[] types = {TAB_ALL, TAB_IMAGE, TAB_VIDEO, TAB_APK, TAB_OTHER};

        for (int i = 0; i < names.length; i++) {
            final int type = types[i];
            TextView tab = new TextView(this);
            tab.setText(names[i]);
            tab.setTextSize(13);
            tab.setGravity(android.view.Gravity.CENTER);
            tab.setPadding(Rows.dp(this, 16), Rows.dp(this, 8), Rows.dp(this, 16), Rows.dp(this, 8));

            // 当前选中的用主色高亮
            if (type == currentTab) {
                tab.setTextColor(ContextCompat.getColor(this, R.color.primary));
                tab.setTypeface(tab.getTypeface(), android.graphics.Typeface.BOLD);
                tab.setBackgroundResource(R.drawable.bg_tint_pill);
            } else {
                tab.setTextColor(ContextCompat.getColor(this, R.color.sub));
                tab.setBackgroundResource(R.drawable.bg_ripple);
            }

            tab.setOnClickListener(v -> {
                currentTab = type;
                buildTabs();     // 重新画一遍，刷新高亮
                refreshList();
            });

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = Rows.dp(this, 8);
            tabBar.addView(tab, lp);
        }
    }

    // ============================================================
    //  下载列表
    // ============================================================

    /** 读取自己的下载记录，筛选出当前分类的，并显示出来 */
    private void refreshList() {
        // 每条记录都要回系统下载器/媒体库问一次（跨进程调用），
        // 记录多的时候在主线程做会让页面明显卡一下。放后台查，查完再画。
        final int tab = currentTab;
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            List<DownloadStore.Entry> items;
            try {
                items = queryDownloads(app, tab);
            } catch (Exception e) {
                items = new ArrayList<>();
            }
            final List<DownloadStore.Entry> data = items;
            runOnUiThread(() -> {
                // 期间用户可能切了分类或已经退出，丢弃这次结果
                if (isFinishing() || isDestroyed() || tab != currentTab) {
                    return;
                }
                renderList(data);
            });
        }, "qc-dl-list").start();
    }

    /** 把查好的记录画到列表上（主线程） */
    private void renderList(List<DownloadStore.Entry> items) {
        listView.removeAllViews();

        if (items == null || items.isEmpty()) {
            emptyView.setVisibility(View.VISIBLE);
            listView.setVisibility(View.GONE);
            return;
        }
        emptyView.setVisibility(View.GONE);
        listView.setVisibility(View.VISIBLE);

        for (DownloadStore.Entry item : items) {
            listView.addView(buildRow(item));
        }
    }

    /**
     * 取下载记录。
     *
     * 数据只来自 {@link DownloadStore}——青橙自己下载、自己保存的文件。
     * 不再扫描系统「下载」文件夹，也看不到别的应用下载的东西。
     */
    private List<DownloadStore.Entry> queryDownloads(android.content.Context ctx, int tab) {
        List<DownloadStore.Entry> result = new ArrayList<>();
        for (DownloadStore.Entry e : DownloadStore.visible(ctx)) {
            e.type = guessType(e.name, e.mime);
            if (tab == TAB_ALL || tab == e.type) {
                result.add(e);
            }
        }
        return result;
    }

    /**
     * 判断这个文件属于哪一类。
     * 先看文件后缀，再看 MIME 类型，两个都判断不了就归到"文档"。
     */
    private int guessType(String name, String mime) {
        String lower = (name == null ? "" : name).toLowerCase(Locale.ROOT);
        String mimeLower = (mime == null ? "" : mime).toLowerCase(Locale.ROOT);

        // 安装包
        if (lower.endsWith(".apk") || lower.endsWith(".apks")
                || mimeLower.contains("android.package-archive")) {
            return TAB_APK;
        }
        // 图片
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png")
                || lower.endsWith(".gif") || lower.endsWith(".webp") || lower.endsWith(".bmp")
                || mimeLower.startsWith("image/")) {
            return TAB_IMAGE;
        }
        // 视频
        if (lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".avi")
                || lower.endsWith(".mov") || lower.endsWith(".flv") || lower.endsWith(".wmv")
                || lower.endsWith(".3gp") || lower.endsWith(".webm")
                || mimeLower.startsWith("video/")) {
            return TAB_VIDEO;
        }
        // 其他一律算文档
        return TAB_OTHER;
    }

    /** 生成列表里的一行 */
    private View buildRow(final DownloadStore.Entry item) {
        View row = LayoutInflater.from(this).inflate(R.layout.row_download, null);

        TextView icon = row.findViewById(R.id.dl_icon);
        TextView name = row.findViewById(R.id.dl_name);
        TextView info = row.findViewById(R.id.dl_info);
        TextView action = row.findViewById(R.id.dl_action);
        TextView share = row.findViewById(R.id.dl_share);

        // 按类型换图标文字和颜色
        if (item.type == TAB_IMAGE) {
            icon.setText("图");
            icon.setBackgroundTintList(ContextCompat.getColorStateList(this, R.color.purple_light));
            icon.setTextColor(ContextCompat.getColor(this, R.color.purple));
        } else if (item.type == TAB_VIDEO) {
            icon.setText("视");
            icon.setBackgroundTintList(ContextCompat.getColorStateList(this, R.color.blue_light));
            icon.setTextColor(ContextCompat.getColor(this, R.color.blue));
        } else if (item.type == TAB_APK) {
            icon.setText("装");
            icon.setBackgroundTintList(ContextCompat.getColorStateList(this, R.color.accent_light));
            icon.setTextColor(ContextCompat.getColor(this, R.color.accent));
        } else {
            icon.setText("文");
            icon.setBackgroundTintList(ContextCompat.getColorStateList(this, R.color.primary_light));
            icon.setTextColor(ContextCompat.getColor(this, R.color.primary));
        }

        name.setText(item.name == null ? "未知文件" : item.name);

        // 已完成的文件只显示大小：状态已经由右边的「安装 / 打开」说明，不再重复写"已下载"
        if (item.status == DownloadManager.STATUS_SUCCESSFUL) {
            info.setText(formatSize(item.total > 0 ? item.total : item.size));
        } else {
            StringBuilder sb = new StringBuilder(statusText(item.status));
            if (item.total > 0) {
                sb.append(" · ").append(formatSize(item.size)).append(" / ").append(formatSize(item.total));
            } else if (item.size > 0) {
                sb.append(" · ").append(formatSize(item.size));
            }
            info.setText(sb.toString());
        }

        // 安装包显示"安装"，其它显示"打开"
        if (item.type == TAB_APK && item.status == DownloadManager.STATUS_SUCCESSFUL) {
            action.setText("安装");
        } else {
            action.setText("打开");
        }

        // 「分享」：下载完成后才可点，把文件分享到微信、QQ 等
        if (item.status == DownloadManager.STATUS_SUCCESSFUL) {
            share.setOnClickListener(v -> shareItem(item));
        } else {
            share.setEnabled(false);
            share.setAlpha(0.4f);   // 置灰提示还没下载完
        }

        // 点整行：打开文件；点按钮：安装包就安装，其它就是打开
        action.setOnClickListener(v -> {
            if (item.type == TAB_APK && item.status == DownloadManager.STATUS_SUCCESSFUL) {
                installApk(item);
            } else {
                openItem(item);
            }
        });
        row.setOnClickListener(v -> {
            if (item.status == DownloadManager.STATUS_SUCCESSFUL) {
                if (item.type == TAB_APK) {
                    installApk(item);
                } else {
                    openItem(item);
                }
            } else {
                Toast.makeText(this, "这个文件还没下载完", Toast.LENGTH_SHORT).show();
            }
        });

        // 长按：删除这条下载记录
        row.setOnLongClickListener(v -> {
            confirmDelete(item);
            return true;
        });

        return row;
    }

    /** 下载状态的中文说明 */
    private String statusText(int status) {
        switch (status) {
            case DownloadManager.STATUS_SUCCESSFUL:
                return "已下载";
            case DownloadManager.STATUS_RUNNING:
                return "下载中";
            case DownloadManager.STATUS_PENDING:
                return "等待下载";
            case DownloadManager.STATUS_PAUSED:
                return "已暂停";
            case DownloadManager.STATUS_FAILED:
                return "下载失败";
            // 下面三个状态码系统没有公开成常量，但下载器里确实会用到，
            // 直接按数值判断，免得列表里显示成"未知状态"
            case 194:   // STATUS_WAITING_TO_RETRY
                return "稍后自动重试";
            case 195:   // STATUS_WAITING_FOR_NETWORK
                return "等待网络恢复";
            case 196:   // STATUS_QUEUED_FOR_WIFI
                return "等待 WiFi";
            default:
                return "未知状态";
        }
    }

    /** 把字节数变成看得懂的文字 */
    private String formatSize(long bytes) {
        if (bytes <= 0) {
            return "0 B";
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f KB", bytes / 1024f);
        }
        if (bytes < 1024L * 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f MB", bytes / 1024f / 1024f);
        }
        return String.format(Locale.ROOT, "%.2f GB", bytes / 1024f / 1024f / 1024f);
    }

    // ============================================================
    //  打开 / 安装 / 删除
    // ============================================================

    /** 取出这条记录对应的文件地址 */
    private Uri uriOf(DownloadStore.Entry item) {
        if (item.kind == DownloadStore.KIND_DOWNLOAD) {
            if (downloadManager == null) {
                return null;
            }
            Uri uri = downloadManager.getUriForDownloadedFile(item.id);
            // 老系统（安卓 9 及以下）拿到的是磁盘 file 地址，
            // 要先换成 content:// 才能交给安装器 / 其它应用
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
        // 老系统保存的是磁盘文件，要先用 FileProvider 换成能共享的 content 地址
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

    /**
     * 分享一个下载文件到微信、QQ 等。
     * uriOf() 已经把磁盘地址转成能共享的 content:// 地址，直接发就行。
     */
    private void shareItem(DownloadStore.Entry item) {
        Uri uri = uriOf(item);
        if (uri == null) {
            Toast.makeText(this, "找不到这个文件，可能已被删除", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean ok = ShareUtils.shareFile(this, uri, item.mime, item.name);
        if (!ok) {
            Toast.makeText(this, "手机上没有可以接收分享的应用", Toast.LENGTH_SHORT).show();
        }
    }

    /** 打开一个下载文件 */
    private void openItem(DownloadStore.Entry item) {
        Uri uri = uriOf(item);
        if (uri == null) {
            Toast.makeText(this, "找不到这个文件，可能已被删除", Toast.LENGTH_SHORT).show();
            return;
        }
        // mp3 / mp4 等音视频：直接用内置播放页播（v1.0.17 新增）
        if (FileOpener.isPlayableMedia(item.mime,
                FileOpener.extensionOf(item.name))) {
            MediaActivity.start(this, uri, item.mime, item.name);
            return;
        }
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, (item.mime == null || item.mime.isEmpty()) ? "*/*" : item.mime);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "手机里没有可以打开这种文件的应用", Toast.LENGTH_SHORT).show();
        }
    }

    /** 调起系统的安装界面 */
    private void installApk(DownloadStore.Entry item) {
        Uri uri = uriOf(item);
        if (uri == null) {
            Toast.makeText(this, "找不到安装文件，可能已被删除", Toast.LENGTH_SHORT).show();
            return;
        }

        // 安卓 8.0 起，安装应用需要用户先允许本应用"安装未知应用"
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

    /** 长按删除某一条：先确认 */
    private void confirmDelete(final DownloadStore.Entry item) {
        QCDialog.confirm(this, "删除下载记录",
                "确定要删除「" + (item.name == null ? "这个文件" : item.name) + "」吗？\n删除后文件也会从手机里移除。",
                "删除", "取消", () -> {
                    boolean ok = deleteItem(item);
                    Toast.makeText(this, ok ? "已删除" : "删除失败", Toast.LENGTH_SHORT).show();
                    refreshList();
                }, null);
    }

    /** 真正删除一条记录（含文件） */
    private boolean deleteItem(DownloadStore.Entry item) {
        try {
            if (item.kind == DownloadStore.KIND_DOWNLOAD) {
                if (downloadManager != null) {
                    downloadManager.remove(item.id);
                }
                DownloadStore.removeDownload(this, item.id);
            } else {
                getContentResolver().delete(Uri.parse(item.uri), null, null);
                DownloadStore.removeSaved(this, item.uri);
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 清空所有下载记录 */
    private void confirmClearAll() {
        List<DownloadStore.Entry> items = DownloadStore.visible(this);
        if (items.isEmpty()) {
            Toast.makeText(this, "没有可清空的记录", Toast.LENGTH_SHORT).show();
            return;
        }
        QCDialog.confirm(this, "清空下载记录",
                "确定要清空全部 " + items.size() + " 条下载记录吗？\n下载的文件也会一起删除。",
                "清空", "取消", () -> {
                    int failed = 0;
                    for (DownloadStore.Entry item : items) {
                        if (!deleteItem(item)) {
                            failed++;
                        }
                    }
                    DownloadStore.clear(this);
                    Toast.makeText(this, failed == 0 ? "已清空" : "清空完成（" + failed + " 条删除失败）",
                            Toast.LENGTH_SHORT).show();
                    refreshList();
                }, null);
    }
}
