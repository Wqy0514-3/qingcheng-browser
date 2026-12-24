package com.qingcheng.browser;

import android.net.Uri;

import java.util.Locale;

/**
 * 网址 / 来源（origin）校验的小工具（v1.1.0 安全整改新增）。
 *
 * 浏览器里很多安全检查最后都会落到同一个问题：
 *   "这个地址是什么协议？是哪个网站？和另一个地址是不是同一个来源？"
 * 以前这些判断散落在各个类里、写法也不统一，这里统一成一套规则：
 *
 *   1. 只把 http / https 当成"网页"；
 *   2. origin = 协议 + 主机名 + 端口（默认端口 80 / 443 省略），
 *      必须三个都相同才算同源；
 *   3. 主机名统一转小写，避免 EXAMPLE.com 和 example.com 被当成两个网站；
 *   4. 解析失败、没有主机名、非 http(s) 协议，一律返回 null / false。
 */
public final class UrlSafety {

    private UrlSafety() {
    }

    /** 取小写协议名；解析失败返回空串 */
    public static String schemeOf(String url) {
        if (url == null) {
            return "";
        }
        try {
            String s = Uri.parse(url.trim()).getScheme();
            return s == null ? "" : s.toLowerCase(Locale.ROOT);
        } catch (Throwable t) {
            return "";
        }
    }

    /** 是不是普通的网页地址（只认 http / https） */
    public static boolean isHttpOrHttps(String url) {
        String s = schemeOf(url);
        return "http".equals(s) || "https".equals(s);
    }

    /** 是不是 HTTPS 地址 */
    public static boolean isHttps(String url) {
        return "https".equals(schemeOf(url));
    }

    /** 取小写主机名；解析不到返回空串 */
    public static String hostOf(String url) {
        if (url == null) {
            return "";
        }
        try {
            String h = Uri.parse(url.trim()).getHost();
            return h == null ? "" : h.toLowerCase(Locale.ROOT);
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 计算来源标识：scheme://host 或 scheme://host:port。
     * 非 http(s)、没有主机名、解析失败都返回 null。
     */
    public static String originOf(String url) {
        if (url == null) {
            return null;
        }
        try {
            return originOf(Uri.parse(url.trim()));
        } catch (Throwable t) {
            return null;
        }
    }

    /** 从已经解析好的 Uri 计算来源标识，规则同上 */
    public static String originOf(Uri u) {
        if (u == null) {
            return null;
        }
        try {
            String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                return null;
            }
            if (host.isEmpty()) {
                return null;
            }
            int port = u.getPort();
            boolean defaultPort = port <= 0
                    || ("http".equals(scheme) && port == 80)
                    || ("https".equals(scheme) && port == 443);
            return defaultPort ? scheme + "://" + host : scheme + "://" + host + ":" + port;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 两个地址是不是同一个来源（协议、主机、端口全部相同） */
    public static boolean sameOrigin(String a, String b) {
        String oa = originOf(a);
        String ob = originOf(b);
        return oa != null && oa.equals(ob);
    }

    /**
     * 这个来源算不算"可信来源"：
     *   https 网站，或者本机地址（http://localhost / 127.0.0.1，浏览器规定本机也算安全上下文）。
     * 用于麦克风、摄像头、定位、自动填密码这类敏感能力的来源校验。
     */
    public static boolean isSecureOrigin(Uri origin) {
        if (origin == null) {
            return false;
        }
        try {
            String scheme = origin.getScheme() == null ? "" : origin.getScheme().toLowerCase(Locale.ROOT);
            String host = origin.getHost() == null ? "" : origin.getHost().toLowerCase(Locale.ROOT);
            if (host.isEmpty()) {
                return false;
            }
            if ("https".equals(scheme)) {
                return true;
            }
            return "http".equals(scheme)
                    && ("localhost".equals(host) || "127.0.0.1".equals(host) || "::1".equals(host));
        } catch (Throwable t) {
            return false;
        }
    }
}