package com.qingcheng.browser;

import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * 版本更新检查。
 *
 * 后端只放一个静态 JSON：https://www.myqykj.com/qingcheng/version.json
 * 新版本 APK 放在同目录的 xinbanben/ 里，发布脚本会同时更新官网下载。
 *
 * 规则：
 *   - 每次新打开浏览器（首页创建时）都真实拉取一次 version.json，不做节流，
 *     新版本发布后用户一打开就能收到提示；
 *   - 设置页可手动检查；
 *   - 只有服务器 versionCode 比本机大才提示；
 *   - 用户点「不再提示」后，这个版本不再弹，出了更新的版本还会弹。
 */
public class UpdateChecker {

    public static final String CHECK_URL = "https://www.myqykj.com/qingcheng/version.json";

    private static final String PREF = "qc_update";
    private static final String K_SKIPPED = "skipped_version";
    /** 用户点"不再提示"时那个版本的版本名（和 code 一起比对才算"同一个版本"） */
    private static final String K_SKIPPED_NAME = "skipped_version_name";
    /** 用户点"不再提示"时服务器上的发布时间：同一版本号重新上传（时间变了）也要重新提示 */
    private static final String K_SKIPPED_PUB = "skipped_published_at";

    /** 下载完成、正在等待"自动安装"的系统下载器编号（-1 表示没有） */
    private static final String K_PENDING_INSTALL = "pending_install_id";

    /** 当前注册着的"下载完成"监听器（同一时间只需要一个） */
    private static BroadcastReceiver sInstallWatcher;

    /** 服务器返回的一条版本信息 */
    public static class Info {
        public int code;
        public String name;
        public String url;
        public String fileName;
        public String notes;
        /** 服务器上的发布时间：同一个版本号重新上传也会变，用来识别"重新发布" */
        public String publishedAt;
    }

    public interface Callback {
        /** 有新版本时返回版本信息，否则是 null */
        void onResult(Info info);
    }

    /**
     * 检查新版本（不做节流：每次新打开浏览器都真实拉取一次；
     * 拉取失败就静默跳过，不弹任何东西）。
     * manual=true 是用户在设置页主动点的，不受"不再提示"限制。
     */
    public static void check(Context ctx, boolean manual, Callback callback) {
        new Thread(() -> {
            final Info info = fetch();
            boolean usable = info != null && info.code > currentCode(ctx);
            if (usable && !manual
                    && isSkipped(ctx, info.code, info.name, info.publishedAt)) {
                usable = false;
            }
            final boolean show = usable;
            new Handler(Looper.getMainLooper()).post(() ->
                    callback.onResult(show ? info : null));
        }, "qc-update-check").start();
    }

    /** 拉取并解析版本信息，失败返回 null（更新检查不该打扰用户） */
    private static Info fetch() {
        HttpURLConnection conn = null;
        try {
            // 带时间戳，避免中途的 CDN / 浏览器缓存拿到旧版本
            URL url = new URL(CHECK_URL + "?t=" + System.currentTimeMillis());
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("Cache-Control", "no-cache");
            conn.setInstanceFollowRedirects(true);

            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return null;
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            InputStream in = conn.getInputStream();
            byte[] buf = new byte[4096];
            int len;
            while ((len = in.read(buf)) > 0) {
                bos.write(buf, 0, len);
            }
            in.close();

            JSONObject j = new JSONObject(new String(bos.toByteArray(), StandardCharsets.UTF_8));
            Info info = new Info();
            info.code = j.optInt("versionCode", -1);
            info.name = j.optString("versionName", "");
            info.url = j.optString("apkUrl", "");
            info.fileName = j.optString("fileName", "");
            info.notes = j.optString("notes", "");
            info.publishedAt = j.optString("publishedAt", "");
            if (info.code <= 0 || info.url.isEmpty()) {
                return null;
            }
            // 没写文件名时自己拼一个中文名
            if (info.fileName.isEmpty()) {
                info.fileName = "青橙浏览器-v" + info.name + ".apk";
            }
            return info;
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    public static int currentCode(Context ctx) {
        try {
            PackageInfo p = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return p.versionCode;
        } catch (Exception e) {
            return -1;
        }
    }

    public static String currentName(Context ctx) {
        try {
            PackageInfo p = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return p.versionName;
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 这个版本是不是用户点过"不再提示"的。
     *
     * 判定规则（三项里任何一项变了都算新版本，必须重新提示）：
     *   - versionCode；
     *   - 版本名；
     *   - 服务器上的发布时间 publishedAt——同一版本号重新上传 APK
     *     （比如重新发布修正包）时间也会变，此时要重新提示，
     *     不然用户点过一次"不再提示"后就永远收不到后续的提示了。
     *
     * 服务器数据里没有发布时间时（很老的版本信息），退化为按 code + 版本名比对。
     */
    public static boolean isSkipped(Context ctx, int code, String name, String publishedAt) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        if (sp.getInt(K_SKIPPED, -1) != code) {
            return false;
        }
        if (name == null || !name.equals(sp.getString(K_SKIPPED_NAME, ""))) {
            return false;
        }
        String savedPub = sp.getString(K_SKIPPED_PUB, "");
        String serverPub = publishedAt == null ? "" : publishedAt;
        if (savedPub.isEmpty() && serverPub.isEmpty()) {
            return true;   // 两边都没有发布时间，按 code + 版本名比对就够了
        }
        return savedPub.equals(serverPub);
    }

    /** 记住用户对哪个版本点了"不再提示"（版本号 + 版本名 + 发布时间一起记） */
    public static void skip(Context ctx, int code, String name, String publishedAt) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .edit()
                .putInt(K_SKIPPED, code)
                .putString(K_SKIPPED_NAME, name == null ? "" : name)
                .putString(K_SKIPPED_PUB, publishedAt == null ? "" : publishedAt)
                .apply();
    }

    /**
     * 立即更新：交给系统下载器下载，并记入青橙自己的下载记录，
     * 下载完可以在「设置 → 下载管理」里找到并安装。
     */
    public static void download(Context ctx, Info info) {
        DownloadManager dm = (DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);
        if (dm == null) {
            android.widget.Toast.makeText(ctx, "下载服务不可用", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(info.url));
            req.setTitle(info.fileName);
            req.setDescription("青橙浏览器下载");
            req.setMimeType("application/vnd.android.package-archive");
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setAllowedOverMetered(true);
            req.setAllowedOverRoaming(true);
            if (Build.VERSION.SDK_INT >= 29) {
                req.setDestinationInExternalPublicDir(
                        Environment.DIRECTORY_DOWNLOADS, info.fileName);
            } else {
                req.setDestinationInExternalFilesDir(
                        ctx, Environment.DIRECTORY_DOWNLOADS, info.fileName);
            }
            long id = dm.enqueue(req);
            if (id < 0) {
                android.widget.Toast.makeText(ctx, "无法开始下载，请稍后重试",
                        android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            DownloadStore.addDownload(ctx, id, info.fileName,
                    "application/vnd.android.package-archive", info.url);
            android.widget.Toast.makeText(ctx, "开始下载：" + info.fileName,
                    android.widget.Toast.LENGTH_SHORT).show();

            // 记下这次下载，并监听下载完成——完成后自动弹出安装界面，
            // 不用再跑到「下载管理」里手动点安装
            markPendingInstall(ctx, id);
            registerInstallWatcher(ctx.getApplicationContext(), id);
        } catch (Exception e) {
            android.widget.Toast.makeText(ctx, "无法开始下载，请稍后重试",
                    android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    // ============================================================
    //  下载完成后自动安装
    // ============================================================

    /**
     * 注册一个「下载完成」监听器。
     *
     * 下载器下载成功后会发广播，这里只认自己这次下载的编号，
     * 收到后自动调起系统安装界面（其它下载，比如网页里的文件，不受影响）。
     * 下载失败不会触发广播，此时仍可以在「下载管理」里手动安装。
     */
    private static void registerInstallWatcher(Context appCtx, final long id) {
        // 之前注册过的先撤掉，避免重复监听（一次只有一条更新在下载）
        if (sInstallWatcher != null) {
            try {
                appCtx.unregisterReceiver(sInstallWatcher);
            } catch (Exception ignored) {
            }
            sInstallWatcher = null;
        }

        sInstallWatcher = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                long doneId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                if (doneId != id) {
                    return;   // 不是这次更新的下载，继续等
                }
                // 一次性的监听，收到后撤掉
                try {
                    context.unregisterReceiver(this);
                } catch (Exception ignored) {
                }
                if (sInstallWatcher == this) {
                    sInstallWatcher = null;
                }

                // 下载完成：尝试自动弹出安装界面
                tryAutoInstall(context, id);
            }
        };

        IntentFilter filter = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        try {
            ContextCompat.registerReceiver(appCtx, sInstallWatcher, filter,
                    ContextCompat.RECEIVER_EXPORTED);
        } catch (Exception e) {
            // 注册失败不影响下载本身，还能走「下载管理」手动安装
        }
    }

    /**
     * 「安装未知应用」授权回来后接着自动安装。
     *
     * 在主界面 onResume 时调用：如果之前有个下载完成、正等着授权的更新包，
     * 而现在授权已经给了，就直接弹出安装界面。
     */
    public static void resumePendingInstall(Context ctx) {
        if (Build.VERSION.SDK_INT >= 26
                && !ctx.getPackageManager().canRequestPackageInstalls()) {
            return;   // 还没授权，等用户开启后再说
        }
        long id = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .getLong(K_PENDING_INSTALL, -1);
        if (id < 0) {
            return;
        }
        tryAutoInstall(ctx, id);
    }

    /**
     * 检查这次下载是否成功，成功就自动调起系统安装界面。
     *
     * 需要先授权"安装未知应用"时：引导用户去开启，并保留待安装标记，
     * 授权回来后由 {@link #resumePendingInstall(Context)} 自动接着装。
     */
    private static void tryAutoInstall(Context ctx, long id) {
        DownloadManager dm = (DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);
        if (dm == null) {
            return;
        }

        // 只处理真正下载成功的
        boolean ok = false;
        Cursor c = null;
        try {
            c = dm.query(new DownloadManager.Query().setFilterById(id));
            if (c != null && c.moveToFirst()) {
                ok = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                        == DownloadManager.STATUS_SUCCESSFUL;
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        if (!ok) {
            // 下载失败或记录没了：清掉待安装标记（失败原因可在「下载管理」里看到）
            clearPendingInstall(ctx);
            return;
        }

        Uri uri = null;
        try {
            uri = dm.getUriForDownloadedFile(id);
        } catch (Exception ignored) {
        }
        if (uri == null) {
            clearPendingInstall(ctx);
            return;
        }

        // 安卓 8.0 起要先允许"安装未知应用"。引导用户去开启，
        // 授权回来后 resumePendingInstall() 会自动接着弹出安装。
        if (Build.VERSION.SDK_INT >= 26 && !ctx.getPackageManager().canRequestPackageInstalls()) {
            markPendingInstall(ctx, id);
            android.widget.Toast.makeText(ctx,
                    "下载完成，请允许青橙浏览器安装应用", android.widget.Toast.LENGTH_LONG).show();
            try {
                Intent s = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + ctx.getPackageName()));
                s.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(s);
            } catch (Exception e) {
                try {
                    ctx.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Exception ignored) {
                    // 实在调不起来：清掉标记，提示手动安装
                    clearPendingInstall(ctx);
                    android.widget.Toast.makeText(ctx,
                            "下载完成，可到「下载管理」中手动安装",
                            android.widget.Toast.LENGTH_LONG).show();
                }
            }
            return;
        }

        // 老系统（安卓 9 及以下）拿到的是磁盘地址 file://，
        // 必须换成 content:// 才能交给系统安装器（安卓 7 起禁止跨应用传 file 地址）
        if ("file".equals(uri.getScheme())) {
            try {
                uri = FileProvider.getUriForFile(ctx,
                        ctx.getPackageName() + ".fileprovider",
                        new File(uri.getPath()));
            } catch (Exception e) {
                clearPendingInstall(ctx);
                return;
            }
        }

        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            ctx.startActivity(i);
            android.widget.Toast.makeText(ctx,
                    "下载完成，正在打开安装界面", android.widget.Toast.LENGTH_SHORT).show();
            clearPendingInstall(ctx);
        } catch (Exception e) {
            // 弹不出来（比如用户已切到别的应用）：保留待安装标记，
            // 用户回到青橙时会由 resumePendingInstall() 自动接着装
        }
    }

    private static void markPendingInstall(Context ctx, long id) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .edit().putLong(K_PENDING_INSTALL, id).apply();
    }

    private static void clearPendingInstall(Context ctx) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .edit().remove(K_PENDING_INSTALL).apply();
    }
}
