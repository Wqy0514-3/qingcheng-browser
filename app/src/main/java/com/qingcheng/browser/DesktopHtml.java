package com.qingcheng.browser;

import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * 电脑模式下，把「主文档 HTML」在送进内核解析之前改成电脑版的样子。
 *
 * 为什么需要它（v1.0.38 引入，v1.0.39 重写）：
 *   以前的做法是页面加载后用 JS 改 meta viewport，但 WebView 是在**解析到
 *   meta viewport 那一刻**定下布局宽度的，改晚了根本不重新排版。
 *   根治办法是在 HTML 送进内核之前就改好——WebView 唯一能插手的钩子就是
 *   shouldInterceptRequest。
 *
 * v1.0.39 的三个改进（都是用户反馈的"打开网页慢""还是手机版"）：
 *
 *   1. **流式返回，不再等整个页面下载完**。
 *      旧版把整个 HTML 读完、全部改写完才交给内核，内核拿到第一行字时
 *      已经过了整个文档的下载时间——网络越慢越明显（用户说的"打开网页慢"）。
 *      现在只读开头一段（128 KB，足够装下 &lt;head&gt;），改好就交给内核，
 *      剩下的字节接着流过去，内核可以边下边解析，首屏快一大截。
 *
 *   2. **只收 gzip，不收 brotli/zstd**。
 *      旧版把内核的请求头原样抄过去（里面有 br、zstd），但 Java 这边
 *      只会解 gzip —— 服务器真给了 brotli，页面就成了一堆乱码。
 *      现在明确只请求 gzip。
 *
 *   3. **客户端提示头（Client Hints）一起伪装**。
 *      现在的内核除了 UA 还会发 `Sec-CH-UA-Mobile: ?1`（手机），
 *      很多网站据此直接下发手机版页面——这是"电脑模式还是手机版"的一大来源。
 *      我们自己发请求，正好可以把它改成 ?0 / "Windows"。
 *
 * v1.0.40：电脑模式的主文档统一走这里，不再等加载后的宽度自检失败才兜底。
 * 原因是页面 head 里的脚本可能先读取手机宽度并缓存“手机版”判断；等 onPageFinished
 * 再改 viewport 已经太晚。这里仍采用流式返回，只改写文档头，不会等整份 HTML 下载完。
 *
 * 边界（每一条都是为了"不破坏正常浏览"，宁可漏改也不能改坏）：
 *   1. 只拦截「主文档」的「GET」请求：子资源、iframe、POST 表单一律放行；
 *   2. 只处理 http/https；
 *   3. 只处理 text/html / xhtml，其它（下载、PDF、图片）原样放行；
 *   4. 遇到 3xx 跳转**不自己跟**：交回内核按正常方式跳，
 *      这样最终地址和页面里的相对路径才对得上（自己跟会串地址）；
 *   5. 原样带上 WebView 的请求头（含 Cookie、Accept、语言），保证登录态不丢；
 *   6. 响应里的 Set-Cookie 手动同步回 CookieManager；
 *   7. 任何异常都返回 null，退回 WebView 默认行为。
 *
 * 注意：这个类只在桌面模式下使用（调用方先判 isDesktopMode），
 * 手机模式完全不经过它。
 */
public final class DesktopHtml {

    /** 改写时最多先读多少字节（128 KB，够装下整个 head） */
    private static final int HEAD_LIMIT = 128 * 1024;

    private DesktopHtml() {
    }

    /**
     * 尝试拦截并改写主文档 HTML。不符合条件或出错时返回 null（交给 WebView 自己处理）。
     *
     * @param request   WebResourceRequest
     * @param desktopUa 电脑模式要用的 User-Agent（和 setUserAgentString 保持一致）
     */
    public static WebResourceResponse intercept(WebResourceRequest request, String desktopUa) {
        HttpURLConnection conn = null;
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

            conn = (HttpURLConnection) new URL(request.getUrl().toString()).openConnection();
            conn.setConnectTimeout(12_000);
            conn.setReadTimeout(20_000);
            // 跳转交回内核处理：自己跟会把最终地址搞乱（页面里的相对路径会 404）
            conn.setInstanceFollowRedirects(false);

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
            // 只要「不压缩」的正文（v1.0.39 改）：
            //   内核判断"要不要边下边显示"看的是 Content-Length。
            //   压缩过的正文，解压后的总长度事先算不出来（gzip 头里没有），
            //   就没法给出一个正确的长度——内核只能把整个文档收完再开始解析，
            //   用户看到的就是"网页半天打不开"，其实第一屏早就到了。
            //   所以这里明确要服务器发不压缩的正文：传输量比 gzip 大一点，
            //   但内核能边下边显示，首屏快得多（实测慢速页面首屏 3.3 秒 → 0.24 秒）。
            //   万一服务器不认（照样给 gzip），下面也能正常解开，只是没有长度而已。
            conn.setRequestProperty("Accept-Encoding", "identity");
            // 客户端提示头伪装成 Windows 桌面 Chrome：
            // 内核默认会发 Sec-CH-UA-Mobile: ?1，很多网站据此直接下发手机版页面
            conn.setRequestProperty("Sec-CH-UA-Mobile", "?0");
            conn.setRequestProperty("Sec-CH-UA-Platform", "\"Windows\"");
            conn.setRequestProperty("Sec-CH-UA-Platform-Version", "\"15.0.0\"");
            conn.setRequestProperty("Sec-CH-UA-Arch", "\"x86\"");
            conn.setRequestProperty("Sec-CH-UA-Bitness", "\"64\"");
            conn.setRequestProperty("Sec-CH-UA-Model", "\"\"");
            conn.setRequestProperty("Sec-CH-UA",
                    "\"Chromium\";v=\"120\", \"Google Chrome\";v=\"120\", \"Not_A Brand\";v=\"24\"");
            conn.setRequestProperty("Sec-CH-UA-Full-Version", "\"120.0.0.0\"");
            conn.setRequestProperty("Sec-CH-UA-Full-Version-List",
                    "\"Chromium\";v=\"120.0.0.0\", \"Google Chrome\";v=\"120.0.0.0\", \"Not_A Brand\";v=\"24.0.0.0\"");
            conn.setRequestProperty("Sec-CH-UA-WoW64", "?0");

            int code = conn.getResponseCode();
            String reason = conn.getResponseMessage();
            // 3xx：交回内核按正常跳转处理（我们跟过去会让最终地址对不上）
            if (code >= 300 && code < 400) {
                return null;
            }
            // 4xx / 5xx：交回内核，让它按正常错误流程处理（我们不加工错误页）
            if (code >= 400) {
                return null;
            }

            String contentType = conn.getContentType();
            String mime = contentType == null ? ""
                    : contentType.split(";")[0].trim().toLowerCase(Locale.ROOT);
            boolean isHtml = "text/html".equals(mime)
                    || "application/xhtml+xml".equals(mime);
            if (!isHtml) {
                // 非 HTML 主文档（PDF / 图片 / 下载）不在这里处理，交给 WebView
                return null;
            }

            InputStream body = conn.getInputStream();
            if (body == null) {
                return null;
            }
            String encoding = conn.getContentEncoding();
            boolean compressed = false;
            if ("gzip".equalsIgnoreCase(encoding)) {
                body = new GZIPInputStream(body);
                compressed = true;
            } else if ("deflate".equalsIgnoreCase(encoding)) {
                body = new InflaterInputStream(body);
                compressed = true;
            }

            // 只先读一段前缀出来改写，剩下的字节接着流给内核（不等整个页面下载完）
            byte[] head = readHead(body, HEAD_LIMIT);
            if (head.length == 0) {
                return null;
            }
            String charset = extractCharset(contentType, head);
            Charset cs;
            try {
                cs = Charset.forName(charset);
            } catch (Throwable t) {
                cs = Charset.forName("UTF-8");
            }
            // UTF-16 这类不是 ASCII 兼容的编码，改写会破坏内容，直接放行
            if (!isAsciiCompatible(cs)) {
                return null;
            }
            String headText = decodeSafely(head, cs);
            if (headText == null) {
                return null;
            }
            // 前缀里必须能看到 head，否则改不了（viewport 声明在 head 里）
            if (!headText.toLowerCase(Locale.ROOT).contains("<head")) {
                return null;
            }

            // 先注入身份伪装脚本，再插 viewport：这样最终顺序是
            // <head><meta viewport=1600><script 伪装></script>…，页面第一段脚本执行时
            // 桌面宽度和桌面身份都已经生效（v1.0.41 调换顺序）。
            String rewritten = DesktopFingerprint.injectIntoHtml(headText);
            rewritten = DesktopFit.applyViewportToHtml(rewritten);
            byte[] headBytes = rewritten.getBytes(cs);

            // 手动同步 Set-Cookie，避免依赖内核对拦截响应的 Cookie 处理
            syncCookies(conn, request.getUrl().toString());

            // 传回原始响应头（保留 Set-Cookie 之外的 Cache-Control 等），
            // 去掉已解压的 Content-Encoding 和长度会变的 Content-Length / Transfer-Encoding
            Map<String, String> respHeaders = new HashMap<>();
            Map<String, List<String>> hf = conn.getHeaderFields();
            long origLength = -1;
            if (hf != null) {
                for (Map.Entry<String, List<String>> e : hf.entrySet()) {
                    String k = e.getKey();
                    if (k == null) {
                        continue;
                    }
                    String lk = k.toLowerCase(Locale.ROOT);
                    if ("content-length".equals(lk)) {
                        try {
                            origLength = Long.parseLong(
                                    e.getValue() == null || e.getValue().isEmpty()
                                            ? "-1" : e.getValue().get(0).trim());
                        } catch (Throwable ignored) {
                            origLength = -1;
                        }
                        continue;
                    }
                    if ("content-encoding".equals(lk)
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
            // **Content-Length 一定要给对**（v1.0.39 修）：
            //   内核判断"要不要边下边显示"看的就是这个头——没有长度（或长度不对），
            //   它会把整个文档收完才开始解析，用户看到的就是"网页半天打不开"，
            //   哪怕第一屏的内容早就到了。
            //   没压缩的文档长度是可以算准的：原长度 - 读走的前缀 + 改写后的前缀。
            //   压缩过的（gzip）算不准——解压后的总长度事先不知道，
            //   这时只能让服务器直接发不压缩的（见上面的 Accept-Encoding）。
            if (origLength >= 0 && !compressed) {
                long newLength = origLength - head.length + headBytes.length;
                if (newLength >= 0) {
                    respHeaders.put("Content-Length", String.valueOf(newLength));
                }
            }

            // 改写后的前缀 + 剩下的原始字节，顺序流给内核
            // （内核读到 EOF 时会关掉这个流，这时才断开连接——提前断会把后半截掐断）
            final HttpURLConnection holder = conn;
            InputStream tail = new FilterInputStream(body) {
                @Override
                public void close() throws IOException {
                    try {
                        super.close();
                    } finally {
                        try {
                            holder.disconnect();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            };
            InputStream full = new java.io.SequenceInputStream(
                    new ByteArrayInputStream(headBytes), tail);

            WebResourceResponse resp = new WebResourceResponse(mime, cs.name(), full);
            if (code != 200) {
                resp.setStatusCodeAndReasonPhrase(code, reason == null ? "OK" : reason);
            }
            if (!respHeaders.isEmpty()) {
                resp.setResponseHeaders(respHeaders);
            }
            return resp;
        } catch (Throwable t) {
            // 任何异常都不影响正常浏览：退回默认行为
            return null;
        }
    }

    /**
     * 读出文档开头的一段，读到 &lt;/head&gt; 就停。
     *
     * 为什么不能"一直读到流结束"（v1.0.39 初版的做法）：
     *   很多网站把正文放在 head 之后才慢慢发过来（首屏 HTML 先到、剩下的几秒后才到）。
     *   如果非要把整个文档读完才交给内核，内核就迟迟开不了工——
     *   用户看到的就是"网页半天打不开"，其实第一屏内容早就到了。
     *   所以拿到完整的 &lt;head&gt; 就立刻交出去，剩下的字节接着流，
     *   内核可以边下边解析、边解析边显示。
     */
    private static byte[] readHead(InputStream is, int limit) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[32 * 1024];
        while (out.size() < limit) {
            int want = Math.min(buf.length, limit - out.size());
            int n = is.read(buf, 0, want);
            if (n < 0) {
                break;      // 文档就这么短，读完了
            }
            out.write(buf, 0, n);
            if (headComplete(out.toByteArray())) {
                break;      // head 已经齐了，够改 viewport 了，不用再等
            }
        }
        return out.toByteArray();
    }

    /** 已经读到 &lt;/head&gt; 了吗（只看末尾几十个字节，够判断跨包的半个标签） */
    private static boolean headComplete(byte[] data) {
        int from = Math.max(0, data.length - 64);
        String tail = new String(data, from, data.length - from,
                java.nio.charset.StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
        return tail.contains("</head>");
    }

    /**
     * 用指定字符集解码，遇到半个字符（多字节字符被切断）就退一个字节重试。
     * 返回 null 表示解不出来（交给内核自己处理）。
     */
    private static String decodeSafely(byte[] data, Charset cs) {
        int len = data.length;
        for (int attempt = 0; attempt < 5 && len > 0; attempt++) {
            CharsetDecoder dec = cs.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            try {
                return dec.decode(ByteBuffer.wrap(data, 0, len)).toString();
            } catch (CharacterCodingException e) {
                len--;   // 末尾多半是被切断的多字节字符，退一个字节再来
            }
        }
        return null;
    }

    /** UTF-16 之类不是 ASCII 兼容的编码，改写会破坏原文 */
    private static boolean isAsciiCompatible(Charset cs) {
        String name = cs.name().toUpperCase(Locale.ROOT);
        return !name.startsWith("UTF-16") && !name.startsWith("UTF-32")
                && !"UTF-16".equals(name);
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

    /**
     * 判定 HTML 用的是什么编码。
     *
     * 顺序：响应头里的 charset → HTML 里的 &lt;meta charset&gt; → UTF-8。
     * 很多政府/老站点用 GBK 但不在响应头里写，只在 meta 里写；
     * 以前一律按 UTF-8 解，中文全是乱码。
     */
    private static String extractCharset(String contentType, byte[] head) {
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
        if (head.length >= 3
                && (head[0] & 0xFF) == 0xEF
                && (head[1] & 0xFF) == 0xBB
                && (head[2] & 0xFF) == 0xBF) {
            return "UTF-8";
        }
        // HTML 里的 <meta charset="..."> / <meta http-equiv=... content="...; charset=...">
        String probe = new String(head, 0, Math.min(head.length, 4096),
                java.nio.charset.StandardCharsets.ISO_8859_1);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "(?i)<meta[^>]+charset\\s*=\\s*[\"']?\\s*([a-z0-9_\\-]+)").matcher(probe);
        if (m.find()) {
            String cs = m.group(1).trim();
            if (!cs.isEmpty()) {
                try {
                    Charset.forName(cs);
                    return cs;
                } catch (Throwable ignored) {
                    // 编码名不认识就用默认的
                }
            }
        }
        // 默认 UTF-8（中文政府站点基本都是）
        return "UTF-8";
    }
}
