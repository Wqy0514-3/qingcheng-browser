package com.qingcheng.browser;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

/**
 * 系统分享工具。
 *
 * 统一封装「把文件/网页分享出去」的系统调用（Intent.ACTION_SEND），
 * 分享面板里会自动出现微信、QQ 等安装了接收能力的应用——
 * 不需要接微信 SDK，也不需要微信的 AppID 审核。
 *
 * 三个入口：
 *   1. 下载管理页：每一条下载记录多了一个「分享」按钮；
 *   2. 文件查看页：顶部多了一个分享图标，当前文件直接分享；
 *   3. 浏览页菜单：新增「分享网页」，把当前网址+标题发出去。
 */
public final class ShareUtils {

    private ShareUtils() {}

    /**
     * 分享一个文件（图片、视频、PDF、安装包……都能发）。
     *
     * @param uri      文件地址。必须是 content:// 形式
     *                 （磁盘文件先用 FileProvider 转一道）；
     *                 下载管理页的 {@code uriOf()} 已经转好了。
     * @param mime     文件类型，空则按文件名猜；猜不出用通配类型（微信也能收）。
     * @param fileName 文件名，用于面板上显示标题。
     * @return true = 已弹出分享面板；false = 手机上没有任何可接收分享的应用。
     */
    public static boolean shareFile(Context ctx, Uri uri, String mime, String fileName) {
        if (uri == null) {
            return false;
        }
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType((mime == null || mime.isEmpty()) ? guessMime(fileName) : mime);
        i.putExtra(Intent.EXTRA_STREAM, uri);
        // 授予接收方临时读取权限，缺了这句微信会"发送失败"
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return start(ctx, i, "分享" + (fileName == null ? "文件" : "「" + fileName + "」"));
    }

    /**
     * 分享网页链接（标题 + 网址一起发出去）。
     * 微信收到后是可点的文字卡片样式。
     */
    public static boolean sharePage(Context ctx, String url, String title) {
        if (url == null || url.trim().isEmpty()) {
            return false;
        }
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        if (title != null && !title.trim().isEmpty()) {
            i.putExtra(Intent.EXTRA_SUBJECT, title.trim());
            i.putExtra(Intent.EXTRA_TEXT, title.trim() + "\n" + url);
        } else {
            i.putExtra(Intent.EXTRA_TEXT, url);
        }
        return start(ctx, i, "分享网页");
    }

    /** 弹出系统分享面板 */
    private static boolean start(Context ctx, Intent intent, String title) {
        try {
            Intent chooser = Intent.createChooser(intent, title);
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(chooser);
            return true;
        } catch (Exception e) {
            // 设备上没有任何应用注册了接收能力（极少见）
            return false;
        }
    }

    /** 按扩展名猜 MIME 类型；猜不出就给通配类型 */
    private static String guessMime(String fileName) {
        if (fileName == null) {
            return "*/*";
        }
        String name = fileName.toLowerCase();
        if (name.endsWith(".pdf")) return "application/pdf";
        if (name.endsWith(".zip")) return "application/zip";
        if (name.endsWith(".doc") || name.endsWith(".docx")) return "application/msword";
        if (name.endsWith(".xls") || name.endsWith(".xlsx")) return "application/vnd.ms-excel";
        if (name.endsWith(".png")) return "image/png";
        if (name.endsWith(".jpg") || name.endsWith(".jpeg")) return "image/jpeg";
        if (name.endsWith(".gif")) return "image/gif";
        if (name.endsWith(".webp")) return "image/webp";
        if (name.endsWith(".mp4")) return "video/mp4";
        if (name.endsWith(".mp3")) return "audio/mpeg";
        if (name.endsWith(".txt")) return "text/plain";
        return "*/*";
    }
}
