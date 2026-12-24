package com.qingcheng.browser;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.text.TextUtils;
import android.webkit.WebView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 文件打开器。
 *
 * 青橙被当成"打开方式"选中后，这个类负责决定这个文件怎么显示：
 *   - 文本、图片、网页 → 直接在青橙的 WebView 里显示；
 *   - PDF → 用系统自带的 PDF 引擎逐页渲染成图片，在青橙里翻页看；
 *   - Word / Excel / PPT → 试着把里面的文字提取出来显示；
 *   - 实在搞不定的 → 转交给手机上已安装的对应 App 打开。
 */
public class FileOpener {

    // 临时文件目录由 LocalAssetServer.filesDir() 统一提供（cache/opened_files）

    // ==================== 解析安全阈值（v1.2.0 阶段 2） ====================
    /** ZIP 类文档（xlsx/pptx/epub/odt）最多允许的条目数，防大量小条目拖垮解析 */
    public static final int MAX_ZIP_ENTRIES = 2000;
    /** ZIP 单个条目解压后的最大字节数 */
    public static final long MAX_ZIP_ENTRY_BYTES = 50L * 1024 * 1024;
    /** ZIP 所有条目解压后的累计最大字节数 */
    public static final long MAX_ZIP_TOTAL_BYTES = 200L * 1024 * 1024;
    /** 单个条目的最大压缩率（解压/压缩），超过视为异常压缩包 */
    public static final int MAX_ZIP_RATIO = 100;
    /** PDF 最多渲染的页数 */
    public static final int MAX_PDF_PAGES = 200;
    /** PDF 单页渲染像素上限（宽×高） */
    public static final long MAX_PDF_PAGE_PIXELS = 8_000_000L;
    /** PDF 全部页面渲染像素预算 */
    public static final long MAX_PDF_TOTAL_PIXELS = 48_000_000L;
    /** DOCX 文件大小上限（交给 mammoth 渲染前校验） */
    public static final long MAX_DOCX_BYTES = 50L * 1024 * 1024;
    /** 图片直接交给 WebView 解码时的像素上限；超过先在后台缩到安全尺寸 */
    public static final long MAX_IMAGE_PIXELS = 40_000_000L;
    /** 图片单边最大像素 */
    public static final int MAX_IMAGE_SIDE = 12000;
    /** 纯文本一次读入内存的最大字节数 */
    public static final long MAX_TEXT_BYTES = 20L * 1024 * 1024;
    /** 老版 Office（doc/xls/ppt）二进制扫描的最大字节数 */
    public static final long MAX_LEGACY_OFFICE_BYTES = 50L * 1024 * 1024;

    // ==================== 文件类型判断 ====================

    /** 是不是图片（WebView 可以直接显示） */
    public static boolean isImage(String mime, String ext) {
        if (mime != null && mime.startsWith("image/")) {
            return true;
        }
        return ext != null && (ext.equals("png") || ext.equals("jpg") || ext.equals("jpeg")
                || ext.equals("gif") || ext.equals("webp") || ext.equals("bmp")
                || ext.equals("svg") || ext.equals("ico"));
    }

    /** 是不是纯文本（读出来用 &lt;pre&gt; 显示） */
    public static boolean isPlainText(String mime, String ext) {
        // 文本类型的 mime 都算。注意 text/rtf 要排除，
        // 它是带控制字的富文本格式，直接当纯文本读会看到一堆乱码。
        if (mime != null && mime.startsWith("text/")
                && !mime.equals("text/rtf")) {
            return true;
        }
        if (mime != null && (mime.equals("application/json")
                || mime.equals("application/xml")
                || mime.equals("application/javascript")
                || mime.equals("application/x-javascript"))) {
            return true;
        }
        return ext != null && (ext.equals("txt") || ext.equals("log")
                || ext.equals("csv") || ext.equals("md") || ext.equals("json")
                || ext.equals("xml") || ext.equals("html") || ext.equals("htm")
                || ext.equals("ini") || ext.equals("conf") || ext.equals("yml")
                || ext.equals("yaml") || ext.equals("js") || ext.equals("css"));
    }

    /** 是不是 HTML 网页文件 */
    public static boolean isHtml(String mime, String ext) {
        if (mime != null && mime.equals("text/html")) {
            return true;
        }
        return ext != null && (ext.equals("html") || ext.equals("htm"));
    }

    /** 是不是 PDF */
    public static boolean isPdf(String mime, String ext) {
        if (mime != null && mime.equals("application/pdf")) {
            return true;
        }
        return ext != null && ext.equals("pdf");
    }

    /**
     * 是不是 APK 安装包。
     *
     * 除了标准的 .apk，还要认微信发过来的 .apk.1 这种改名文件
     * （微信、QQ 传输安装包时经常加个 .1 后缀）。
     *
     * APK 不能用网页的方式显示，正确的做法是调起系统的安装界面。
     */
    public static boolean isApk(String mime, String ext, String fileName) {
        if (mime != null && mime.equals("application/vnd.android.package-archive")) {
            return true;
        }
        if (ext != null && ext.equals("apk")) {
            return true;
        }
        // 文件名形如 xxx.apk.1 / xxx.apk.2
        return looksLikeRenamedApk(fileName);
    }

    /** 文件名是不是"xxx.apk.数字"这种微信改名过的安装包 */
    public static boolean looksLikeRenamedApk(String fileName) {
        if (fileName == null) {
            return false;
        }
        String lower = fileName.toLowerCase();
        int idx = lower.lastIndexOf(".apk.");
        if (idx < 0) {
            return false;
        }
        // .apk. 后面必须全是数字才算（.apk.bak 之类不算）
        String suffix = lower.substring(idx + 5);
        if (suffix.isEmpty()) {
            return false;
        }
        for (int i = 0; i < suffix.length(); i++) {
            if (suffix.charAt(i) < '0' || suffix.charAt(i) > '9') {
                return false;
            }
        }
        return true;
    }

    /**
     * 把微信改过名的安装包还原成正常的 .apk 文件名。
     *
     * xxx.apk.1  →  xxx.apk
     * xxx.apk.12 →  xxx.apk
     * 其它文件名   →  原样返回
     */
    public static String toApkFileName(String name) {
        if (name == null || name.trim().isEmpty()) {
            return "app.apk";
        }
        if (!looksLikeRenamedApk(name)) {
            return name;
        }
        int idx = name.toLowerCase().lastIndexOf(".apk.");
        // 保留到 ".apk" 为止（".apk." 加上后面一个字符的长度正好是 5）
        return name.substring(0, idx + 4);
    }

    /** 是不是 Word / Excel / PPT（新版格式，本质是 zip 包） */
    public static boolean isOfficeXml(String mime, String ext) {
        if (mime != null && (mime.equals(
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                || mime.equals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                || mime.equals("application/vnd.openxmlformats-officedocument.presentationml.presentation"))) {
            return true;
        }
        return ext != null && (ext.equals("docx") || ext.equals("xlsx") || ext.equals("pptx"));
    }

    /** 是不是新版 Word（docx）。v1.0.17 起单独用开源库渲染出图文格式 */
    public static boolean isDocx(String mime, String ext) {
        if (mime != null && mime.equals(
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document")) {
            return true;
        }
        return ext != null && ext.equals("docx");
    }

    /** 是不是老版 Word（doc）。v1.0.17 起单独用开源库按段落排版显示 */
    public static boolean isDoc(String mime, String ext) {
        if (mime != null && mime.equals("application/msword")) {
            return true;
        }
        return ext != null && ext.equals("doc");
    }

    /**
     * 是不是老版本的 Word / Excel / PPT（.doc / .xls / .ppt）。
     *
     * 老版本是微软自己的二进制格式（不是 zip 包），
     * 里面文字用特殊编码存储，处理方式和新版完全不同。
     */
    public static boolean isLegacyOffice(String mime, String ext) {
        if (mime != null && (mime.equals("application/msword")
                || mime.equals("application/vnd.ms-excel")
                || mime.equals("application/vnd.ms-powerpoint"))) {
            return true;
        }
        return ext != null && (ext.equals("doc") || ext.equals("xls") || ext.equals("ppt"));
    }

    /** 是不是 RTF 富文本（带格式控制字的文本） */
    public static boolean isRtf(String mime, String ext) {
        if (mime != null && (mime.equals("text/rtf") || mime.equals("application/rtf"))) {
            return true;
        }
        return ext != null && ext.equals("rtf");
    }

    /** 是不是电子书 EPUB（本质是 zip 包，里面是网页） */
    public static boolean isEpub(String mime, String ext) {
        if (mime != null && mime.equals("application/epub+zip")) {
            return true;
        }
        return ext != null && ext.equals("epub");
    }

    /**
     * 是不是能用内置播放页播的音视频（v1.0.17 起直接在青橙里播）。
     *
     * mp3 / mp4 是主力，顺带把安卓系统能播的常见格式也认下来；
     * 系统播不了的（如 avi/flv 这类容器）不在列表里，
     * 仍然走"转交其它 App"的老路。
     */
    public static boolean isPlayableMedia(String mime, String ext) {
        return isPlayableAudio(mime, ext) || isPlayableVideo(mime, ext);
    }

    /** 是不是内置播放页支持的音频（mp3 / m4a / wav 等） */
    public static boolean isPlayableAudio(String mime, String ext) {
        if (mime != null && mime.startsWith("audio/")) {
            return true;
        }
        return ext != null && (ext.equals("mp3") || ext.equals("m4a")
                || ext.equals("aac") || ext.equals("wav") || ext.equals("ogg")
                || ext.equals("oga") || ext.equals("flac") || ext.equals("opus")
                || ext.equals("amr"));
    }

    /** 是不是内置播放页支持的视频（mp4 / 3gp / webm 等） */
    public static boolean isPlayableVideo(String mime, String ext) {
        if (mime != null && mime.startsWith("video/")) {
            return true;
        }
        return ext != null && (ext.equals("mp4") || ext.equals("m4v")
                || ext.equals("3gp") || ext.equals("3gpp") || ext.equals("3g2")
                || ext.equals("webm") || ext.equals("mkv") || ext.equals("mov"));
    }

    /** 是不是 OpenDocument 文档（odt / ods / odp，也是 zip 包） */
    public static boolean isOdf(String mime, String ext) {
        if (mime != null && (mime.equals("application/vnd.oasis.opendocument.text")
                || mime.equals("application/vnd.oasis.opendocument.spreadsheet")
                || mime.equals("application/vnd.oasis.opendocument.presentation"))) {
            return true;
        }
        return ext != null && (ext.equals("odt") || ext.equals("ods") || ext.equals("odp"));
    }

    // ==================== 文件准备 ====================

    /**
     * 把别的 App 分享过来的文件（content:// 开头）复制到缓存目录，
     * 复制后就是个普通文件，后面处理起来方便很多。
     *
     * @return 复制后的本地文件；失败返回 null
     */
    public static File copyToCache(Context context, Uri uri, String displayName) {
        try {
            // 和 LocalAssetServer 的 /files/ 映射同一个目录（cache/opened_files）：
            // 文件只通过虚拟 HTTPS 来源交给 WebView，不再暴露 file:// 路径
            File dir = LocalAssetServer.filesDir(context);
            if (dir == null) {
                return null;
            }
            // 文件名里可能有非法字符，换掉
            String name = displayName == null ? "file" : displayName.replaceAll("[\\\\/:*?\"<>|]", "_");
            if (name.length() > 60) {
                name = name.substring(name.length() - 60);
            }
            File out = new File(dir, name);

            // 按地址类型选读取方式：
            //   file:// 开头的直接按本地文件读（安卓 12 的 ContentResolver 不支持 file:// 地址）；
            //   content:// 开头的走系统接口读（微信、QQ 分享文件都是这种）。
            InputStream in;
            if ("file".equals(uri.getScheme())) {
                in = new java.io.FileInputStream(new File(uri.getPath()));
            } else {
                in = context.getContentResolver().openInputStream(uri);
            }
            if (in == null) {
                return null;
            }
            // v1.2.0：用 finally 保证输入/输出流一定关闭（之前异常时只关一半，会泄漏文件描述符）
            FileOutputStream fos = null;
            try {
                fos = new FileOutputStream(out);
                byte[] buffer = new byte[8192];
                int len;
                while ((len = in.read(buffer)) > 0) {
                    fos.write(buffer, 0, len);
                }
            } finally {
                if (fos != null) {
                    try {
                        fos.close();
                    } catch (Exception ignored) {
                    }
                }
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
            return out;
        } catch (Exception e) {
            android.util.Log.e("FileOpener", "copyToCache 复制文件失败：" + e);
            return null;
        }
    }

    /** 取文件的小写扩展名（不含点），取不到返回空串 */
    public static String extensionOf(String name) {
        if (name == null) {
            return "";
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return "";
        }
        return name.substring(dot + 1).toLowerCase();
    }

    /**
     * 文件头是不是 zip 的标记（"PK"）。
     * APK 本质上就是一个 zip 包，所以用这个快速判断文件是不是安装包，
     * 避免把乱七八糟的文件丢给系统安装器。
     */
    public static boolean looksLikeZip(File file) {
        try {
            InputStream in = new java.io.FileInputStream(file);
            byte[] head = new byte[2];
            int len = in.read(head);
            in.close();
            return len == 2 && head[0] == 'P' && head[1] == 'K';
        } catch (Exception e) {
            return false;
        }
    }

    // ==================== 各种内容的渲染 ====================

    /** 读文本文件的内容（自动识别 UTF-8 和 GBK 两种常见中文编码）；超过大小上限返回 null */
    public static String readText(File file) {
        try {
            if (file == null || file.length() > MAX_TEXT_BYTES) {
                return null;
            }
            // 一次把整个文件读进内存（文本文件通常不大，已在上面限制上限）
            byte[] data = readAllBytes(file, MAX_TEXT_BYTES);
            if (data == null) {
                return null;
            }
            // 先按 UTF-8 解码
            String utf = new String(data, Charset.forName("UTF-8"));
            // 出现"替换字符"说明 UTF-8 解码有损坏，
            // 老电脑上保存的中文文本常是 GBK 编码，换 GBK 再试一次
            if (utf.indexOf('\uFFFD') >= 0) {
                String gbk = new String(data, Charset.forName("GBK"));
                if (gbk.indexOf('\uFFFD') < 0) {
                    return gbk;
                }
            }
            return utf;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 把整个文件读成字节数组（文件不存在、读失败或超过 maxBytes 返回 null）。
     * v1.2.0：加了大小上限和 finally 关闭流，避免超大文件把内存撑爆。
     */
    private static byte[] readAllBytes(File file, long maxBytes) {
        java.io.FileInputStream in = null;
        try {
            if (file == null || maxBytes <= 0 || file.length() > maxBytes) {
                return null;
            }
            in = new java.io.FileInputStream(file);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            long total = 0;
            int len;
            while ((len = in.read(buffer)) > 0) {
                total += len;
                if (total > maxBytes) {
                    return null;
                }
                bos.write(buffer, 0, len);
            }
            return bos.toByteArray();
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** 把文本包成一段 HTML 显示（带等宽字体，代码文件好看） */
    public static String textToHtml(String text) {
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<style>body{margin:12px;background:#fff;color:#222;"
                + "font-family:-apple-system,monospace;font-size:13px;line-height:1.6;"
                + "white-space:pre-wrap;word-break:break-word;}"
                + "</style></head><body>" + escapeHtml(text) + "</body></html>";
    }

    /** 把 HTML 转义，防止文件里的尖括号被当成标签执行 */
    public static String escapeHtml(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    /**
     * 用系统自带的 PDF 引擎把每一页渲染成图片，
     * 再拼成一份 HTML 交给 WebView 显示（这样就能翻页看 PDF 了）。
     *
     * @return 生成好的 HTML；失败返回 null
     */
    public static String renderPdfToHtml(File pdf, File cacheDir) {
        PdfRenderer renderer = null;
        ParcelFileDescriptor fd = null;
        try {
            fd = ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY);
            renderer = new PdfRenderer(fd);

            int pageCount = renderer.getPageCount();
            // PDF 页面图片单独放在 cache/qc_pdf 目录里，只通过虚拟 HTTPS 来源 /pdf/ 访问
            File pdfDir = LocalAssetServer.pdfDirIn(cacheDir);
            LocalAssetServer.clearDir(pdfDir);
            StringBuilder sb = new StringBuilder();
            sb.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\">")
                    .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
                    .append("<style>body{margin:0;background:#4a4a4a;}")
                    .append("img{width:100%;display:block;margin:8px 0;background:#fff;}")
                    .append(".tip{padding:12px;color:#fff;font-size:14px;text-align:center;}")
                    .append("</style></head><body>");

            // v1.2.0：页数上限 + 像素预算，防止超大 PDF / 超多页 PDF 把内存和缓存撑爆
            int limit = Math.min(pageCount, MAX_PDF_PAGES);
            long totalPixels = 0;
            int rendered = 0;
            for (int i = 0; i < limit; i++) {
                PdfRenderer.Page page = renderer.openPage(i);
                Bitmap bitmap = null;
                FileOutputStream fos = null;
                try {
                    // PDF 页面尺寸单位是点（1/72 英寸），默认乘 2 让文字更清晰
                    int scale = 2;
                    long baseW = Math.max(1, (long) page.getWidth() * scale);
                    long baseH = Math.max(1, (long) page.getHeight() * scale);
                    // 单页像素超预算：按比例降采样
                    double ratio = (double) MAX_PDF_PAGE_PIXELS / ((double) baseW * baseH);
                    if (ratio < 1.0) {
                        baseW = Math.max(1, (long) (baseW * Math.sqrt(ratio)));
                        baseH = Math.max(1, (long) (baseH * Math.sqrt(ratio)));
                    }
                    // 总像素预算用完了：后面的页不再渲染
                    if (totalPixels + baseW * baseH > MAX_PDF_TOTAL_PIXELS) {
                        page.close();
                        page = null;
                        break;
                    }
                    int width = (int) Math.min(baseW, Integer.MAX_VALUE);
                    int height = (int) Math.min(baseH, Integer.MAX_VALUE);

                    bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                    // 先铺白底，不然透明的地方变黑色
                    Canvas canvas = new Canvas(bitmap);
                    canvas.drawColor(Color.WHITE);
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);

                    // 存成 PNG，HTML 里用 <img> 引用
                    String pageName = "pdf_page_" + (i + 1) + ".png";
                    File img = new File(pdfDir, pageName);
                    fos = new FileOutputStream(img);
                    bitmap.compress(Bitmap.CompressFormat.PNG, 90, fos);
                    totalPixels += (long) width * height;
                    rendered++;

                    sb.append("<img src=\"")
                            .append(LocalAssetServer.BASE)
                            .append(LocalAssetServer.PATH_PDF)
                            .append(pageName)
                            .append("\">");
                } catch (Throwable ignored) {
                    // 某一页渲染失败（含内存不足）就跳过，不影响其它页
                } finally {
                    if (fos != null) {
                        try {
                            fos.close();
                        } catch (Exception ignored) {
                        }
                    }
                    if (bitmap != null) {
                        try {
                            bitmap.recycle();
                        } catch (Exception ignored) {
                        }
                    }
                    if (page != null) {
                        try {
                            page.close();
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
            if (rendered == 0) {
                // 一页都没渲染出来，交给外部 App 打开
                return null;
            }
            if (limit < pageCount) {
                sb.append("<div class=\"tip\">仅显示前 ").append(limit)
                        .append(" 页（共 ").append(pageCount).append(" 页）</div>");
            } else if (rendered < limit) {
                sb.append("<div class=\"tip\">受内存预算限制，仅显示前 ").append(rendered)
                        .append(" 页（共 ").append(pageCount).append(" 页）</div>");
            }
            sb.append("</body></html>");
            return sb.toString();
        } catch (Throwable e) {
            return null;
        } finally {
            if (renderer != null) {
                try {
                    renderer.close();
                } catch (Exception ignored) {
                }
            }
            if (fd != null) {
                try {
                    fd.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /**
     * ZIP 解析守卫（v1.2.0）：统一限制条目数、单条大小、累计大小和压缩率，
     * 并在 finally 里保证 ZipInputStream 一定关闭（之前异常时会泄漏流）。
     */
    private static final class ZipGuard {
        final ZipInputStream zip;
        ZipEntry current;
        int entries;
        long total;
        /** 条目数超过上限：整份文件视为异常压缩包，调用方应放弃解析 */
        boolean aborted;

        ZipGuard(File file) throws java.io.IOException {
            this.zip = new ZipInputStream(new java.io.FileInputStream(file));
        }

        /** 取下一个条目；超过条目数上限时置 aborted 并返回 null（视为异常压缩包） */
        ZipEntry next() throws java.io.IOException {
            ZipEntry e = zip.getNextEntry();
            current = e;
            if (e != null && ++entries > MAX_ZIP_ENTRIES) {
                aborted = true;
                current = null;
                return null;
            }
            return e;
        }

        /**
         * 读取当前条目的全部内容（UTF-8）。
         * 超过单条上限、累计上限或压缩率异常时返回 null，由调用方放弃解析。
         */
        String readCurrent() throws java.io.IOException {
            ZipEntry cur = current;
            long compressed = cur == null ? -1 : cur.getCompressedSize();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            long entryBytes = 0;
            int len;
            while ((len = zip.read(buffer)) > 0) {
                entryBytes += len;
                total += len;
                if (entryBytes > MAX_ZIP_ENTRY_BYTES || total > MAX_ZIP_TOTAL_BYTES) {
                    return null;
                }
                // 流式压缩率检查：ZipInputStream 里的 compressedSize 常为 -1，
                // 拿得到才校验；拿不到就靠上面的绝对大小上限兜底
                if (compressed > 0 && entryBytes > compressed * MAX_ZIP_RATIO) {
                    return null;
                }
                bos.write(buffer, 0, len);
            }
            return bos.toString("UTF-8");
        }

        void close() {
            try {
                zip.close();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * 从 Word / Excel / PPT 文件里把文字提取出来。
     *
     * 这些文件本质是一个 zip 压缩包，里面是 XML，
     * 把 XML 里的文字节点抓出来拼起来就能看了。
     *
     * @return 提取到的文字；失败或超出安全阈值返回 null
     */
    public static String extractOfficeText(File file) {
        StringBuilder sb = new StringBuilder();
        ZipGuard guard = null;
        try {
            guard = new ZipGuard(file);
            ZipEntry entry;
            while ((entry = guard.next()) != null) {
                String name = entry.getName();
                // Word 正文、Excel 共享字符串、Excel 表格、PPT 每页幻灯片
                boolean isWord = name.equals("word/document.xml");
                boolean isExcelShared = name.startsWith("xl/sharedStrings.xml");
                boolean isExcelSheet = name.startsWith("xl/worksheets/") && name.endsWith(".xml");
                boolean isSlide = name.startsWith("ppt/slides/slide") && name.endsWith(".xml");
                if (entry.isDirectory() || !(isWord || isExcelShared || isExcelSheet || isSlide)) {
                    continue;
                }

                String xml = guard.readCurrent();
                if (xml == null) {
                    // 超出阈值（压缩炸弹/超大文档）：整份放弃
                    return null;
                }

                if (isWord) {
                    // Word：每个 <w:p> 是一个段落，按段落切分，段与段之间换行
                    for (String para : xml.split("</w:p>")) {
                        String t = extractXmlText(para, false);
                        if (!TextUtils.isEmpty(t.trim())) {
                            if (sb.length() > 0) {
                                sb.append('\n');
                            }
                            sb.append(t);
                        }
                    }
                } else if (isExcelSheet) {
                    // Excel 表格：每个 <row> 是一行，按行切分，行与行之间换行
                    for (String row : xml.split("</row>")) {
                        String t = extractXmlText(row, true);
                        if (!TextUtils.isEmpty(t.trim())) {
                            if (sb.length() > 0) {
                                sb.append('\n');
                            }
                            sb.append(t);
                        }
                    }
                } else {
                    // 共享字符串和 PPT 幻灯片：整块提取即可
                    String t = extractXmlText(xml, isExcelShared);
                    if (!TextUtils.isEmpty(t.trim())) {
                        if (sb.length() > 0) {
                            sb.append("\n\n");
                        }
                        sb.append(t);
                    }
                }
            }
            if (guard.aborted) {
                return null;   // 条目数超过上限：整份放弃
            }
            return sb.length() > 0 ? sb.toString() : null;
        } catch (Exception e) {
            return null;
        } finally {
            if (guard != null) {
                guard.close();
            }
        }
    }

    /**
     * 从 XML 里把文字内容抓出来。
     *
     * Word 的文字在 &lt;w:t&gt; 里，PPT 在 &lt;a:t&gt; 里，
     * Excel 在 &lt;t&gt;（文字）和 &lt;v&gt;（数字）里。
     *
     * 之前用 indexOf 找 "&lt;t" 的方法有个 bug：
     * 它匹配不到 &lt;w:t&gt; 和 &lt;a:t&gt;（因为尖括号后面跟的是 w 和 a），
     * 导致 docx、pptx 提取出来是空的。这次改用正则，三种写法都能认。
     *
     * @param xml          要解析的 XML 原文
     * @param includeValue 是否连 &lt;v&gt;（Excel 里的数字单元格）一起抓
     */
    private static String extractXmlText(String xml, boolean includeValue) {
        // 正则说明：
        //   <(?:w:|a:)?t ...>  =  <t>、<w:t>、<a:t> 三种开头都能匹配
        //   (?:\s[^>]*)?       =  标签里可能有的属性（如 xml:space="preserve"）
        //   (.*?)              =  文字内容（非贪婪）
        //   </\1>              =  用反向引用保证结束标签和开始标签一致
        String tag = includeValue ? "(?:(?:w:|a:)?t|v)" : "(?:w:|a:)?t";
        java.util.regex.Pattern p = java.util.regex.Pattern.compile(
                "<(" + tag + ")(?:\\s[^>]*)?>(.*?)</\\1>",
                java.util.regex.Pattern.DOTALL);
        java.util.regex.Matcher m = p.matcher(xml);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String piece = m.group(2);
            if (!TextUtils.isEmpty(piece)) {
                out.append(piece);
            }
        }
        return out.toString();
    }

    /**
     * 从老版本的 .doc / .ppt 文件里抓取文字。
     *
     * 老版 Office 是微软的二进制格式（OLE 复合文档），
     * 完整解析需要专业的库（体积很大）。这里用一个实用的笨办法：
     * 老 Word / PPT 的正文文字在文件里是按"UTF-16 小端"编码存放的
     * （每个字占 2 个字节），所以按两个字节一组解读，
     * 把连续出现的"可显示字符"当成正文抓出来。
     *
     * 这样抓出来的文字会夹带少量无关字符，但主体内容能正常阅读，
     * 比打开一堆乱码强得多。
     *
     * @return 提取到的文字；提取失败返回 null
     */
    public static String extractLegacyOfficeText(File file) {
        try {
            byte[] data = readAllBytes(file, MAX_LEGACY_OFFICE_BYTES);
            if (data == null || data.length < 8) {
                return null;
            }
            StringBuilder result = new StringBuilder();
            StringBuilder current = new StringBuilder();
            // 从偶数位置开始，两个字节拼成一个字符（UTF-16 小端）
            for (int i = 0; i + 1 < data.length; i += 2) {
                int code = (data[i] & 0xFF) | ((data[i + 1] & 0xFF) << 8);
                char c = (char) code;
                if (isReadableChar(c)) {
                    current.append(c);
                } else {
                    // 遇到不可读字符：当前攒的文字够长就算一段正文
                    if (current.length() >= 4) {
                        if (result.length() > 0) {
                            result.append('\n');
                        }
                        result.append(current);
                    }
                    current.setLength(0);
                }
            }
            if (current.length() >= 4) {
                if (result.length() > 0) {
                    result.append('\n');
                }
                result.append(current);
            }
            return result.length() > 0 ? result.toString() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 是不是"可以显示"的字符（汉字、字母、数字、常用标点等） */
    private static boolean isReadableChar(char c) {
        // 控制字符（如换行、制表、各种看不见的二进制字符）都是杂音，过滤掉
        if (Character.isISOControl(c) || c == '\uFFFD') {
            return false;
        }
        // 微软私有区字符（Word 域代码产生的杂音，如 \uF00A）也过滤掉
        if (c >= 0xE000 && c <= 0xF8FF) {
            return false;
        }
        // 剩下的可见字符（空格及以上）都算可读
        return c >= 0x20;
    }

    /**
     * 从 RTF 富文本里把纯文字提取出来。
     *
     * RTF 文件里除了正文，还夹杂着一堆 "控制字"
     * （比如 \b 表示加粗、\par 表示换行、{\rtf1...} 这种格式组）。
     * 这个方法把控制字全部剥掉，只留下真正显示的文字。
     */
    public static String extractRtfText(String rtf) {
        if (rtf == null) {
            return null;
        }
        // \par 是 RTF 里的"换行"，先替换成真正的换行符
        String text = rtf.replace("\\par", "\n")
                .replace("\\line", "\n")
                .replace("\\tab", "\t");

        StringBuilder out = new StringBuilder();
        boolean inControl = false;   // 是不是正在读一个控制字（\ 开头的一串）
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inControl) {
                // 正在控制字内部：遇到空格、字母数字下划线继续跳过，
                // 遇到 { } 或其它符号就结束控制字
                if (c == ' ' || Character.isLetterOrDigit(c) || c == '_') {
                    continue;
                }
                inControl = false;
                // 控制字结束，当前字符按普通字符继续处理（不 continue，走下面的逻辑）
            }
            if (c == '\\') {
                inControl = true;
            } else if (c == '{' || c == '}') {
                // 格式组的花括号直接丢掉
            } else if (c == '\n') {
                out.append('\n');
            } else {
                out.append(c);
            }
        }
        String result = out.toString().trim();
        return result.isEmpty() ? null : result;
    }

    /**
     * 从 EPUB 电子书里提取文字。
     *
     * EPUB 本质是个 zip 包，正文存在 .xhtml / .html 网页文件里，
     * 把网页标签剥掉就是纯文字。
     */
    public static String extractEpubText(File file) {
        return extractTextFromZip(file, new String[]{".xhtml", ".html", ".htm"});
    }

    /**
     * 从 OpenDocument 文档（odt / ods / odp）里提取文字。
     *
     * 这些格式也是 zip 包，文字存在 content.xml 里，
     * 段落是 &lt;text:p&gt; 节点。先把每个段落转成一行，再剥标签。
     */
    public static String extractOdfText(File file) {
        ZipGuard guard = null;
        try {
            guard = new ZipGuard(file);
            ZipEntry entry;
            String contentXml = null;
            while ((entry = guard.next()) != null) {
                if (entry.getName().equals("content.xml") && !entry.isDirectory()) {
                    contentXml = guard.readCurrent();
                    if (contentXml == null) {
                        return null;
                    }
                    break;
                }
            }
            if (guard.aborted) {
                return null;   // 条目数超过上限：整份放弃
            }
            if (contentXml == null) {
                return null;
            }
            // 段落结束换行，让文字有段落感
            contentXml = contentXml.replace("</text:p>", "</text:p>\n");
            String text = stripTags(contentXml);
            // XML 实体还原成真正的字符（&amp; → & 等）
            text = text.replace("&amp;", "&").replace("&lt;", "<")
                    .replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'");
            text = text.trim();
            return text.isEmpty() ? null : text;
        } catch (Exception e) {
            return null;
        } finally {
            if (guard != null) {
                guard.close();
            }
        }
    }

    /**
     * 从 zip 包里把所有网页文件（按后缀找）的文字提取出来拼在一起。
     * EPUB 正文就是靠这个提取的。
     */
    private static String extractTextFromZip(File file, String[] suffixes) {
        StringBuilder sb = new StringBuilder();
        ZipGuard guard = null;
        try {
            guard = new ZipGuard(file);
            ZipEntry entry;
            while ((entry = guard.next()) != null) {
                String name = entry.getName().toLowerCase();
                boolean want = false;
                for (String suffix : suffixes) {
                    if (name.endsWith(suffix)) {
                        want = true;
                        break;
                    }
                }
                if (!want || entry.isDirectory()) {
                    continue;
                }
                String html = guard.readCurrent();
                if (html == null) {
                    // 超出阈值（压缩炸弹/超大电子书）：整份放弃
                    return null;
                }
                // 段落类标签结束的地方补个换行，不然整本书挤成一大段
                html = html.replace("</p>", "</p>\n")
                        .replace("</div>", "</div>\n")
                        .replace("</h1>", "</h1>\n")
                        .replace("</h2>", "</h2>\n")
                        .replace("</h3>", "</h3>\n")
                        .replace("</br>", "</br>\n")
                        .replace("<br/>", "\n")
                        .replace("<br />", "\n");
                String text = stripTags(html);
                text = text.replace("&amp;", "&").replace("&lt;", "<")
                        .replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
                        .replace("&nbsp;", " ");
                if (!TextUtils.isEmpty(text.trim())) {
                    if (sb.length() > 0) {
                        sb.append("\n\n");
                    }
                    sb.append(text.trim());
                }
            }
            if (guard.aborted) {
                return null;   // 条目数超过上限：整份放弃
            }
            return sb.length() > 0 ? sb.toString() : null;
        } catch (Exception e) {
            return null;
        } finally {
            if (guard != null) {
                guard.close();
            }
        }
    }

    /**
     * 把 HTML / XML 里所有标签剥掉，只留下文字。
     * （script 和 style 里的内容一起剥掉，避免干扰正文）
     */
    private static String stripTags(String html) {
        if (html == null) {
            return "";
        }
        // 先去掉 <script>...</script> 和 <style>...</style> 整块
        String text = html.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", " ");
        // 再去掉所有剩余的标签
        text = text.replaceAll("(?s)<[^>]*>", "");
        return text;
    }

    /** 解析超限或失败时给用户的统一提示 */
    public static final String MSG_PARSE_LIMIT =
            "文件过大或格式异常，无法在青橙内预览，已转交其它应用打开";

    /**
     * 图片显示前的尺寸保护（v1.2.0）。
     *
     * 小图原样返回；超大图（总像素或单边超过上限）先在后台缩到安全尺寸再交给 WebView 解码，
     * 防止几千万像素的大图把 WebView 渲染进程撑爆。
     * 注意：解码和压缩都很耗时，必须在后台线程调用；失败时返回原文件。
     */
    public static File prepareImageForView(File src) {
        if (src == null || !src.isFile()) {
            return src;
        }
        String lower = src.getName().toLowerCase();
        // SVG 是矢量图、ICO 是小图标，不走位图解码
        if (lower.endsWith(".svg") || lower.endsWith(".ico")) {
            return src;
        }
        Bitmap decoded = null;
        Bitmap scaled = null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(src.getAbsolutePath(), bounds);
            int w = bounds.outWidth;
            int h = bounds.outHeight;
            if (w <= 0 || h <= 0) {
                return src;
            }
            if ((long) w * h <= MAX_IMAGE_PIXELS && Math.max(w, h) <= MAX_IMAGE_SIDE) {
                return src;
            }
            // inSampleSize 只能取 2 的幂，先粗略缩到上限的一半以内
            int sample = 1;
            while (sample < 64
                    && ((long) (w / sample) * (h / sample) > MAX_IMAGE_PIXELS / 2
                    || Math.max(w / sample, h / sample) > MAX_IMAGE_SIDE / 2)) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            decoded = BitmapFactory.decodeFile(src.getAbsolutePath(), opts);
            if (decoded == null) {
                return src;
            }
            int bw = decoded.getWidth();
            int bh = decoded.getHeight();
            double ratio = 1.0;
            if ((long) bw * bh > MAX_IMAGE_PIXELS) {
                ratio = Math.min(ratio, Math.sqrt((double) MAX_IMAGE_PIXELS / ((double) bw * bh)));
            }
            if (Math.max(bw, bh) > MAX_IMAGE_SIDE) {
                ratio = Math.min(ratio, (double) MAX_IMAGE_SIDE / Math.max(bw, bh));
            }
            Bitmap out = decoded;
            if (ratio < 1.0) {
                int nw = Math.max(1, (int) (bw * ratio));
                int nh = Math.max(1, (int) (bh * ratio));
                scaled = Bitmap.createScaledBitmap(decoded, nw, nh, true);
                out = scaled;
            }
            File dst = new File(src.getParentFile(), "view_" + src.getName() + ".jpg");
            FileOutputStream fos = null;
            try {
                fos = new FileOutputStream(dst);
                out.compress(Bitmap.CompressFormat.JPEG, 88, fos);
            } finally {
                if (fos != null) {
                    try {
                        fos.close();
                    } catch (Exception ignored) {
                    }
                }
            }
            if (scaled != null && scaled != decoded) {
                scaled.recycle();
            }
            decoded.recycle();
            return dst.exists() && dst.length() > 0 ? dst : src;
        } catch (Throwable t) {
            // 解码失败/内存不足：交回原文件，让 WebView 自己尝试
            try {
                if (scaled != null && scaled != decoded) {
                    scaled.recycle();
                }
            } catch (Throwable ignored) {
            }
            try {
                if (decoded != null) {
                    decoded.recycle();
                }
            } catch (Throwable ignored) {
            }
            return src;
        }
    }

    /** DOCX 是否在可渲染的大小上限内（v1.2.0：50MB） */
    public static boolean isDocxPreviewable(File file) {
        return file != null && file.isFile() && file.length() <= MAX_DOCX_BYTES;
    }

    /**
     * 图片查看页（v1.2.0）。
     *
     * 以前把图片地址直接交给 WebView 当文档加载，部分内核（如 WebView 91）会把宽度超过屏幕的图
     * 定位到可视区域下方，用户看到的是一片全黑。改成加载一个极简查看页：黑色背景、图片居中、
     * 按屏幕宽高自适应缩小，双指缩放仍由 WebView 自己处理。
     *
     * @param imgUrl 图片的虚拟 HTTPS 地址（LocalAssetServer /files/ 下的文件）
     */
    public static String imageToHtml(String imgUrl) {
        String safe = imgUrl == null ? "" : imgUrl
                .replace("&", "&amp;")
                .replace("\"", "&quot;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0, maximum-scale=8.0, user-scalable=yes\">"
                + "<style>"
                + "html,body{margin:0;padding:0;height:100%;background:#000;}"
                + "body{display:-webkit-box;display:-webkit-flex;display:flex;"
                + "-webkit-box-align:center;-webkit-align-items:center;align-items:center;"
                + "-webkit-box-pack:center;-webkit-justify-content:center;justify-content:center;}"
                + "img{display:block;max-width:100%;max-height:100%;width:auto;height:auto;}"
                + "</style></head><body><img src=\"" + safe + "\" alt=\"\"></body></html>";
    }

    // ==================== 转交给别的 App ====================

    /**
     * 把文件转交给手机上能处理它的 App（比如 WPS、微信、PDF 阅读器）。
     *
     * @return 成功弹出选择器返回 true
     */
    public static boolean openExternally(Context context, Uri uri, String mime) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, mime == null ? "*/*" : mime);
            // 临时授予读取权限（微信、QQ 分享文件时需要）
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

            Intent chooser = Intent.createChooser(intent, "选择要打开的应用");
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            // v1.2.0：把青橙自己从候选里排除——否则遇到只有青橙认得的文件类型时，
            // "转交其它应用"会经系统选择器又转回 FileActivity，形成死循环
            try {
                chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS,
                        new android.content.ComponentName[]{
                                new android.content.ComponentName(context, FileActivity.class)});
            } catch (Throwable ignored) {
            }
            context.startActivity(chooser);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 在 WebView 里显示一段 HTML（本地文件） */
    public static void showHtml(WebView webView, String html, String baseUrl) {
        webView.loadDataWithBaseURL(baseUrl, html, "text/html", "utf-8", null);
    }

    /**
     * 把本地文件变成能直接丢给 WebView 的网址。
     *
     * 关键：文件名里常有中文和空格，必须做 URL 编码，
     * 否则 WebView 会解析失败（表现就是图片一片空白）。
     */
    public static String toFileUrl(File file) {
        try {
            return Uri.fromFile(file).toString();
        } catch (Exception e) {
            return "file://" + file.getAbsolutePath();
        }
    }

    /** 把本地文件夹变成 baseUrl（结尾带斜杠） */
    public static String toFileUrlOfDir(File dir) {
        try {
            String url = Uri.fromFile(dir).toString();
            if (!url.endsWith("/")) {
                url = url + "/";
            }
            return url;
        } catch (Exception e) {
            return "file://" + dir.getAbsolutePath() + "/";
        }
    }
}
