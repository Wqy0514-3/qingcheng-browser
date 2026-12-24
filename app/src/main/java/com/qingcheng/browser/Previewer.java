package com.qingcheng.browser;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 网页文件预览：把要看的文件先抓到 App 缓存里，在青橙内部打开看。
 *
 * 为什么要有这个类（v1.0.28）：
 *   以前网页里点到任何文件（PDF、Word、图片……）都会直接进系统下载器，
 *   文件立刻落到「下载管理」里，用户只是想看一眼也得先下一份。
 *   现在改成：能预览的格式先在青橙里打开看，看完点返回就回到网页；
 *   真要存下来，在预览页点右上角「下载」才进下载管理。
 *
 * 只抓取、只预览，不写系统下载目录、不记下载记录——这一点很关键，
 * 「下载管理」里出现的必须是用户主动下载的东西。
 */
public final class Previewer {

    /** 预览文件最大 60MB：再大就不预抓了，直接走正常下载 */
    private static final long MAX_BYTES = 60L * 1024 * 1024;

    /** 最多跟随多少次重定向：超过就放弃预览，退回普通下载 */
    private static final int MAX_REDIRECTS = 5;

    /** 缓存目录名（每次预览前清空，不留垃圾） */
    private static final String DIR = "preview";

    private Previewer() {
    }

    /**
     * 这个文件适合"先预览"吗？
     *
     * 判据是"青橙自己能不能显示"：PDF、图片、Word/Excel/PPT、文本、电子书这些
     * 都能在 FileActivity 里打开，就预览；安装包、压缩包、音视频这些
     * 预览没有意义（要么必须落地才能用，要么需要流式播放），仍然直接下载。
     */
    public static boolean isPreviewable(String mime, String ext) {
        String e = ext == null ? "" : ext.toLowerCase(Locale.ROOT);
        String m = mime == null ? "" : mime.toLowerCase(Locale.ROOT);

        // 安装包 / 压缩包 / 可执行文件：不预览
        if (e.equals("apk") || e.equals("apks") || e.equals("zip") || e.equals("rar")
                || e.equals("7z") || e.equals("tar") || e.equals("gz") || e.equals("exe")
                || e.equals("dmg") || e.equals("iso") || e.equals("bin")) {
            return false;
        }
        // 音视频：走下载后再播放（边下边播不在这次范围内）
        if (m.startsWith("audio/") || m.startsWith("video/")) {
            return false;
        }

        if (FileOpener.isPdf(m, e) || FileOpener.isImage(m, e)
                || FileOpener.isDocx(m, e) || FileOpener.isDoc(m, e)
                || FileOpener.isOfficeXml(m, e) || FileOpener.isLegacyOffice(m, e)
                || FileOpener.isRtf(m, e) || FileOpener.isEpub(m, e)
                || FileOpener.isOdf(m, e)) {
            return true;
        }
        // 纯文本（含 txt/csv/json/xml/md/html 等）
        if (FileOpener.isPlainText(m, e)) {
            return true;
        }
        // 类型未知但后缀像文档的，也给它一个预览的机会
        return e.equals("pdf") || e.equals("ofd");
    }

    /**
     * 把网址上的文件抓到缓存目录。
     *
     * 注意几点（都是踩过的坑）：
     *   1. 必须带 Cookie——很多站点（政务、网盘）不带登录态直接 403；
     *   2. 必须带浏览器的 User-Agent——电脑版伪装成桌面 Chrome，服务器才会给桌面版资源；
     *   3. 自己处理 30x 跳转：setInstanceFollowRedirects 不管跨协议（http→https）的跳转；
     *   4. 超过 MAX_BYTES 就放弃，返回 null 让调用方退回正常下载。
     *
     * v1.1.0 安全整改（Cookie 跨域泄露）：
     *   - 每次跳转都重新解析目标地址，只允许 http / https，非法地址直接终止；
     *   - 比较跳转前后的「协议 + 主机 + 端口」，只有同源时才继续带原请求的
     *     Cookie / Authorization / Referer；
     *   - 跳到别的网站（跨域）一律剥离这些敏感请求头；
     *   - https 降级到 http 时同样绝不携带敏感信息；
     *   - 限制重定向次数（MAX_REDIRECTS），并记录走过地址，发现循环立刻终止。
     *
     * @return 抓下来的本地文件；失败返回 null（调用方应退回普通下载）
     */
    public static File fetch(Context ctx, String url, String name, String ua,
                             String cookie, String referer) {
        return fetch(ctx, url, name, ua, cookie, referer, null);
    }

    /**
     * 带 Authorization 的版本。调用方目前没有传 Authorization，
     * 但策略同样生效：只有同源跳转、且没有发生 https→http 降级时才会携带。
     */
    public static File fetch(Context ctx, String url, String name, String ua,
                             String cookie, String referer, String authorization) {
        if (ctx == null || url == null) {
            return null;
        }
        // 起始地址必须是合法的 http / https，否则连请求都不发
        String startOrigin = UrlSafety.originOf(url);
        if (startOrigin == null) {
            return null;
        }
        boolean startHttps = UrlSafety.isHttps(url);

        File dir = new File(ctx.getCacheDir(), DIR);
        if (dir.isDirectory()) {
            File[] olds = dir.listFiles();
            if (olds != null) {
                for (File f : olds) {
                    // 上一份预览用完就没用了，直接清掉
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        } else if (!dir.mkdirs()) {
            return null;
        }

        File out = new File(dir, safeName(name));
        InputStream in = null;
        HttpURLConnection conn = null;
        try {
            String current = url;
            // 走过的地址：发现重复就是循环跳转，立刻停
            Set<String> visited = new HashSet<>();
            for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
                if (!visited.add(current)) {
                    return null;                     // 循环跳转
                }
                URL u;
                try {
                    u = new URL(current);
                } catch (Exception e) {
                    return null;                     // 异常 URL
                }
                String proto = u.getProtocol() == null
                        ? "" : u.getProtocol().toLowerCase(Locale.ROOT);
                if (!"http".equals(proto) && !"https".equals(proto)) {
                    return null;                     // 只允许 http / https
                }
                String curOrigin = UrlSafety.originOf(current);
                if (curOrigin == null) {
                    return null;                     // 解析不出主机名 / 端口异常
                }
                // 只有和起始地址同源、并且没有从 https 降级到 http，才允许带敏感请求头
                boolean sameOrigin = curOrigin.equals(startOrigin);
                boolean downgraded = startHttps && !UrlSafety.isHttps(current);
                boolean sendSensitive = sameOrigin && !downgraded;

                conn = (HttpURLConnection) u.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setRequestProperty("Accept", "*/*");
                conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
                if (ua != null && !ua.isEmpty()) {
                    conn.setRequestProperty("User-Agent", ua);
                }
                // 敏感请求头：跨域跳转 / https 降级后一律不带
                if (sendSensitive && cookie != null && !cookie.isEmpty()) {
                    conn.setRequestProperty("Cookie", cookie);
                }
                if (sendSensitive && authorization != null && !authorization.isEmpty()) {
                    conn.setRequestProperty("Authorization", authorization);
                }
                if (sendSensitive && referer != null && UrlSafety.isHttpOrHttps(referer)) {
                    conn.setRequestProperty("Referer", referer);
                }

                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String location = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (location == null || location.trim().isEmpty()) {
                        return null;
                    }
                    String next;
                    try {
                        // 相对地址按当前地址解析成绝对地址
                        next = new URL(u, location.trim()).toString();
                    } catch (Exception e) {
                        return null;
                    }
                    if (UrlSafety.originOf(next) == null) {
                        return null;                 // 跳到了非法地址 / 非 http(s) 协议
                    }
                    if (hop >= MAX_REDIRECTS) {
                        return null;                 // 重定向次数超限
                    }
                    current = next;
                    continue;
                }
                if (code < 200 || code >= 300) {
                    conn.disconnect();
                    return null;
                }
                long len = conn.getContentLength();
                if (len > MAX_BYTES) {
                    conn.disconnect();
                    return null;
                }

                in = conn.getInputStream();
                FileOutputStream fos = new FileOutputStream(out);
                byte[] buffer = new byte[16 * 1024];
                long total = 0;
                int n;
                while ((n = in.read(buffer)) > 0) {
                    total += n;
                    if (total > MAX_BYTES) {
                        fos.close();
                        //noinspection ResultOfMethodCallIgnored
                        out.delete();
                        return null;
                    }
                    fos.write(buffer, 0, n);
                }
                fos.close();
                return total > 0 ? out : null;
            }
            return null;
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            out.delete();
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /** 把网页给的文件名收拾成能落盘的名字 */
    private static String safeName(String name) {
        String n = name == null ? "" : name.trim();
        n = n.replaceAll("[\\\\/:*?\"<>|]", "_");
        if (n.isEmpty()) {
            n = "preview_" + System.currentTimeMillis();
        }
        if (n.length() > 80) {
            // 太长的名字（很多站点把参数拼在文件名里）只留后面一段
            n = n.substring(n.length() - 80);
        }
        return n;
    }
}
