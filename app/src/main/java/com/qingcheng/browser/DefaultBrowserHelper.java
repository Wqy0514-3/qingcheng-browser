package com.qingcheng.browser;

import android.app.Activity;
import android.app.role.RoleManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.RequiresApi;

/**
 * 默认浏览器相关工具。
 *
 * 安卓 11（API 30）开始，系统有官方的"角色"机制：
 * App 可以告诉系统"我想当默认浏览器"，系统会弹出确认框让用户点同意。
 * 安卓 10 及更早没有这个机制，只能跳到系统的"默认应用"设置页，
 * 让用户自己手动选。
 *
 * 注意：能不能申请成功由用户决定，系统不允许 App 强行把自己设成默认浏览器。
 */
public class DefaultBrowserHelper {

    private static final String TAG = "DefaultBrowser";
    /** 青橙浏览器的包名 */
    private static final String PACKAGE_NAME = "com.qingcheng.browser";
    /**
     * 申请默认浏览器用的"请求编号"。
     *
     * 系统要求用 startActivityForResult 发起申请（不能用普通的 startActivity），
     * 这个编号用来在 onActivityResult 里认出"这是默认浏览器的申请结果"。
     */
    public static final int REQUEST_CODE_DEFAULT_BROWSER = 100;

    /**
     * 检查青橙是不是已经是系统的默认浏览器了。
     *
     * 安卓 11 以上直接问系统"浏览器这个角色是不是我的"；
     * 更早的版本就去看系统把 http 链接交给了哪个 App。
     */
    public static boolean isDefaultBrowser(Context context) {
        // 安卓 11 以上：问系统要"浏览器角色"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                RoleManager rm = context.getSystemService(RoleManager.class);
                if (rm != null && rm.isRoleHeld(RoleManager.ROLE_BROWSER)) {
                    return true;
                }
            } catch (Exception e) {
                // 有些定制系统这个接口会异常，往下走老办法判断
                Log.w(TAG, "判断浏览器角色失败：" + e);
            }
        }

        // 安卓 10 及以下：发一个 http 链接，看系统交给谁处理
        try {
            PackageManager pm = context.getPackageManager();
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse("http://example.com"));
            ResolveInfo info = pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
            if (info != null && info.activityInfo != null) {
                return PACKAGE_NAME.equals(info.activityInfo.packageName);
            }
        } catch (Exception e) {
            // 查询失败就当作不是默认浏览器，不影响使用
            Log.w(TAG, "查询默认浏览器失败：" + e);
        }
        return false;
    }

    /**
     * 申请成为默认浏览器。
     *
     * 会依次尝试好几种方式，只要有一种能用就把用户带过去，
     * 全部失败才提示用户手动去设置（避免出现"点了没反应"）。
     *
     * 顺序：
     *   1. 安卓 11+ 用官方"浏览器角色"申请（会弹系统确认框，体验最好）；
     *   2. 打不开的话，直接跳系统的"默认应用"设置页；
     *   3. 还不行就打开青橙自己的应用详情页；
     *   4. 连设置页都打不开，才弹窗给出手动操作步骤。
     */
    public static void request(Activity activity) {
        // 先给用户一个反馈，避免点了半天没反应以为是坏了
        Toast.makeText(activity, "正在打开默认浏览器设置…", Toast.LENGTH_SHORT).show();

        // ---------- 方式一：安卓 11 及以上的官方角色申请 ----------
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (requestByRole(activity)) {
                return;
            }
            Log.w(TAG, "官方角色申请没成功，改用跳设置页");
        }

        // ---------- 方式二：跳系统的"默认应用"设置页 ----------
        if (openDefaultAppsSettings(activity)) {
            return;
        }

        // ---------- 方式三：打开青橙自己的应用详情页 ----------
        if (openAppDetailSettings(activity)) {
            return;
        }

        // ---------- 方式四：连设置页都打不开，给用户指条明路 ----------
        // 用弹窗而不是一闪而过的提示，并直接给出能点的按钮
        QCDialog.confirm(activity, "请手动设置",
                "这台手机不支持自动跳转默认浏览器。\n\n"
                        + "手动操作路径：\n"
                        + "设置 → 应用 → 默认应用 → 浏览器 → 选「青橙浏览器」\n\n"
                        + "（不同手机的叫法可能略有差别，"
                        + "一般是「设置 → 应用 → 默认应用」或「设置 → 应用管理 → 默认应用」）",
                "打开应用详情页", "复制步骤",
                () -> openAppDetailSettings(activity),
                () -> copyManualSteps(activity));
    }

    /** 把手动操作步骤复制到剪贴板，方便用户照着做 */
    private static void copyManualSteps(Context context) {
        try {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager)
                            context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("操作步骤",
                        "设置 → 应用 → 默认应用 → 浏览器 → 选「青橙浏览器」"));
            }
            Toast.makeText(context, "操作步骤已复制", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Log.w(TAG, "复制步骤失败：" + e);
        }
    }

    /**
     * 用系统的"浏览器角色"申请（安卓 11+）。
     *
     * 前提条件（安卓 12 起强制要求）：
     *   处理网页的 Activity 必须 exported="true"，
     *   并且 launchMode 要是 singleTop 或 singleTask。
     *   这两条不满足，系统会直接判定不合格，申请没有任何反应。
     *   （这两条在我们的 AndroidManifest.xml 里都已经写好了）
     *
     * @return 成功发起申请返回 true；这台手机不支持返回 false
     */
    @RequiresApi(api = Build.VERSION_CODES.R)
    private static boolean requestByRole(final Activity activity) {
        RoleManager rm;
        try {
            rm = activity.getSystemService(RoleManager.class);
        } catch (Exception e) {
            Log.w(TAG, "取 RoleManager 失败：" + e);
            return false;
        }
        if (rm == null) {
            return false;
        }

        try {
            // 已经是了就不用再申请
            if (rm.isRoleHeld(RoleManager.ROLE_BROWSER)) {
                Toast.makeText(activity, "青橙浏览器已经是默认浏览器了", Toast.LENGTH_SHORT).show();
                return true;
            }
        } catch (Exception e) {
            Log.w(TAG, "检查角色失败：" + e);
        }

        try {
            // 这一句会弹出系统确认框（"是否将青橙浏览器设为默认浏览器"）
            Intent intent = rm.createRequestRoleIntent(RoleManager.ROLE_BROWSER);
            if (intent == null) {
                // 返回 null 说明青橙不满足当浏览器的条件，或者这台手机不支持
                Log.w(TAG, "系统没有返回申请界面（可能不满足条件或手机不支持）");
                return false;
            }
            // 关键：系统要求必须用 startActivityForResult 发起申请！
            // 实测发现（安卓12模拟器 logcat）：用普通 startActivity 启动时，
            // 系统的申请界面拿不到"是谁在申请"（package name 为 null），
            // 会直接报错退出，用户看到的就是"点了没反应"。
            // 用 startActivityForResult 后系统才能正确识别申请者，弹出选择框。
            activity.startActivityForResult(intent, REQUEST_CODE_DEFAULT_BROWSER);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "弹出角色申请界面失败：" + e);
            return false;
        }
    }

    /**
     * 跳到系统的"默认应用"设置页。
     *
     * 关键点（之前一直打不开的根因）：
     *   1. 之前给这些设置 intent 加了 CATEGORY_DEFAULT 和 EXTRA_PACKAGE_NAME，
     *      这些设置页其实只认"动作"，多加的条件会让它匹配不上，导致打不开。
     *   2. 之前用 resolveActivity() 先判断"有没有这个页面"，但这个方法
     *      默认只找带 DEFAULT 分类的页面，会误报"没有"，把本来能打开的方式跳过。
     *
     * 现在改成：直接尝试 startActivity，成功就返回，失败（抛异常）再试下一个。
     * 这样最可靠，不会被各种判断逻辑误导。
     *
     * @return 成功跳到设置页返回 true
     */
    private static boolean openDefaultAppsSettings(final Context context) {
        // 这几个都是打开"默认应用"设置页的入口，不同系统支持的不一样，
        // 所以都试一遍，哪个能用算哪个
        String[] actions = {
                Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, // 安卓 10+：默认应用列表（主流）
                "android.settings.MANAGE_DEFAULT_APPS",        // 另一个别名，部分手机才有
                "android.intent.action.CHANGE_DEFAULT",        // 老系统：直接弹选择默认应用的框
        };

        for (String action : actions) {
            // 注意：这里不要加 addCategory(DEFAULT)，也不要加 putExtra(EXTRA_PACKAGE_NAME)，
            // 只带一个"动作"，让系统自己去找对应的设置页
            if (tryStart(context, new Intent(action), action)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 兜底方案：打开青橙自己的应用详情页。
     * 这个页面在所有安卓手机上一定存在，
     * 上面通常就有"设为默认应用"的入口。
     */
    private static boolean openAppDetailSettings(final Context context) {
        Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        // 用 package: 开头告诉系统"我要看青橙这个应用的详情页"
        intent.setData(Uri.parse("package:" + context.getPackageName()));
        return tryStart(context, intent, "应用详情页");
    }

    /**
     * 尝试启动一个界面，成功返回 true，失败返回 false。
     *
     * 这是整个跳转逻辑的核心：直接用 try/catch 包住 startActivity，
     * 不提前用 resolveActivity 判断（那个判断在安卓 11+ 会误报）。
     * 真正打不开会抛 ActivityNotFoundException，抓到就返回 false 换下一种方式。
     */
    private static boolean tryStart(final Context context, final Intent intent, String desc) {
        try {
            // 从点击回调里启动别的界面，要加这个标记，否则可能报错
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            Log.i(TAG, "成功打开：" + desc);
            return true;
        } catch (ActivityNotFoundException e) {
            // 这台手机没有这个页面，很正常，继续试下一个
            Log.w(TAG, "这台手机没有「" + desc + "」页面，跳过");
            return false;
        } catch (Exception e) {
            // 其它意外错误也记下来，别让它把整个 App 弄崩
            Log.w(TAG, "打开「" + desc + "」失败：" + e);
            return false;
        }
    }
}
