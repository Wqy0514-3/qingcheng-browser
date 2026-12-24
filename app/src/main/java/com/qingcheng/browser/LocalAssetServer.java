package com.qingcheng.browser;

import android.content.Context;
import android.net.Uri;

import androidx.webkit.WebViewAssetLoader;

import java.io.File;

/**
 * 本地可信资源服务器（v1.1.0 安全整改新增）。
 *
 * 文件查看页以前直接用 file:// 地址把本地文件塞给 WebView，为了显示图片、PDF 页面、
 * docx 渲染页，还得把 setAllowFileAccessFromFileURLs / setAllowUniversalAccessFromFileURLs
 * 全部打开 —— 这意味着任何一份导入的 HTML 都能用 file:// 读走 App 能读到的所有本地文件。
 *
 * 现在统一改用 androidx.webkit 的 WebViewAssetLoader：
 *   - 本地资源挂在一个虚拟的 HTTPS 来源下：https://appassets.androidplatform.net/...
 *     （域名是中性的保留域名，不经过网络，由 shouldInterceptRequest 直接读本地文件返回）；
 *   - 只开放三个明确的白名单目录（后缀目录）：
 *       /assets/ → APK 内置 assets（docx_view.html、mammoth 等）
 *       /files/  → cache/opened_files（文件查看时复制出来的副本，图片预览用）
 *       /html/   → cache/qc_html（导入的 HTML 单独放这里，和别的文件隔离）
 *       /pdf/    → cache/qc_pdf（PDF 逐页渲染出来的图片）
 *   - WebView 关掉 file:// 与 content:// 访问后，页面里的脚本没法再碰任何本地路径；
 *   - 路径穿越（../）由 WebViewAssetLoader 自己拦截（只允许目录内的文件）。
 */
public final class LocalAssetServer {

    /** 虚拟域名：androidx.webkit 的默认保留域名，不会被解析到真实网络 */
    public static final String HOST = WebViewAssetLoader.DEFAULT_DOMAIN;
    /** 虚拟 HTTPS 来源根地址 */
    public static final String BASE = "https://" + HOST;

    public static final String PATH_ASSETS = "/assets/";
    public static final String PATH_FILES = "/files/";
    public static final String PATH_HTML = "/html/";
    public static final String PATH_PDF = "/pdf/";

    /** 内置 docx 渲染页的地址 */
    public static final String ASSET_DOCX_VIEW = BASE + PATH_ASSETS + "docx_view.html";
    /** 文件查看页里 loadDataWithBaseURL 用的虚拟来源（相对路径 / 同源判断都以它为准） */
    public static final String HTML_BASE_URL = BASE + PATH_HTML;

    private static final String DIR_FILES = "opened_files";
    private static final String DIR_HTML = "qc_html";
    private static final String DIR_PDF = "qc_pdf";

    private LocalAssetServer() {
    }

    /** 给某个 WebView 创建资源加载器（每个 WebView 一个实例） */
    public static WebViewAssetLoader build(Context context) {
        Context app = context.getApplicationContext();
        return new WebViewAssetLoader.Builder()
                .addPathHandler(PATH_ASSETS, new WebViewAssetLoader.AssetsPathHandler(app))
                .addPathHandler(PATH_FILES,
                        new WebViewAssetLoader.InternalStoragePathHandler(app, filesDir(app)))
                .addPathHandler(PATH_HTML,
                        new WebViewAssetLoader.InternalStoragePathHandler(app, htmlDir(app)))
                .addPathHandler(PATH_PDF,
                        new WebViewAssetLoader.InternalStoragePathHandler(app,
                                pdfDirIn(app.getCacheDir())))
                .build();
    }

    /** 文件副本目录：cache/opened_files（和 FileOpener.copyToCache 共用同一处） */
    public static File filesDir(Context context) {
        return ensureDir(new File(context.getCacheDir(), DIR_FILES));
    }

    /** 导入 HTML 的隔离目录：cache/qc_html（只放当前正在预览的那份 HTML） */
    public static File htmlDir(Context context) {
        return ensureDir(new File(context.getCacheDir(), DIR_HTML));
    }

    /** PDF 页面图片目录：cache/qc_pdf */
    public static File pdfDirIn(File cacheDir) {
        return ensureDir(new File(cacheDir, DIR_PDF));
    }

    /** 清空某个目录里的直接子文件（只删文件，不递归） */
    public static void clearDir(File dir) {
        if (dir == null || !dir.isDirectory()) {
            return;
        }
        File[] olds = dir.listFiles();
        if (olds == null) {
            return;
        }
        for (File f : olds) {
            if (f.isFile()) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }

    /**
     * 把 dir 里面的 file 换算成虚拟 HTTPS 地址。
     * 文件不在 dir 里（或算不出来）返回 null —— 调用方应放弃加载，绝不能回退到 file://。
     */
    public static String urlFor(String pathPrefix, File dir, File file) {
        if (dir == null || file == null) {
            return null;
        }
        try {
            String basePath = dir.getCanonicalPath();
            String filePath = file.getCanonicalPath();
            String prefix = basePath.endsWith(File.separator)
                    ? basePath : basePath + File.separator;
            if (!filePath.startsWith(prefix)) {
                return null;
            }
            String rel = filePath.substring(prefix.length()).replace(File.separatorChar, '/');
            if (rel.isEmpty()) {
                return null;
            }
            String[] parts = rel.split("/");
            StringBuilder sb = new StringBuilder(BASE).append(pathPrefix);
            for (int i = 0; i < parts.length; i++) {
                if (i > 0) {
                    sb.append('/');
                }
                sb.append(Uri.encode(parts[i]));
            }
            return sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static File ensureDir(File dir) {
        if (dir != null && !dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }
}