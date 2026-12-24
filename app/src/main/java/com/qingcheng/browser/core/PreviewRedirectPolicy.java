package com.qingcheng.browser.core;

import java.net.URL;
import java.util.Locale;
import java.util.Set;

/**
 * 网页文件预览（Previewer）的重定向安全策略（v1.1.0 引入，v1.3.0 拆出纯 Java 便于自动化测试）。
 *
 * 规则：
 *   1. 只允许 http / https，且必须能解析出主机名；
 *   2. 最多跟随 MAX_REDIRECTS 次重定向，发现循环地址立刻终止；
 *   3. 只有「同源」且「没有 https→http 降级」时才允许携带 Cookie / Authorization / Referer。
 */
public final class PreviewRedirectPolicy {

    /** 最多跟随多少次重定向：超过就放弃预览，退回普通下载 */
    public static final int MAX_REDIRECTS = 5;

    private PreviewRedirectPolicy() {
    }

    public static boolean isRedirectCode(int code) {
        return code == 301 || code == 302 || code == 303 || code == 307 || code == 308;
    }

    public static boolean isHttpOrHttps(String url) {
        String o = originOf(url);
        return o != null;
    }

    public static boolean isHttps(String url) {
        if (url == null) {
            return false;
        }
        try {
            URL u = new URL(url.trim());
            return "https".equalsIgnoreCase(u.getProtocol());
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 计算来源标识 scheme://host 或 scheme://host:port；默认端口 80/443 省略。
     * 非 http(s)、没有主机名、解析失败都返回 null。
     */
    public static String originOf(String url) {
        if (url == null) {
            return null;
        }
        try {
            URL u = new URL(url.trim());
            String scheme = u.getProtocol() == null ? "" : u.getProtocol().toLowerCase(Locale.ROOT);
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
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 这一跳能不能带敏感请求头（Cookie / Authorization / Referer）：
     * 必须和起始地址同源，且不能从 https 降级到 http。
     */
    public static boolean maySendSensitive(String startOrigin, boolean startHttps,
                                           String currentOrigin, String currentUrl) {
        if (startOrigin == null || currentOrigin == null) {
            return false;
        }
        boolean sameOrigin = startOrigin.equals(currentOrigin);
        boolean downgraded = startHttps && !isHttps(currentUrl);
        return sameOrigin && !downgraded;
    }

    /**
     * 根据当前地址和 Location 头算出下一跳的绝对地址；
     * Location 为空、解析失败或目标不是合法 http(s) 地址时返回 null。
     */
    public static String resolveNext(String currentUrl, String location) {
        if (location == null || location.trim().isEmpty()) {
            return null;
        }
        try {
            URL base = new URL(currentUrl);
            String next = new URL(base, location.trim()).toString();
            return originOf(next) == null ? null : next;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 是否已经走过这个地址（循环跳转检测）。不在 visited 里时返回 false（调用方随后应 add）。
     */
    public static boolean isLoop(Set<String> visited, String url) {
        return visited == null || url == null || visited.contains(url);
    }
}