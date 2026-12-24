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

import com.qingcheng.browser.core.DocumentTextExtractor;
import com.qingcheng.browser.core.ImageBudget;
import com.qingcheng.browser.core.ImageHtml;
import com.qingcheng.browser.core.PdfBudget;
import com.qingcheng.browser.core.ZipGuard;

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
    public static final int MAX_ZIP_ENTRIES = ZipGuard.MAX_ENTRIES;
    /** ZIP 单个条目解压后的最大字节数 */
    public static final long MAX_ZIP_ENTRY_BYTES = ZipGuard.MAX_ENTRY_BYTES;
    /** ZIP 所有条目解压后的累计最大字节数 */
    public static final long MAX_ZIP_TOTAL_BYTES = ZipGuard.MAX_TOTAL_BYTES;
    /** 单个条目的最大压缩率（解压/压缩），超过视为异常压缩包 */
    public static final int MAX_ZIP_RATIO = ZipGuard.MAX_RATIO;
    /** PDF 最多渲染的页数 */
    public static final int MAX_PDF_PAGES = PdfBudget.MAX_PAGES;
    /** PDF 单页渲染像素上限（宽×高） */
    public static final long MAX_PDF_PAGE_PIXELS = PdfBudget.MAX_PAGE_PIXELS;
    /** PDF 全部页面渲染像素预算 */
    public static final long MAX_PDF_TOTAL_PIXELS = PdfBudget.MAX_TOTAL_PIXELS;
    /** DOCX 文件大小上限（交给 mammoth 渲染前校验） */
    public static final long MAX_DOCX_BYTES = 50L * 1024 * 1024;
    /** 图片直接交给 WebView 解码时的像素上限；超过先在后台缩到安全尺寸 */
    public static final long MAX_IMAGE_PIXELS = ImageBudget.MAX_PIXELS;
    /** 图片单边最大像素 */
    public static final int MAX_IMAGE_SIDE = ImageBudget.MAX_SIDE;
    /** 纯文本一次读入内存的最大字节数 */
    public static final long MAX_TEXT_BYTES = DocumentTextExtractor.MAX_TEXT_BYTES;
    /** 老版 Office（doc/xls/ppt）二进制扫描的最大字节数 */
    public static final long MAX_LEGACY_OFFICE_BYTES = DocumentTextExtractor.MAX_LEGACY_OFFICE_BYTES;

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

    /** 读文本文件的内容（自动识别 UTF-8 和 GBK）；超过大小上限返回 null。实现见 core.DocumentTextExtractor */
    public static String readText(File file) {
        return DocumentTextExtractor.readText(file);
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
            int limit = PdfBudget.pagesToRender(pageCount);
            long totalPixels = 0;
            int rendered = 0;
            for (int i = 0; i < limit; i++) {
                PdfRenderer.Page page = renderer.openPage(i);
                Bitmap bitmap = null;
                FileOutputStream fos = null;
                try {
                    // PDF 页面尺寸单位是点（1/72 英寸），默认乘 2 让文字更清晰；
                    // 单页超预算按面积等比降采样（纯逻辑见 core.PdfBudget）
                    long[] fitted = PdfBudget.fitPagePixels(page.getWidth(), page.getHeight(),
                            PdfBudget.DEFAULT_SCALE);
                    long baseW = fitted[0];
                    long baseH = fitted[1];
                    // 总像素预算用完了（或这一页超预算）：后面的页不再渲染
                    if (!PdfBudget.fitsBudget(totalPixels, baseW, baseH)) {
                        page.close();
                        page = null;
                        break;
                    }
                    int width = (int) baseW;
                    int height = (int) baseH;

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

    // ==================== 文档文字提取（v1.3.0 实现移到 core.DocumentTextExtractor） ====================

    /** 从 Word / Excel / PPT（Office Open XML）提取文字；超限或失败返回 null */
    public static String extractOfficeText(File file) {
        return DocumentTextExtractor.extractOfficeText(file);
    }

    /** 从老版 doc / xls / ppt 提取文字；超限或失败返回 null */
    public static String extractLegacyOfficeText(File file) {
        return DocumentTextExtractor.extractLegacyOfficeText(file);
    }

    /** 从 RTF 富文本提取纯文字 */
    public static String extractRtfText(String rtf) {
        return DocumentTextExtractor.extractRtfText(rtf);
    }

    /** 从 EPUB 电子书提取文字；超限或失败返回 null */
    public static String extractEpubText(File file) {
        return DocumentTextExtractor.extractEpubText(file);
    }

    /** 从 OpenDocument（odt / ods / odp）提取文字；超限或失败返回 null */
    public static String extractOdfText(File file) {
        return DocumentTextExtractor.extractOdfText(file);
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
            if (ImageBudget.withinBudget(w, h)) {
                return src;
            }
            // inSampleSize 只能取 2 的幂，先粗略缩到上限的一半以内（纯逻辑见 core.ImageBudget）
            int sample = ImageBudget.sampleSize(w, h);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            decoded = BitmapFactory.decodeFile(src.getAbsolutePath(), opts);
            if (decoded == null) {
                return src;
            }
            int bw = decoded.getWidth();
            int bh = decoded.getHeight();
            double ratio = ImageBudget.scaleRatio(bw, bh);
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
        // v1.3.0：查看页支持双击切换「适应屏幕 / 原始大小」，HTML 由 core.ImageHtml 生成（纯 Java 可测）
        return ImageHtml.build(imgUrl);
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
