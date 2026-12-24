package com.qingcheng.browser;

import android.webkit.JavascriptInterface;

import java.io.File;
import java.io.FileInputStream;

/**
 * 给 docx 渲染页（assets/docx_view.html）提供文件内容的 JS 桥（v1.3.0 阶段 4 从 FileActivity 拆出）。
 *
 * 页面加载后调用 QCDoc.readBase64() 拿到文件字节（base64），
 * 交给 mammoth.js 解析成网页。整个流程都在本地完成，不联网。
 */
public final class DocxBridge {

    private volatile File docxFile;

    /** 设置当前要渲染的 docx 文件（在 loadUrl 之前调用） */
    public void setFile(File file) {
        this.docxFile = file;
    }

    @JavascriptInterface
    public String readBase64() {
        File f = docxFile;
        if (f == null || !f.exists()) {
            return "";
        }
        // v1.2.0：超过 DOCX 大小上限直接拒绝读取；并在读取循环里再次限长，异常时也保证关流
        if (!FileOpener.isDocxPreviewable(f)) {
            return "";
        }
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            long total = 0;
            int len;
            while ((len = in.read(buffer)) > 0) {
                total += len;
                if (total > FileOpener.MAX_DOCX_BYTES) {
                    return "";
                }
                bos.write(buffer, 0, len);
            }
            return android.util.Base64.encodeToString(
                    bos.toByteArray(), android.util.Base64.NO_WRAP);
        } catch (Exception e) {
            return "";
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
    }
}