package com.qingcheng.browser.core;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URL;
import java.util.Locale;

/**
 * 应用更新链路的纯 Java 校验规则（v1.2.0 引入，v1.3.0 阶段 5 从 UpdateChecker 拆出便于自动化测试）。
 *
 * 规则：
 *   - 更新检查 / 下载地址必须是 HTTPS、域名精确命中自家白名单、不允许 userInfo 混淆；
 *   - APK 下载地址还要求路径以 .apk 结尾；
 *   - SHA-256 必须是 64 位十六进制串；
 *   - 服务器给的文件名要清洗掉路径成分与危险字符。
 */
public final class UpdatePolicy {

    /** 受信任的自家域名（精确匹配，不做后缀通配） */
    public static final String[] ALLOWED_HOSTS = {
            "www.myqykj.com",
            "myqykj.com",
            "www.qy69.cn",
            "qy69.cn"
    };
    /** 地址长度上限 */
    public static final int MAX_URL_LENGTH = 512;
    /** version.json 最大读取字节数 */
    public static final int MAX_JSON_BYTES = 64 * 1024;

    private UpdatePolicy() {
    }

    public static boolean isAllowedHost(String host) {
        if (host == null) {
            return false;
        }
        String h = host.toLowerCase(Locale.ROOT);
        for (String allowed : ALLOWED_HOSTS) {
            if (allowed.equals(h)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 校验地址：必须是 HTTPS、域名在白名单内、不允许带 userInfo 混淆写法；
     * requireApk=true 时还要求路径以 .apk 结尾（APK 下载地址专用）。
     */
    public static boolean isAllowedHttpsUrl(String urlStr, boolean requireApk) {
        if (urlStr == null || urlStr.isEmpty() || urlStr.length() > MAX_URL_LENGTH) {
            return false;
        }
        try {
            URL u = new URL(urlStr);
            if (!"https".equalsIgnoreCase(u.getProtocol())) {
                return false;
            }
            if (!isAllowedHost(u.getHost())) {
                return false;
            }
            if (u.getUserInfo() != null) {
                return false;
            }
            if (requireApk) {
                String path = u.getPath();
                if (path == null || !path.toLowerCase(Locale.ROOT).endsWith(".apk")) {
                    return false;
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 是不是合法的 SHA-256 十六进制串（64 位） */
    public static boolean isSha256Hex(String s) {
        if (s == null || s.length() != 64) {
            return false;
        }
        for (int i = 0; i < 64; i++) {
            char c = s.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    /** 读取输入流，超过 maxBytes 返回 null；无论成功失败都关闭流 */
    public static byte[] readLimited(InputStream in, int maxBytes) throws java.io.IOException {
        if (in == null) {
            return null;
        }
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int len;
            while ((len = in.read(buf)) > 0) {
                if (bos.size() + len > maxBytes) {
                    return null;
                }
                bos.write(buf, 0, len);
            }
            return bos.toByteArray();
        } finally {
            try {
                in.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** 清洗服务器给的文件名：去掉路径成分/危险字符，过长截断，保证以 .apk 结尾 */
    public static String sanitizeApkName(String raw, String versionName) {
        String s = raw == null ? "" : raw.trim();
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0) {
            s = s.substring(slash + 1);
        }
        s = s.replaceAll("[\\x00-\\x1f\\\\/:*?\"<>|]", "_");
        if (s.length() > 80) {
            s = s.substring(s.length() - 80);
        }
        if (s.isEmpty() || s.startsWith(".") || !s.toLowerCase(Locale.ROOT).endsWith(".apk")) {
            s = "青橙浏览器-v" + versionName + ".apk";
        }
        return s;
    }
}