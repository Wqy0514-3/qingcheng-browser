package com.qingcheng.browser;

import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * 电脑模式下，把「主文档 HTML」里的 viewport 在解析前就改成电脑宽度。
 *
 * 为什么需要它（v1.0.38 的关键修复）：
 *   以前的做法是页面加载后，用 JS 把 meta viewport 的 content 改成 width=1600。
 *   但 WebView 是在「解析到 meta viewport 那一刻」定下布局宽度的；等我们的脚本
 *   跑起来、把 meta 改掉时，页面早就按手机宽度（device-width）排好版了，媒体查询
 *   {@code @media (max-width: 1080px)} 已经命中手机样式。实测（中国商标网）改完 meta
 *   后 clientWidth 仍是 393——说明「加载后动态改 meta」在很多内核上根本不会重新排版。
 *
 *   根治办法：在 HTML 送进内核解析之前，就把 viewport 声明改好。WebView 没有
 *   「解析前改源码」的钩子，唯一能做的是 shouldInterceptRequest——拦截主文档响应，
 *   把 HTML 里的 viewport 换成 width=1600 再交给内核，这样第一帧就是电脑排版。
 *
 * 边界（每一条都是为了「不破坏正常浏览」，宁可漏改也不能改坏）：
 *   1. 只拦截「主文档」的「GET」请求：子资源、iframe、POST 表单一律放行；
 *   2. 只处理 http/https；
 *   3. 只处理 text/html / xhtml，其它（下载、PDF、图片）原样放行；
 *   4. 自己发请求时原样带上 WebView 的请求头（含 Cookie、Accept、语言），
 *      保证登录态、会话不丢；
 *   5. 响应里的 Set-Cookie 手动同步回 CookieManager；
 *   6. 任何异常都返回 null，退回 WebView 默认行为。
 *
 * 注意：这个类只在桌面模式下使用（调用方先判 isDesktopMode），
 * 手机模式完全不经过它。
 */
public final class DesktopHtml {

    private DesktopHtml() {
    }

    /**
     * 尝试拦截并改写主文档 HTML。不符合条件或出错时返回 null（交给 WebView 自己处理）。
     *
     * @param request   WebResourceRequest
     * @param desktopUa 电脑模式要用的 User-Agent（和 setUserAgentString 保持一致）
     */
    public static WebResourceResponse intercept(WebResourceRequest request, String desktopUa) {
        try {
            if (request == null) {
                return null;
            }
            // 只改主文档：iframe、图片、CSS、JS、XHR 这些子资源一律不碰
            if (!request.isForMainFrame()) {
                return null;
            }
            String method = request.getMethod();
            if (method == null || !"GET".equalsIgnoreCase(method)) {
                return null; // POST 等带请求体的导航拿不到 body，自己发会丢内容
            }
            String scheme = request.getUrl().getScheme();
            if (scheme == null) {
                return null;
            }
            scheme = scheme.toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                return null;
            }

            HttpURLConnection conn = (HttpURLConnection) new URL(
                    request.getUrl().toString()).openConnection();
            try {
                conn.setConnectTimeout(15_000);
                conn.setReadTimeout(20_000);
                conn.setInstanceFollowRedirects(true);

                // 原样带上 WebView 本来要发的请求头（Cookie / Accept / Accept-Language 等）
                Map<String, String> reqHeaders = request.getRequestHeaders();
                if (reqHeaders != null) {
                    for (Map.Entry<String, String> e : reqHeaders.entrySet()) {
                        try {
                            conn.setRequestProperty(e.getKey(), e.getValue());
                        } catch (Throwable ignored) {
                            // Host / Content-Length 等受限头不能手动设，忽略
                        }
                    }
                }
                // 显式覆盖成桌面 UA，确保服务器端也按桌面 UA 判断
                if (desktopUa != null && !desktopUa.isEmpty()) {
                    conn.setRequestProperty("User-Agent", desktopUa);
                }

                int code = conn.getResponseCode();
                String reason = conn.getResponseMessage();
                String contentType = conn.getContentType();
                String mime = contentType == null ? ""
                        : contentType.split(";")[0].trim().toLowerCase(Locale.ROOT);
                boolean isHtml = "text/html".equals(mime)
                        || "application/xhtml+xml".equals(mime);
                if (!isHtml) {
                    // 非 HTML 主文档（PDF / 图片 / 下载）不在这里处理，交给 WebView
                    return null;
                }

                InputStream body = code < 400 ? conn.getInputStream() : conn.getErrorStream();
                if (body == null) {
                    return null;
                }
                if ("gzip".equalsIgnoreCase(conn.getContentEncoding())) {
                    body = new GZIPInputStream(body);
                }
                byte[] raw = readAll(body);
                body.close();

                String charset = extractCharset(contentType, raw);
                String html = new String(raw, charset);
                String rewritten = DesktopFit.applyViewportToHtml(html);
                if (rewritten.equals(html)) {
                    // 已经是电脑宽度了，不需要改
                    return null;
                }

                // 手动同步 Set-Cookie，避免依赖内核对拦截响应的 Cookie 处理
                syncCookies(conn, request.getUrl().toString());

                // 传回原始响应头（保留 Set-Cookie 之外的 Cache-Control 等），
                // 去掉已解压的 Content-Encoding 和长度会变的 Content-Length / Transfer-Encoding
                Map<String, String> respHeaders = new HashMap<>();
                Map<String, List<String>> hf = conn.getHeaderFields();
                if (hf != null) {
                    for (Map.Entry<String, List<String>> e : hf.entrySet()) {
                        String k = e.getKey();
                        if (k == null) {
                            continue;
                        }
                        String lk = k.toLowerCase(Locale.ROOT);
                        if ("content-encoding".equals(lk)
                                || "content-length".equals(lk)
                                || "transfer-encoding".equals(lk)
                                || "content-type".equals(lk)
                                || "set-cookie".equals(lk)) {
                            continue;
                        }
                        String v = (e.getValue() == null || e.getValue().isEmpty())
                                ? "" : e.getValue().get(0);
                        respHeaders.put(k, v);
                    }
                }

                WebResourceResponse resp = new WebResourceResponse(
                        mime, charset, new ByteArrayInputStream(rewritten.getBytes(charset)));
                if (code != 200) {
                    resp.setStatusCodeAndReasonPhrase(code, reason);
                }
                if (!respHeaders.isEmpty()) {
                    resp.setResponseHeaders(respHeaders);
                }
                return resp;
            } finally {
                conn.disconnect();
            }
        } catch (Throwable t) {
            // 任何异常都不影响正常浏览：退回默认行为
            return null;
        }
    }

    /** 把响应里的 Set-Cookie 写回内核的 CookieManager，登录态不丢 */
    private static void syncCookies(HttpURLConnection conn, String url) {
        try {
            Map<String, List<String>> hf = conn.getHeaderFields();
            if (hf == null) {
                return;
            }
            for (Map.Entry<String, List<String>> e : hf.entrySet()) {
                String k = e.getKey();
                if (k == null || !"set-cookie".equalsIgnoreCase(k)) {
                    continue;
                }
                List<String> values = e.getValue();
                if (values == null) {
                    continue;
                }
                for (String cookie : values) {
                    if (cookie != null && !cookie.isEmpty()) {
                        CookieManager.getInstance().setCookie(url, cookie);
                    }
                }
            }
            CookieManager.getInstance().flush();
        } catch (Throwable ignored) {
            // Cookie 同步失败不影响页面内容
        }
    }

    private static byte[] readAll(InputStream is) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static String extractCharset(String contentType, byte[] raw) {
        if (contentType != null) {
            String[] parts = contentType.toLowerCase(Locale.ROOT).split(";");
            for (String p : parts) {
                p = p.trim();
                if (p.startsWith("charset=")) {
                    String cs = p.substring("charset=".length()).trim().replace("\"", "");
                    if (!cs.isEmpty()) {
                        return cs;
                    }
                }
            }
        }
        // UTF-8 BOM 兜底
        if (raw.length >= 3
                && (raw[0] & 0xFF) == 0xEF
                && (raw[1] & 0xFF) == 0xBB
                && (raw[2] & 0xFF) == 0xBF) {
            return "UTF-8";
        }
        // 默认 UTF-8（中文政府站点基本都是）
        return "UTF-8";
    }
}
