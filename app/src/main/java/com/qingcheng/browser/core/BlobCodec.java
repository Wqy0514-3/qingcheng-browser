package com.qingcheng.browser.core;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * blob: / data: 内容保存的纯 Java 逻辑（v1.3.0 阶段 4 从 BrowserActivity 拆出）。
 *
 * 包含：dataURL 解码、文件头嗅探、保存文件名生成、重名序号、以及 Native 端大小上限校验。
 * v1.3.0 附加上限：QCBlob 通道在 Native 端也做大小限制（以前只有网页 JS 里限 20MB，
 * 恶意/异常网页可以绕过 JS 直接调 QCBlob.receive 塞超大 dataURL，造成内存暴涨甚至 OOM）。
 */
public final class BlobCodec {

    /** blob 内容的最大原始字节数（与网页 JS 提示一致：20 MB） */
    public static final long MAX_BLOB_BYTES = 20L * 1024 * 1024;
    /** QCBlob 收到的 dataURL 最大字符数（20MB 原文经 Base64 膨胀约 27.96M，再留一点头部余量） */
    public static final int MAX_BLOB_DATAURL_CHARS = 28 * 1024 * 1024;
    /** QCBlob 收到的整段 JSON 最大字符数（dataURL + 文件名 + mime + 转义余量） */
    public static final int MAX_BLOB_PAYLOAD_CHARS = MAX_BLOB_DATAURL_CHARS + 64 * 1024;
    /** 页面里 data: 链接直接保存时的最大字符数（沿用旧上限 48MB） */
    public static final int MAX_LINK_DATAURL_CHARS = 48 * 1024 * 1024;

    public static final String MSG_TOO_BIG = "内容超过 20 MB，暂不支持这种方式保存";

    private static final Pattern SERIAL_SUFFIX = Pattern.compile("^(.*) \\((\\d+)\\)$");

    private BlobCodec() {
    }

    /** data: 链接的解码结果 */
    public static final class Decoded {
        public boolean ok;
        public String error;
        public byte[] bytes;
        public String mime;
    }

    /**
     * QCBlob.receive(payload) 的第一道校验：只按字符串长度判断，不解析 JSON、不解码，防止超大内容拖垮内存。
     *
     * @return null 表示通过；否则是给用户看的错误提示
     */
    public static String checkBlobPayload(String payload) {
        if (payload == null || payload.isEmpty()) {
            return "内容格式异常，无法保存";
        }
        if (payload.length() > MAX_BLOB_PAYLOAD_CHARS) {
            return MSG_TOO_BIG;
        }
        return null;
    }

    /** 校验从 payload 里取出的 dataURL 长度；返回 null 表示通过 */
    public static String checkBlobDataUrl(String dataUrl) {
        if (dataUrl == null || !dataUrl.startsWith("data:")) {
            return "内容格式异常，无法保存";
        }
        if (dataUrl.length() > MAX_BLOB_DATAURL_CHARS) {
            return MSG_TOO_BIG;
        }
        return null;
    }

    /** 页面 data: 链接直接保存（decodeDataUrl 的默认上限版本） */
    public static Decoded decodeDataUrl(String dataUrl) {
        return decodeDataUrl(dataUrl, MAX_LINK_DATAURL_CHARS);
    }

    /**
     * 把 data:[mime][;base64],内容 解码成字节。
     * 头部没写 mime 时会由 sniffMime 再猜一次。
     */
    public static Decoded decodeDataUrl(String dataUrl, int maxChars) {
        Decoded d = new Decoded();
        if (dataUrl == null || dataUrl.length() > maxChars) {
            d.error = "内容超过大小限制，无法保存";
            return d;
        }
        int comma = dataUrl.indexOf(',');
        if (comma < 5) {
            d.error = "内容格式异常，无法保存";
            return d;
        }
        String header = dataUrl.substring(5, comma);
        String payload = dataUrl.substring(comma + 1);
        String mime = header;
        int semi = mime.indexOf(';');
        if (semi >= 0) {
            mime = mime.substring(0, semi);
        }
        boolean base64 = header.toLowerCase(Locale.ROOT).contains(";base64");
        try {
            if (base64) {
                d.bytes = B64.decode(payload);
            } else {
                d.bytes = URLDecoder.decode(payload, "UTF-8").getBytes(StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            d.error = "内容解码失败，无法保存";
            return d;
        }
        if (d.bytes == null || d.bytes.length == 0) {
            d.error = "内容为空，无法保存";
            return d;
        }
        if (mime == null || !mime.contains("/")) {
            mime = sniffMime(d.bytes);
        }
        d.mime = mime;
        d.ok = true;
        return d;
    }

    /** 按文件头猜图片类型（PNG / JPEG / GIF / WebP / BMP） */
    public static String sniffMime(byte[] b) {
        if (b == null || b.length < 4) {
            return "application/octet-stream";
        }
        if ((b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return "image/png";
        }
        if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) {
            return "image/jpeg";
        }
        if (b.length >= 6 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F') {
            return "image/gif";
        }
        if (b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
            return "image/webp";
        }
        if (b[0] == 'B' && b[1] == 'M') {
            return "image/bmp";
        }
        return "application/octet-stream";
    }

    /** 根据 MIME 类型猜后缀 */
    public static String guessExtension(String mime) {
        if (mime == null) {
            return ".bin";
        }
        if (mime.contains("android.package-archive")) {
            return ".apk";
        }
        if (mime.startsWith("image/")) {
            return ".png";
        }
        if (mime.startsWith("video/")) {
            return ".mp4";
        }
        if (mime.startsWith("audio/")) {
            return ".mp3";
        }
        if (mime.contains("pdf")) {
            return ".pdf";
        }
        if (mime.contains("zip")) {
            return ".zip";
        }
        return ".bin";
    }

    /** 按 MIME 类型挑个像样的后缀 */
    public static String extForMime(String mime) {
        if (mime == null) {
            return ".bin";
        }
        switch (mime) {
            case "image/png":
                return ".png";
            case "image/jpeg":
            case "image/jpg":
                return ".jpg";
            case "image/gif":
                return ".gif";
            case "image/webp":
                return ".webp";
            case "image/bmp":
                return ".bmp";
            case "image/svg+xml":
                return ".svg";
            default:
                return guessExtension(mime);
        }
    }

    /** 生成「20261204_221900」这样的时间戳，用于默认文件名 */
    public static String stamp(long millis) {
        return new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(new Date(millis));
    }

    /**
     * 生成保存用的文件名：网页给的名字优先；没有就按类型生成「图片_20261204_221900.png」这类默认名；
     * 名字里不能用的字符替换成下划线；没有后缀按 MIME 补一个。
     */
    public static String buildSaveName(String given, String mime, String stamp) {
        String name = (given == null) ? "" : given.trim();
        if (name.isEmpty()) {
            boolean image = mime != null && mime.startsWith("image/");
            name = (image ? "图片_" : "文件_") + stamp;
        }
        name = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (name.isEmpty()) {
            name = "文件_" + stamp;
        }
        if (!name.contains(".")) {
            name = name + extForMime(mime);
        }
        return name;
    }

    /** 重名时在名字后面加序号：a.apk → a (2).apk */
    public static String nextName(String name) {
        if (name == null) {
            return "file";
        }
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        Matcher m = SERIAL_SUFFIX.matcher(base);
        int n = 1;
        if (m.find()) {
            base = m.group(1);
            try {
                n = Integer.parseInt(m.group(2));
            } catch (Exception ignored) {
            }
        }
        return base + " (" + (n + 1) + ")" + ext;
    }
}