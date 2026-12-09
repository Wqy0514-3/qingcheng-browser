package com.qingcheng.browser;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

/**
 * 通知权限（也就是用户说的"消息推送"）。
 *
 * 安卓 13 起，"能不能给用户发通知"变成了一项运行时权限：
 * 不申请、用户不同意，App 就一条通知都发不出去（下载完成、有新版本
 * 这些提醒会全部静默丢掉，用户完全不知情）。
 *
 * 这里的策略：
 *   - 每次打开浏览器先检查一遍；
 *   - 还没问过（或者系统还允许再问）→ 直接向系统申请；
 *   - 用户已经明确拒绝过、系统不再弹窗 → 改弹青橙自己的提示，
 *     点"去开启"跳系统的通知设置页。只引导一次，不反复骚扰。
 */
public final class NotificationHelper {

    /** 通知渠道 ID：安卓 8 起每条通知都要归到某个渠道里 */
    public static final String CHANNEL_ID = "qc_message";

    /** 记"问过没有"，和 App 的设置分开存，清数据时一起清掉 */
    private static final String PREF = "qc_notify";
    private static final String K_ASKED = "asked";
    /** 上次弹"去设置里开启"的时间：用来限制最多一天提示一次 */
    private static final String K_GUIDE_AT = "guide_at";
    private static final long GUIDE_INTERVAL = 24 * 60 * 60 * 1000L;

    private NotificationHelper() {
    }

    /** 建好通知渠道。不建的话，安卓 8 以上的通知会被系统直接丢掉 */
    public static void ensureChannel(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        try {
            NotificationManager nm =
                    (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "青橙消息", NotificationManager.IMPORTANCE_DEFAULT);
            channel.setDescription("下载完成、新版本发布等提醒");
            nm.createNotificationChannel(channel);
        } catch (Throwable ignored) {
            // 建不了渠道不影响 App 其它功能
        }
    }

    /** 现在到底能不能发通知（权限 + 用户没在系统里关掉通知开关） */
    public static boolean isEnabled(Context ctx) {
        if (Build.VERSION.SDK_INT >= 33
                && ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        return NotificationManagerCompat.from(ctx).areNotificationsEnabled();
    }

    /**
     * 浏览器打开时调用：没权限就向系统申请。
     *
     * 判断一律以"现在到底能不能发通知"为准，而不是靠"问过没有"这种推算：
     * 用户刚点了允许、系统状态还没落盘的那一瞬间，各种推算都会出错，
     * 最容易出现的后果就是"刚同意完又被劝去手动开启"。
     */
    public static void ensurePermission(Activity act,
                                        ActivityResultLauncher<String> launcher) {
        if (act == null || act.isFinishing()) {
            return;
        }
        ensureChannel(act);

        // 已经能发通知：什么都不用做
        if (isEnabled(act)) {
            return;
        }

        if (Build.VERSION.SDK_INT >= 33) {
            boolean granted = ContextCompat.checkSelfPermission(
                    act, Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
            // 权限已经给了就到此为止。
            // 不再纠结 isEnabled() 为什么还是 false（刚授权的瞬间系统状态可能没刷新，
            // 有些定制系统也要隔一会儿才生效）——这正是上一版"点了同意又被劝去设置"的原因。
            if (granted) {
                return;
            }
            // 第一次问，或者用户之前拒绝但系统还允许再问 → 向系统申请
            boolean canAsk = !askedBefore(act) || shouldShowRationale(act);
            if (canAsk) {
                markAsked(act);
                try {
                    launcher.launch(Manifest.permission.POST_NOTIFICATIONS);
                } catch (Throwable ignored) {
                    // 申请不了（页面正在销毁）就算了，下次打开再试
                }
                return;
            }
            // 系统已经不再弹申请框（用户明确拒绝过）→ 才引导去设置，且限频
            showSettingsGuideIfDue(act);
            return;
        }

        // 安卓 12 及以下：没有运行时权限，通知开关在系统设置里，只能检测 + 引导
        showSettingsGuideIfDue(act);
    }

    /** 系统权限申请框的结果回来了 */
    public static void onPermissionResult(Activity act, boolean granted) {
        if (act == null) {
            return;
        }
        // 系统把这个状态写下去有一点点延迟，等半秒再判断，
        // 否则会出现"用户点了允许，我们却说他没开"的乌龙
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            try {
                if (act.isFinishing() || act.isDestroyed()) {
                    return;
                }
                if (isEnabled(act)) {
                    ensureChannel(act);
                    return;
                }
                if (granted) {
                    // 回调说给了、状态还没刷新：这次就当他开了，别再打扰
                    return;
                }
                if (Build.VERSION.SDK_INT >= 33 && shouldShowRationale(act)) {
                    return;   // 系统还允许再问，等他下次自己点
                }
                showSettingsGuideIfDue(act);
            } catch (Throwable ignored) {
            }
        }, 600);
    }

    /** 打开本应用的通知设置页 */
    public static void openNotificationSettings(Context ctx) {
        try {
            Intent i;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.getPackageName());
            } else {
                i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + ctx.getPackageName()));
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Exception e) {
            Toast.makeText(ctx, "请到「设置 → 应用 → 青橙浏览器 → 通知」里手动开启",
                    Toast.LENGTH_LONG).show();
        }
    }

    // ============================================================

    private static void showSettingsGuide(final Activity act) {
        QCDialog.confirm(act, "开启消息通知",
                "青橙现在发不出通知：下载完成、新版本发布这些提醒你都收不到。\n\n"
                        + "到系统设置里把「通知」打开就可以了。",
                "去开启", "以后再说",
                () -> openNotificationSettings(act), null);
    }

    /**
     * 引导弹窗的频率限制：最多一天一次。
     *
     * 用户可能只是暂时不想开，每次打开浏览器都被念一遍会很烦；
     * 但完全不提，他又不知道自己收不到提醒。一天一次是个折中。
     */
    private static void showSettingsGuideIfDue(Activity act) {
        long last = sp(act).getLong(K_GUIDE_AT, 0L);
        if (System.currentTimeMillis() - last < GUIDE_INTERVAL) {
            return;
        }
        sp(act).edit().putLong(K_GUIDE_AT, System.currentTimeMillis()).apply();
        showSettingsGuide(act);
    }

    /** 系统还允许弹权限申请框吗（少数机型/定制系统会抛异常，按"可以"处理） */
    private static boolean shouldShowRationale(Activity act) {
        if (Build.VERSION.SDK_INT < 33) {
            return true;
        }
        try {
            return act.shouldShowRequestPermissionRationale(
                    Manifest.permission.POST_NOTIFICATIONS);
        } catch (Throwable t) {
            return true;
        }
    }

    private static SharedPreferences sp(Context ctx) {
        return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    private static boolean askedBefore(Context ctx) {
        try {
            return sp(ctx).getBoolean(K_ASKED, false);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void markAsked(Context ctx) {
        try {
            sp(ctx).edit().putBoolean(K_ASKED, true).apply();
        } catch (Throwable ignored) {
        }
    }
}
