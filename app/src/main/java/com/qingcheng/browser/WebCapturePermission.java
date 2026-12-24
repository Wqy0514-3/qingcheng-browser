package com.qingcheng.browser;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Looper;
import android.provider.Settings;
import android.webkit.PermissionRequest;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 网页调用麦克风 / 摄像头（navigator.mediaDevices.getUserMedia）的授权管家（v1.0.43）。
 *
 * 为什么单独拆一个类：
 *   WebView 默认把网页发来的采集请求一律回绝（WebChromeClient 不实现 onPermissionRequest
 *   就等于拒绝），所以网页里的录音、拍视频、视频通话在青橙里全部用不了。
 *   授权要同时过两道关：① 用户同意这个网站用 → ② 安卓系统给 App 运行时权限。
 *   整套流程和状态都收在这个类里，BrowserActivity 里只留一行转发，方便维护。
 *
 * 一次授权的完整流程：
 *   网页 getUserMedia()
 *     → 内核回调 BrowserActivity 里 WebChromeClient 的 onPermissionRequest(request)
 *     → 这里先看本次浏览有没有对这个网站表过态（允许/拒绝过就照办，不重复弹窗）
 *     → 没表过态：弹青橙自己的确认框「网站想使用麦克风/摄像头」
 *     → 用户点「允许」：缺哪个系统权限就向系统申请哪个（麦克风 RECORD_AUDIO / 摄像头 CAMERA）
 *     → 系统也给了：request.grant(对应资源)，网页这才真正拿到麦克风/摄像头
 *     → 任何一步被拒绝：request.deny()，网页会收到"没有权限"的错误
 *   用户把系统权限彻底关掉（系统不再弹申请框）时：提示并引导去系统设置里开启。
 *
 * 注意：getUserMedia 只在「安全网站」（https:// 或 localhost）上可用，
 * 这是 Chromium 内核定下的规矩，http 明文网站拿不到麦克风/摄像头，不是青橙的限制。
 */
public final class WebCapturePermission {

    /** 麦克风资源（网页 request.getResources() 里原样给过来的字符串） */
    private static final String RES_AUDIO = PermissionRequest.RESOURCE_AUDIO_CAPTURE;
    /** 摄像头资源 */
    private static final String RES_VIDEO = PermissionRequest.RESOURCE_VIDEO_CAPTURE;

    private final ComponentActivity activity;
    /** 安卓系统的运行时权限申请器：结果异步回到 onSystemResult */
    private final ActivityResultLauncher<String[]> systemLauncher;

    /** 本次浏览期间用户「允许过」的网站+资源（key 见 rememberKey） */
    private final Set<String> allowed = new HashSet<>();
    /** 本次浏览期间用户「拒绝过」的网站+资源 */
    private final Set<String> denied = new HashSet<>();

    // ---------- 正在处理中的那一个网页请求（同一时刻只留一个） ----------
    private PermissionRequest pendingRequest;
    private String pendingOriginKey;        // 网站标识（记允许/拒绝用）
    private String pendingHost;             // 显示给用户看的网站名
    private List<String> pendingWanted;     // 这次请求里的全部有效资源
    private List<String> pendingAsk;        // 这次需要用户新点头的资源

    public WebCapturePermission(ComponentActivity activity) {
        this.activity = activity;
        // 必须在页面进入 STARTED 之前注册（onCreate 里 new 出来正好满足）
        this.systemLauncher = activity.registerForActivityResult(
                new ActivityResultContracts.RequestMultiplePermissions(), this::onSystemResult);
    }

    /**
     * 网页请求使用麦克风/摄像头时调用（由 WebChromeClient.onPermissionRequest 转发）。
     * 可能在任意线程回调，这里统一切回主线程处理。
     */
    public void handle(final PermissionRequest request) {
        if (request == null) {
            return;
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            activity.runOnUiThread(() -> handle(request));
            return;
        }
        if (activity.isFinishing() || activity.isDestroyed()) {
            safeDeny(request);
            return;
        }
        // 上一次还没答完又来了新的（网页刷新、重试）：旧的先回绝，避免两个请求的回调串掉
        denyPending();

        // 1. 只认麦克风和摄像头；受保护媒体、MIDI 等青橙不支持 → 直接拒绝
        List<String> wanted = supportedResources(request.getResources());
        if (wanted.isEmpty()) {
            safeDeny(request);
            return;
        }

        // v1.1.0 安全整改：统一做来源校验——麦克风 / 摄像头只信任 https（或本机）来源；
        // 明文 http 页面、空来源、非法来源直接拒绝，连弹窗都不弹
        if (!UrlSafety.isSecureOrigin(request.getOrigin())) {
            safeDeny(request);
            return;
        }

        String key = originKey(request.getOrigin());
        String host = originHost(request.getOrigin());

        // 2. 本次浏览里已经表过态的：拒绝过的直接回绝，不再骚扰；允许过的不用再问
        List<String> toAsk = new ArrayList<>();
        for (String res : wanted) {
            String k = rememberKey(key, res);
            if (denied.contains(k)) {
                safeDeny(request);
                return;
            }
            if (!allowed.contains(k)) {
                toAsk.add(res);
            }
        }
        if (toAsk.isEmpty()) {
            // 全都在本次浏览里允许过了：只要系统权限还在就直接放行
            grantOrAskSystem(request, wanted);
            return;
        }

        // 3. 还有没点头的：弹青橙自己的确认框问一句
        askUser(request, wanted, toAsk, key, host);
    }

    /** 浏览页销毁时调用：还挂着的网页请求直接回绝，免得内核一直等一个不会来的答复 */
    public void cancelPending() {
        denyPending();
    }

    // ============================================================
    //  第一关：问用户「让不让这个网站用」
    // ============================================================

    private void askUser(PermissionRequest request, List<String> wanted, List<String> toAsk,
                         String key, String host) {
        pendingRequest = request;
        pendingOriginKey = key;
        pendingHost = host;
        pendingWanted = wanted;
        pendingAsk = toAsk;

        String what = describe(toAsk);          // 麦克风 / 摄像头 / 麦克风和摄像头
        String purpose = purposeOf(toAsk);
        QCDialog.confirm(activity,
                "网站想使用" + what,
                "「" + host + "」想使用你的" + what + "（" + purpose + "）。\n\n"
                        + "只有你点「允许」后，它才能开始采集。",
                "允许", "拒绝",
                this::onUserAllow,
                this::onUserDeny);
    }

    /** 用户在确认框里点了「允许」 */
    private void onUserAllow() {
        if (pendingRequest == null || pendingWanted == null) {
            return;
        }
        if (pendingAsk != null && pendingOriginKey != null) {
            for (String res : pendingAsk) {
                allowed.add(rememberKey(pendingOriginKey, res));
            }
        }
        grantOrAskSystem(pendingRequest, pendingWanted);
    }

    /** 用户在确认框里点了「拒绝」（或按返回键关掉了弹窗） */
    private void onUserDeny() {
        if (pendingRequest == null) {
            return;
        }
        if (pendingAsk != null && pendingOriginKey != null) {
            for (String res : pendingAsk) {
                denied.add(rememberKey(pendingOriginKey, res));
            }
        }
        denyPending();
    }

    // ============================================================
    //  第二关：安卓系统给没给 App 权限
    // ============================================================

    /**
     * 用户已经同意网站用了：检查系统权限。
     * 已经有的不用再弹系统框；缺哪个就向系统申请哪个；一个都不缺就直接放行。
     */
    private void grantOrAskSystem(PermissionRequest request, List<String> wanted) {
        List<String> missing = new ArrayList<>();
        for (String res : wanted) {
            String perm = permissionOf(res);
            if (perm != null
                    && ContextCompat.checkSelfPermission(activity, perm) != PackageManager.PERMISSION_GRANTED
                    && !missing.contains(perm)) {
                missing.add(perm);
            }
        }
        if (missing.isEmpty()) {
            clearPending();
            safeGrant(request, wanted);
            return;
        }
        // 等系统结果期间，把请求继续挂在 pendingRequest 上
        pendingRequest = request;
        pendingWanted = wanted;
        try {
            systemLauncher.launch(missing.toArray(new String[0]));
        } catch (Throwable t) {
            // 页面状态不允许再弹系统框（极少见）：按拒绝处理
            denyPending();
        }
    }

    /** 系统权限申请框的结果回来了 */
    private void onSystemResult(Map<String, Boolean> result) {
        PermissionRequest request = pendingRequest;
        List<String> wanted = pendingWanted;
        clearPending();
        if (request == null || wanted == null) {
            return;
        }
        if (activity.isFinishing() || activity.isDestroyed()) {
            safeDeny(request);
            return;
        }

        // 以系统此刻的真实权限状态为准（个别机型回调的布尔值和实际落盘状态不一致）
        List<String> granted = new ArrayList<>();
        List<String> refusedPerms = new ArrayList<>();
        for (String res : wanted) {
            String perm = permissionOf(res);
            if (perm == null
                    || ContextCompat.checkSelfPermission(activity, perm) == PackageManager.PERMISSION_GRANTED) {
                granted.add(res);
            } else if (!refusedPerms.contains(perm)) {
                refusedPerms.add(perm);
            }
        }

        if (granted.isEmpty()) {
            safeDeny(request);
            guideToSettings(refusedPerms);
            return;
        }
        // 申请了几项只给了其中一部分（比如只给了麦克风、没给摄像头）：把给到的先放行
        safeGrant(request, granted);
        if (!refusedPerms.isEmpty()) {
            Toast.makeText(activity,
                    "没有" + joinNames(refusedPerms) + "权限，网页这次只能使用已允许的那一项",
                    Toast.LENGTH_SHORT).show();
            guideToSettings(refusedPerms);
        }
    }

    /**
     * 系统权限被彻底关掉时（用户选了「不再询问」，系统以后不再弹申请框）：
     * 弹一句说明并给个「去设置」的入口。只是这次点了不允许的，下次点还会再问，不打扰。
     */
    private void guideToSettings(List<String> perms) {
        List<String> blocked = new ArrayList<>();
        for (String perm : perms) {
            try {
                if (!activity.shouldShowRequestPermissionRationale(perm)) {
                    blocked.add(perm);
                }
            } catch (Throwable ignored) {
                // 个别定制系统查这个会抛异常，就不劝去设置了
            }
        }
        if (blocked.isEmpty()) {
            return;
        }
        String names = joinNames(blocked);   // 麦克风 / 摄像头 / 麦克风、摄像头
        QCDialog.confirm(activity, "需要" + names + "权限",
                "网页想使用" + names + "，但青橙的「" + names + "」权限被关掉了，系统不会再弹窗。\n\n"
                        + "到系统设置里把「" + names + "」权限打开，再让网页重试即可。",
                "去设置", "取消",
                this::openAppSettings, null);
    }

    /** 打开本应用的系统设置页（权限开关就在里面） */
    private void openAppSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + activity.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(i);
        } catch (Exception e) {
            Toast.makeText(activity, "请到「设置 → 应用 → 青橙浏览器 → 权限」里手动开启",
                    Toast.LENGTH_LONG).show();
        }
    }

    // ============================================================
    //  小工具
    // ============================================================

    /** 从网页请求的资源里挑出青橙支持的（麦克风、摄像头），其余忽略 */
    private static List<String> supportedResources(String[] resources) {
        List<String> list = new ArrayList<>();
        if (resources == null) {
            return list;
        }
        for (String r : resources) {
            if ((RES_AUDIO.equals(r) || RES_VIDEO.equals(r)) && !list.contains(r)) {
                list.add(r);
            }
        }
        return list;
    }

    /** 网页资源 → 安卓系统权限名；不认识的资源返回 null（不需要系统权限） */
    private static String permissionOf(String resource) {
        if (RES_AUDIO.equals(resource)) {
            return Manifest.permission.RECORD_AUDIO;
        }
        if (RES_VIDEO.equals(resource)) {
            return Manifest.permission.CAMERA;
        }
        return null;
    }

    /** 系统权限名 → 用户看得懂的名字 */
    private static String permissionName(String perm) {
        if (Manifest.permission.RECORD_AUDIO.equals(perm)) {
            return "麦克风";
        }
        if (Manifest.permission.CAMERA.equals(perm)) {
            return "摄像头";
        }
        return "相关";
    }

    private static String joinNames(List<String> perms) {
        StringBuilder sb = new StringBuilder();
        for (String p : perms) {
            if (sb.length() > 0) {
                sb.append("、");
            }
            sb.append(permissionName(p));
        }
        return sb.toString();
    }

    /** 资源列表 → 「麦克风 / 摄像头 / 麦克风和摄像头」 */
    private static String describe(List<String> resources) {
        boolean audio = resources.contains(RES_AUDIO);
        boolean video = resources.contains(RES_VIDEO);
        if (audio && video) {
            return "麦克风和摄像头";
        }
        return audio ? "麦克风" : "摄像头";
    }

    /** 资源列表 → 给用户看的用途说明 */
    private static String purposeOf(List<String> resources) {
        boolean audio = resources.contains(RES_AUDIO);
        boolean video = resources.contains(RES_VIDEO);
        if (audio && video) {
            return "录音、拍照、拍视频、视频通话等";
        }
        return audio ? "录音、语音输入、语音通话等" : "拍照、拍视频、视频通话等";
    }

    /** 「网站 + 资源」的记忆键 */
    private static String rememberKey(String originKey, String resource) {
        return originKey + "|" + resource;
    }

    /** 网站标识：协议 + 域名 + 端口（区分不同网站，也区分 http/https） */
    private static String originKey(Uri origin) {
        if (origin == null) {
            return "";
        }
        String scheme = origin.getScheme() == null ? "" : origin.getScheme().toLowerCase(Locale.ROOT);
        String host = origin.getHost() == null ? "" : origin.getHost().toLowerCase(Locale.ROOT);
        int port = origin.getPort();
        return port > 0 ? scheme + "://" + host + ":" + port : scheme + "://" + host;
    }

    /** 显示给用户看的网站名：只取域名，够明白又不啰嗦 */
    private static String originHost(Uri origin) {
        if (origin == null) {
            return "这个网站";
        }
        String host = origin.getHost();
        if (host != null && !host.isEmpty()) {
            return host;
        }
        String s = origin.toString();
        return s.isEmpty() ? "这个网站" : s;
    }

    private void clearPending() {
        pendingRequest = null;
        pendingOriginKey = null;
        pendingHost = null;
        pendingWanted = null;
        pendingAsk = null;
    }

    private void denyPending() {
        PermissionRequest r = pendingRequest;
        clearPending();
        if (r != null) {
            safeDeny(r);
        }
    }

    /** 放行网页请求：只放行它自己要的那几项 */
    private static void safeGrant(PermissionRequest request, List<String> resources) {
        try {
            request.grant(resources.toArray(new String[0]));
        } catch (Throwable ignored) {
            // 网页已经走了或请求已失效：内核会自己收尾
        }
    }

    private static void safeDeny(PermissionRequest request) {
        try {
            request.deny();
        } catch (Throwable ignored) {
            // 同上
        }
    }
}