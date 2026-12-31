package com.qingcheng.browser;

import android.os.Handler;
import android.os.Looper;

import com.qingcheng.browser.core.TranslateConfig;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * AI 翻译的网络层（v1.4.0 新增）。
 *
 * 只做两件事：把一批文字发给用户自己配置的 OpenAI 兼容接口
 * （POST {endpoint}/chat/completions），再把返回的 JSON 字符串数组取出来。
 *   - 不内置、不硬编码任何服务商或密钥；请求只发往用户在设置里填的地址；
 *   - 不打印、不记录密钥和网页正文；
 *   - 网络请求全在后台线程，结果回到主线程回调。
 */
public final class AiTranslator {

    /** 回调都在主线程 */
    public interface Callback {
        void onSuccess(List<String> translations);

        void onError(String message);
    }

    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 60_000;
    /** 响应体上限：一次最多 16 段文字，正常几 KB，2MB 足够且防止异常接口灌爆内存 */
    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicInteger THREAD_NO = new AtomicInteger(1);
    /** 两条线程：网页整页翻译顺序发请求（同时只占一条），划词翻译 / 测试连接不排队 */
    private static final ExecutorService POOL = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "qc-translate-" + THREAD_NO.getAndIncrement());
        t.setDaemon(true);
        return t;
    });

    private AiTranslator() {
    }

    /**
     * 把 texts 翻译成 cfg.targetCode 指定的语言。
     * 返回的译文列表与 texts 一一对应、顺序相同。
     */
    public static void translate(final TranslateStore.Config cfg, final List<String> texts,
                                 final Callback cb) {
        if (cb == null) {
            return;
        }
        if (texts == null || texts.isEmpty()) {
            MAIN.post(() -> cb.onSuccess(new ArrayList<>()));
            return;
        }
        if (cfg == null || !cfg.isComplete()) {
            MAIN.post(() -> cb.onError("还没有配置 AI 翻译，请先在「设置 → AI 翻译设置」里填写接口地址和模型名称"));
            return;
        }
        final String endpoint = TranslateConfig.resolveEndpoint(cfg.endpoint);
        if (endpoint.isEmpty()) {
            MAIN.post(() -> cb.onError("接口地址格式不对，请检查「设置 → AI 翻译设置」"));
            return;
        }
        final List<String> copy = new ArrayList<>(texts);
        POOL.execute(() -> {
            try {
                List<String> out = requestOnce(cfg, endpoint, copy);
                MAIN.post(() -> cb.onSuccess(out));
            } catch (TranslateException e) {
                MAIN.post(() -> cb.onError(e.getMessage()));
            } catch (Throwable t) {
                MAIN.post(() -> cb.onError(friendlyError(t)));
            }
        });
    }

    /** 测试连接：把一句简单的话翻成目标语言，成功返回译文，失败返回原因 */
    public static void test(final TranslateStore.Config cfg, final Callback cb) {
        List<String> probe = new ArrayList<>();
        probe.add("Hello, this is a connection test from QingCheng Browser.");
        translate(cfg, probe, cb);
    }

    // ==================== 真正发请求 ====================

    private static final class TranslateException extends Exception {
        TranslateException(String msg) {
            super(msg);
        }
    }

    private static List<String> requestOnce(TranslateStore.Config cfg, String endpoint,
                                            List<String> texts) throws Exception {
        String body = TranslateConfig.buildRequestBody(cfg.model, cfg.sourceCode, cfg.targetCode, texts);
        byte[] payload = body.getBytes(StandardCharsets.UTF_8);

        HttpURLConnection conn = null;
        try {
            URL url = new URL(endpoint);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setDoOutput(true);
            conn.setDoInput(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "QingChengBrowser/1.4");
            if (cfg.apiKey != null && !cfg.apiKey.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + cfg.apiKey);
            }
            conn.setFixedLengthStreamingMode(payload.length);

            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
                os.flush();
            }

            int status = conn.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                String errBody = readLimited(conn.getErrorStream(), 64 * 1024);
                throw new TranslateException(describeHttpError(status, errBody));
            }
            String resp = readLimited(conn.getInputStream(), MAX_RESPONSE_BYTES);
            if (resp == null) {
                throw new TranslateException("AI 响应内容过大，已停止读取");
            }
            String content = extractContent(resp);
            List<String> out = TranslateConfig.parseTranslations(content, texts.size());
            if (out == null || out.size() != texts.size()) {
                throw new TranslateException("AI 返回的格式看不懂，请换一个指令跟随能力更好的模型再试");
            }
            return out;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 从 /chat/completions 的响应 JSON 里取出 choices[0].message.content */
    private static String extractContent(String resp) throws TranslateException {
        try {
            JSONObject root = new JSONObject(resp);
            JSONArray choices = root.optJSONArray("choices");
            if (choices == null || choices.length() == 0) {
                String msg = extractErrorMessage(resp);
                throw new TranslateException(msg.isEmpty()
                        ? "接口返回里没有翻译结果，请确认地址是 OpenAI 兼容的 /chat/completions 接口"
                        : "AI 接口报错：" + msg);
            }
            JSONObject first = choices.optJSONObject(0);
            if (first == null) {
                throw new TranslateException("接口返回格式不对");
            }
            JSONObject message = first.optJSONObject("message");
            if (message == null) {
                JSONObject delta = first.optJSONObject("delta");
                if (delta != null) {
                    message = delta;
                }
            }
            String content = message == null ? null : message.optString("content", "");
            if (content == null) {
                content = "";
            }
            return content;
        } catch (TranslateException e) {
            throw e;
        } catch (Throwable t) {
            throw new TranslateException("接口返回的不是 JSON，请检查接口地址是否正确");
        }
    }

    private static String extractErrorMessage(String body) {
        if (body == null) {
            return "";
        }
        try {
            JSONObject root = new JSONObject(body);
            Object err = root.opt("error");
            String msg = "";
            if (err instanceof JSONObject) {
                msg = ((JSONObject) err).optString("message", "");
            } else if (err instanceof String) {
                msg = (String) err;
            }
            if (msg.isEmpty()) {
                msg = root.optString("message", "");
            }
            return cleanDetail(msg);
        } catch (Throwable t) {
            return cleanDetail(body);
        }
    }

    private static String describeHttpError(int status, String body) {
        String detail = extractErrorMessage(body);
        String prefix;
        if (status == 401 || status == 403) {
            prefix = "API 密钥不对或没有权限（" + status + "）";
        } else if (status == 404) {
            prefix = "接口地址不对（404），请检查地址和模型名称";
        } else if (status == 429) {
            prefix = "请求太频繁或额度不足（429）";
        } else if (status == 400) {
            prefix = "接口拒绝了请求（400）";
        } else if (status >= 500) {
            prefix = "AI 服务暂时不可用（" + status + "）";
        } else {
            prefix = "请求失败（HTTP " + status + "）";
        }
        return detail.isEmpty() ? prefix : prefix + "：" + detail;
    }

    /** 错误信息只留一小段可读文字，去掉 HTML 那种一大坨的内容 */
    private static String cleanDetail(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim().replaceAll("\\s+", " ");
        if (s.startsWith("<") || s.contains("<html")) {
            return "";
        }
        if (s.length() > 160) {
            s = s.substring(0, 160) + "…";
        }
        return s;
    }

    private static String friendlyError(Throwable t) {
        if (t instanceof TranslateException) {
            return t.getMessage();
        }
        if (t instanceof UnknownHostException) {
            return "连不上接口地址，请检查网络和地址是否填对";
        }
        if (t instanceof SocketTimeoutException) {
            String m = t.getMessage();
            if (m != null && m.toLowerCase(Locale.ROOT).contains("connect")) {
                return "连接 AI 接口超时，请检查网络或稍后再试";
            }
            return "AI 接口响应超时，请稍后再试";
        }
        if (t instanceof javax.net.ssl.SSLException) {
            return "HTTPS 证书校验失败，请检查接口地址";
        }
        if (t instanceof java.net.ConnectException) {
            return "连接被拒绝，请确认接口地址和端口可以访问";
        }
        String m = t.getMessage();
        if (m != null && !m.isEmpty()) {
            return "翻译失败：" + cleanDetail(m);
        }
        return "翻译失败，请稍后再试";
    }

    /** 最多读 maxBytes 字节；超过上限返回 null；无论成败都关闭输入流 */
    private static String readLimited(InputStream in, int maxBytes) throws java.io.IOException {
        if (in == null) {
            return "";
        }
        try (InputStream is = in) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) {
                if (bos.size() + n > maxBytes) {
                    return null;
                }
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
