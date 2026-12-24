package com.qingcheng.browser;

import android.webkit.JavascriptInterface;

import com.qingcheng.browser.core.BlobCodec;

import org.json.JSONObject;

/**
 * 网页 → App 的 blob 内容通道（v1.3.0 阶段 4 从 BrowserActivity 拆出）。
 *
 * 流程：网页里 fetch(blobUrl) 读成 dataURL → JSON.stringify → QCBlob.receive(payload)；
 * App 收到后在后台线程解码并写入下载目录。JS 侧虽然有 20MB 拦截，但网页可以绕过 JS
 * 直接调用 QCBlob.receive，所以 Native 端在「解析 JSON 之前」先按字符串长度拦截（v1.3.0 附加项）。
 */
public final class BlobChannel {

    /** 注入到网页里的 JS 桥名 */
    public static final String JS_NAME = "QCBlob";

    public interface Host {
        /** 弹轻提示（实现方需保证可在任意线程调用） */
        void toast(String msg);

        /** 在后台线程把字节保存到下载目录并提示结果 */
        void saveToDownloads(byte[] bytes, String name, String mime);
    }

    private final Host host;

    public BlobChannel(Host host) {
        this.host = host;
    }

    /** 组装「网页里读取 blob 内容并回传」的 JS 代码 */
    public static String fetchJs(String url, String name) {
        return "(function(){try{"
                + "var u=" + JSONObject.quote(url) + ";"
                + "var nm=" + JSONObject.quote(name == null ? "" : name) + ";"
                + "var MAX=20*1024*1024;"
                + "fetch(u).then(function(r){return r.blob();}).then(function(b){"
                + "if(b.size>MAX){window.QCBlob.error('内容超过 20 MB，暂不支持这种方式保存');return;}"
                + "var fr=new FileReader();"
                + "fr.onload=function(){try{window.QCBlob.receive(JSON.stringify({name:nm,mime:b.type,data:fr.result}))}catch(e){}};"
                + "fr.onerror=function(){try{window.QCBlob.error('读取内容失败')}catch(e){}};"
                + "fr.readAsDataURL(b);"
                + "}).catch(function(){try{window.QCBlob.error('读取内容失败，网页可能限制了访问')}catch(e){}});"
                + "}catch(e){try{window.QCBlob.error('读取内容失败')}catch(e2){}}})();";
    }

    /**
     * 网页回传 dataURL。由 JS 线程调用（非 UI 线程）。
     */
    @JavascriptInterface
    public void receive(String payload) {
        // 第一道闸：只量字符串长度，不解析 JSON、不解码，超限直接拒绝
        String sizeError = BlobCodec.checkBlobPayload(payload);
        if (sizeError != null) {
            host.toast(sizeError);
            return;
        }
        try {
            JSONObject o = new JSONObject(payload);
            final String dataUrl = o.optString("data", "");
            final String given = o.optString("name", "");
            final String blobMime = o.optString("mime", "");
            // 第二道闸：dataURL 本身也限长，且必须真的是 data: 开头
            String urlError = BlobCodec.checkBlobDataUrl(dataUrl);
            if (urlError != null) {
                host.toast(urlError);
                return;
            }
            new Thread(() -> {
                BlobCodec.Decoded d = BlobCodec.decodeDataUrl(dataUrl, BlobCodec.MAX_BLOB_DATAURL_CHARS);
                if (!d.ok) {
                    host.toast(d.error);
                    return;
                }
                // 网页 blob 自报的类型最准；自报不了（或报成二进制）就按文件头猜
                String mime = blobMime;
                if (mime == null || mime.isEmpty()
                        || "application/octet-stream".equals(mime)) {
                    mime = BlobCodec.sniffMime(d.bytes);
                }
                String name = BlobCodec.buildSaveName(given, mime,
                        BlobCodec.stamp(System.currentTimeMillis()));
                host.saveToDownloads(d.bytes, name, mime);
            }, "qc-blob-save").start();
        } catch (Exception e) {
            host.toast("保存失败：内容解析出错");
        }
    }

    @JavascriptInterface
    public void error(String msg) {
        host.toast(msg == null || msg.isEmpty() ? "保存失败" : msg);
    }
}