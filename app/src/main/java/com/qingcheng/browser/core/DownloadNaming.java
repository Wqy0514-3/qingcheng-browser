package com.qingcheng.browser.core;

import java.net.URLDecoder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 下载文件名解析（v1.3.0 阶段 4 从 BrowserActivity 拆出，纯 Java 可测）。
 *
 * 取名优先级：网页 &lt;a download&gt; 给的名字 → Content-Disposition → 网址最后一段；
 * 国内不少站点文件名是 GBK 百分号编码，UTF-8 解不出来再试 GBK。
 */
public final class DownloadNaming {

    private static final Pattern CD_FILENAME = Pattern.compile(
            "filename\\*?=(?:UTF-8'')?\"?([^\";]+)\"?", Pattern.CASE_INSENSITIVE);

    private DownloadNaming() {
    }

    /** 比较网址时忽略 #锚点 的差别 */
    public static String normalizeUrl(String url) {
        if (url == null) {
            return "";
        }
        String s = url.trim();
        int hash = s.indexOf('#');
        return hash >= 0 ? s.substring(0, hash) : s;
    }

    /** 取网址路径的最后一段（去掉查询串与锚点），取不到返回 null */
    public static String lastPathSegment(String url) {
        if (url == null) {
            return null;
        }
        String s = url.trim();
        int q = s.indexOf('?');
        if (q >= 0) {
            s = s.substring(0, q);
        }
        int h = s.indexOf('#');
        if (h >= 0) {
            s = s.substring(0, h);
        }
        if (s.isEmpty()) {
            return null;
        }
        int scheme = s.indexOf("://");
        int start = scheme >= 0 ? scheme + 3 : 0;
        int slash = s.indexOf('/', start);
        if (slash < 0) {
            return null;
        }
        String path = s.substring(slash);
        while (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        int last = path.lastIndexOf('/');
        String seg = last >= 0 ? path.substring(last + 1) : path;
        return seg.isEmpty() ? null : seg;
    }

    /** 把 %E9%9D%92 这种编码还原成中文；'+' 在文件名里就是加号，不当空格 */
    public static String decodeFileName(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        // 去掉两头可能带的引号
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length() - 1);
        }
        String safe = s.replace("+", "%2B");
        String utf8 = percentDecode(safe, "UTF-8");
        if (utf8 != null && utf8.indexOf('\uFFFD') < 0) {
            return utf8;
        }
        String gbk = percentDecode(safe, "GBK");
        return gbk != null ? gbk : s;
    }

    private static String percentDecode(String text, String charset) {
        try {
            return URLDecoder.decode(text, charset);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 挑文件名。
     *
     * @param linkName          网页 &lt;a download="…"&gt; 上写的名字，没有就是 null
     * @param contentDisposition 服务器响应头 Content-Disposition，没有就是 null
     */
    public static String parseFileName(String linkName, String contentDisposition,
                                       String url, String mimeType, long nowMillis) {
        String name = null;

        // 1. 网页自己写的名字最准（中文名一般在这里）
        if (linkName != null && !linkName.trim().isEmpty()) {
            name = linkName.trim();
        }

        // 2. 服务器响应头里给的文件名
        if (name == null && contentDisposition != null) {
            Matcher m = CD_FILENAME.matcher(contentDisposition);
            if (m.find()) {
                name = decodeFileName(m.group(1));
            }
        }

        // 3. 实在没有就用网址最后一段
        if (name == null || name.trim().isEmpty()) {
            String seg = lastPathSegment(url);
            name = (seg == null || seg.isEmpty()) ? ("download_" + nowMillis) : seg;
            name = decodeFileName(name);
        }

        // 去掉文件名里不能用的字符
        name = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (name.isEmpty()) {
            name = "download_" + nowMillis;
        }

        // 没有后缀就按类型补一个
        if (!name.contains(".")) {
            name = name + BlobCodec.guessExtension(mimeType);
        }
        return name;
    }
}