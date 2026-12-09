package com.qingcheng.browser;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.net.wifi.WifiNetworkSuggestion;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import androidx.annotation.RequiresApi;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * WiFi 二维码的解析与连接。
 *
 * 二维码的格式是国际通用的：
 *   WIFI:T:WPA;S:网络名;P:密码;H:false;;
 * 其中 T 是加密方式（WPA / WEP / nopass），S 是名称，P 是密码，
 * H 表示是不是隐藏网络。名称和密码里的 ; , : \ 会被反斜杠转义。
 *
 * 「写进系统设置」这件事各版本差别很大：
 *   - 安卓 10 及以上：官方只允许 App 提交"网络建议"（WifiNetworkSuggestion），
 *     系统会把它记进 WLAN 列表，靠近这个网络时自动连；
 *   - 安卓 7~9：还能直接用 WifiConfiguration 把网络存进系统。
 * 所以这里按版本分开处理，安卓 10 以上不要再想着偷偷改系统配置。
 */
public final class WifiQr {

    /** 解析出来的一条 WiFi 信息 */
    public static class Info {
        public String ssid = "";
        public String password = "";
        /** WPA / WEP / nopass */
        public String type = "WPA";
        public boolean hidden;
        public String raw = "";

        public boolean isOpen() {
            return "nopass".equalsIgnoreCase(type) || password.isEmpty();
        }

        public boolean isWep() {
            return "WEP".equalsIgnoreCase(type);
        }

        /** 给用户看的加密方式 */
        public String typeLabel() {
            if (isOpen()) {
                return "不加密（开放网络）";
            }
            if (isWep()) {
                return "WEP";
            }
            return "WPA/WPA2";
        }
    }

    /** 操作系统返回值：ok=false 时 message 是要给用户看的话 */
    public static class Result {
        public final boolean ok;
        public final String message;

        Result(boolean ok, String message) {
            this.ok = ok;
            this.message = message;
        }
    }

    /** 连接结果回调 */
    public interface ConnectCallback {
        void onConnected(String ssid);

        void onFailed(String message);
    }

    /** 是不是 WiFi 二维码 */
    public static boolean looksLikeWifi(String text) {
        return text != null && text.trim().toUpperCase(Locale.ROOT).startsWith("WIFI:");
    }

    // ============================================================
    //  解析
    // ============================================================

    public static Info parse(String raw) {
        Info info = new Info();
        info.raw = raw == null ? "" : raw;
        if (raw == null) {
            return info;
        }
        String text = raw.trim();
        if (text.toUpperCase(Locale.ROOT).startsWith("WIFI:")) {
            text = text.substring(5);
        }

        // 按分号切成一段段 "k:value"，但要尊重反斜杠转义
        List<String> tokens = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < text.length()) {
                cur.append(text.charAt(++i));   // 转义：原样收下下一个字符
                continue;
            }
            if (c == ';') {
                tokens.add(cur.toString());
                cur.setLength(0);
                continue;
            }
            cur.append(c);
        }
        if (cur.length() > 0) {
            tokens.add(cur.toString());
        }

        for (String token : tokens) {
            int idx = token.indexOf(':');
            if (idx <= 0) {
                continue;
            }
            String key = token.substring(0, idx).trim().toUpperCase(Locale.ROOT);
            String value = token.substring(idx + 1);
            switch (key) {
                case "S":
                    info.ssid = value;
                    break;
                case "P":
                    info.password = value;
                    break;
                case "T":
                    info.type = value.isEmpty() ? "nopass" : value;
                    break;
                case "H":
                    info.hidden = "true".equalsIgnoreCase(value);
                    break;
                default:
                    break;
            }
        }
        return info;
    }

    // ============================================================
    //  写进系统的 WLAN 设置
    // ============================================================

    /**
     * 把这个网络保存到系统的 WLAN 列表里。
     *
     * 安卓 10 及以上是"网络建议"（系统会记下来，靠近时自动连），
     * 安卓 9 及以下是直接存配置。失败时返回带原因的 Result。
     */
    public static Result save(Context ctx, Info info) {
        if (info == null || info.ssid == null || info.ssid.trim().isEmpty()) {
            return new Result(false, "这个二维码里没有 WiFi 名称");
        }
        WifiManager wm = wifiManager(ctx);
        if (wm == null) {
            return new Result(false, "这台手机没有 WiFi 模块");
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return saveSuggestion(wm, info);
        }
        return saveLegacy(wm, info);
    }

    /** 安卓 10+：提交网络建议 */
    @RequiresApi(api = Build.VERSION_CODES.Q)
    private static Result saveSuggestion(WifiManager wm, Info info) {
        if (info.isWep()) {
            return new Result(false,
                    "WEP 加密的网络系统不允许自动保存，请到「设置 → WLAN」里手动连接");
        }
        try {
            WifiNetworkSuggestion.Builder builder =
                    new WifiNetworkSuggestion.Builder().setSsid(info.ssid);
            if (!info.isOpen()) {
                builder.setWpa2Passphrase(info.password);
            }
            if (info.hidden) {
                builder.setIsHiddenSsid(true);
            }
            int status = wm.addNetworkSuggestions(
                    Collections.singletonList(builder.build()));
            if (status == WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS) {
                return new Result(true, "已保存到系统 WLAN，进入该网络范围会自动连接");
            }
            if (status == 3) {   // 已经存过了（ERROR_ADD_DUPLICATE）
                return new Result(true, "这个 WiFi 之前已经保存过了");
            }
            String reason;
            switch (status) {
                case 2:
                    reason = "系统不允许本应用保存 WiFi";
                    break;
                case 4:
                    reason = "保存的 WiFi 数量已到上限";
                    break;
                case 7:
                    reason = "密码格式不对，请核对二维码";
                    break;
                default:
                    reason = "系统返回错误码 " + status;
            }
            return new Result(false, "保存失败：" + reason);
        } catch (SecurityException e) {
            return new Result(false, "没有 WiFi 权限，请在系统设置里允许后重试");
        } catch (Throwable t) {
            return new Result(false, "保存失败：" + t.getMessage());
        }
    }

    /** 安卓 7~9：直接存进系统配置 */
    @SuppressWarnings("deprecation")
    private static Result saveLegacy(WifiManager wm, Info info) {
        try {
            WifiConfiguration cfg = new WifiConfiguration();
            cfg.SSID = quote(info.ssid);
            if (info.isOpen()) {
                cfg.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
            } else if (info.isWep()) {
                cfg.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
                cfg.wepKeys[0] = quote(info.password);
                cfg.wepTxKeyIndex = 0;
            } else {
                cfg.preSharedKey = quote(info.password);
                cfg.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK);
            }
            if (info.hidden) {
                cfg.hiddenSSID = true;
            }

            int netId = wm.addNetwork(cfg);
            if (netId == -1) {
                // 已经存在同名的：改成更新那条配置
                List<WifiConfiguration> old = wm.getConfiguredNetworks();
                if (old != null) {
                    for (WifiConfiguration c : old) {
                        if (c.SSID != null && c.SSID.equals(cfg.SSID)) {
                            cfg.networkId = c.networkId;
                            wm.updateNetwork(cfg);
                            netId = c.networkId;
                            break;
                        }
                    }
                }
            }
            if (netId == -1) {
                return new Result(false, "保存失败，请到「设置 → WLAN」里手动添加");
            }
            wm.saveConfiguration();
            return new Result(true, "已保存到系统的 WLAN 列表");
        } catch (SecurityException e) {
            return new Result(false, "没有 WiFi 权限，请在系统设置里允许后重试");
        } catch (Throwable t) {
            return new Result(false, "保存失败：" + t.getMessage());
        }
    }

    // ============================================================
    //  立即连接
    // ============================================================

    /** 上一次连接请求的回调，连接成功后要一直留着（撤销就会断开） */
    private static ConnectivityManager.NetworkCallback activeCallback;
    private static ConnectivityManager activeCm;

    /**
     * 立即连接这个 WiFi。
     *
     * 安卓 10+ 走系统标准流程：弹出确认框，同意后这次连接交给本应用使用；
     * 安卓 9 及以下直接把已保存的网络启用并重连。
     */
    public static void connect(Activity act, Info info, ConnectCallback cb) {
        if (info == null || info.ssid == null || info.ssid.trim().isEmpty()) {
            cb.onFailed("这个二维码里没有 WiFi 名称");
            return;
        }
        if (info.isWep() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            cb.onFailed("WEP 加密的网络系统不支持自动连接，请到 WLAN 设置里手动连接");
            return;
        }

        WifiManager wm = wifiManager(act);
        if (wm != null && !wm.isWifiEnabled()) {
            cb.onFailed("手机 WLAN 是关着的，请先在系统设置里打开");
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            connectSpecifier(act, info, cb);
        } else {
            connectLegacy(wm, info, cb);
        }
    }

    /** 安卓 10+：WifiNetworkSpecifier + requestNetwork */
    @RequiresApi(api = Build.VERSION_CODES.Q)
    private static void connectSpecifier(Activity act, Info info, ConnectCallback cb) {
        ConnectivityManager cm =
                (ConnectivityManager) act.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            cb.onFailed("无法连接 WiFi");
            return;
        }
        try {
            WifiNetworkSpecifier.Builder builder =
                    new WifiNetworkSpecifier.Builder().setSsid(info.ssid);
            if (!info.isOpen()) {
                try {
                    builder.setWpa2Passphrase(info.password);
                } catch (IllegalArgumentException badPass) {
                    // 个别路由器是 WPA3，密码校验规则不一样，换一种再试
                    builder.setWpa3Passphrase(info.password);
                }
            }

            NetworkRequest request = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .setNetworkSpecifier(builder.build())
                    .build();

            // 之前的请求先撤掉，同一时间只留一个
            releaseActiveRequest();

            final ConnectivityManager.NetworkCallback callback =
                    new ConnectivityManager.NetworkCallback() {
                        @Override
                        public void onAvailable(Network network) {
                            new Handler(Looper.getMainLooper()).post(
                                    () -> cb.onConnected(info.ssid));
                        }

                        @Override
                        public void onUnavailable() {
                            activeCallback = null;
                            new Handler(Looper.getMainLooper()).post(
                                    () -> cb.onFailed("连接失败，可能是密码不对或信号太弱"));
                        }
                    };

            activeCm = cm;
            activeCallback = callback;
            cm.requestNetwork(request, callback, 60 * 1000);   // 60 秒还没连上就算失败
        } catch (SecurityException e) {
            cb.onFailed("没有 WiFi 权限，请在系统设置里允许后重试");
        } catch (Throwable t) {
            cb.onFailed("连接失败：" + t.getMessage());
        }
    }

    /** 安卓 7~9：启用并重连已保存的网络 */
    @SuppressWarnings("deprecation")
    @SuppressLint("MissingPermission")
    private static void connectLegacy(WifiManager wm, Info info, ConnectCallback cb) {
        if (wm == null) {
            cb.onFailed("这台手机没有 WiFi 模块");
            return;
        }
        Result saved = saveLegacy(wm, info);
        if (!saved.ok) {
            cb.onFailed(saved.message);
            return;
        }
        try {
            String target = quote(info.ssid);
            List<WifiConfiguration> list = wm.getConfiguredNetworks();
            if (list != null) {
                for (WifiConfiguration c : list) {
                    if (target.equals(c.SSID)) {
                        wm.disconnect();
                        wm.enableNetwork(c.networkId, true);
                        wm.reconnect();
                        new Handler(Looper.getMainLooper()).postDelayed(
                                () -> cb.onConnected(info.ssid), 1500);
                        return;
                    }
                }
            }
            cb.onFailed("连接失败，请到「设置 → WLAN」里手动连接");
        } catch (Throwable t) {
            cb.onFailed("连接失败：" + t.getMessage());
        }
    }

    /** 撤掉上一次的 WiFi 请求（换网络或页面结束时用） */
    public static void releaseActiveRequest() {
        if (activeCallback != null && activeCm != null) {
            try {
                activeCm.unregisterNetworkCallback(activeCallback);
            } catch (Throwable ignored) {
            }
        }
        activeCallback = null;
        activeCm = null;
    }

    /** 打开系统的 WLAN 设置页，用户想自己看/自己改的时候用 */
    public static void openWifiSettings(Context ctx) {
        try {
            Intent i = new Intent(Settings.ACTION_WIFI_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Exception ignored) {
        }
    }

    // ============================================================

    private static WifiManager wifiManager(Context ctx) {
        try {
            return (WifiManager) ctx.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
        } catch (Exception e) {
            return null;
        }
    }

    /** 系统要求 SSID / 密码带双引号，里面原有的引号要转义 */
    private static String quote(String s) {
        return "\"" + (s == null ? "" : s.replace("\"", "\\\"")) + "\"";
    }
}
