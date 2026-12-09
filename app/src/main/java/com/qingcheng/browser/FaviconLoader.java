package com.qingcheng.browser;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 网站图标（favicon）加载器。
 *
 * 思路：
 *   1. 先从内存缓存找，有就直接显示；
 *   2. 再从手机缓存目录找（上次下载过的）；
 *   3. 都没有就到网站上去下：先试 /apple-touch-icon.png（高清），
 *      再试 /favicon.ico（普通），还不行就放弃，界面上保留字母方块。
 *
 * 所有网络请求都在后台线程做，不会卡住界面。
 */
public class FaviconLoader {

    // 内存缓存：最多存 60 个图标，超出自动回收
    private static final LruCache<String, Bitmap> MEMORY = new LruCache<String, Bitmap>(60) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };

    // 后台线程池，最多同时下载 3 个
    private static final ExecutorService POOL = Executors.newFixedThreadPool(3);
    // 主线程 Handler，下载完切回主线程设置图片
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    // 依次尝试的图标路径，越靠前越清晰
    private static final String[] PATHS = {"/apple-touch-icon.png", "/favicon.ico"};

    // 取不到图标的域名 + 失败时间。
    // 首页每次回到前台都会重新摆一遍快捷入口，如果失败的域名不记账，
    // 每回一次首页就要为每个域名重发 3 个请求（最坏每个等 3 秒×3），
    // 线程池很快被占满，首页会明显发卡。记下来一段时间内不再试。
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> FAILED =
            new java.util.concurrent.ConcurrentHashMap<>();
    // 失败后隔多久再试（6 小时）
    private static final long RETRY_AFTER_FAIL = 6 * 60 * 60 * 1000L;

    // 磁盘缓存目录
    private static File CACHE_DIR;

    /** 在 Activity 启动时调一次，准备好磁盘缓存目录 */
    public static void init(Context context) {
        if (CACHE_DIR == null) {
            CACHE_DIR = new File(context.getApplicationContext().getCacheDir(), "favicons");
            if (!CACHE_DIR.exists()) {
                //noinspection ResultOfMethodCallIgnored
                CACHE_DIR.mkdirs();
            }
        }
    }

    /**
     * 给 ImageView 加载指定网页的网站图标。
     * 加载失败时不做任何事，界面上的字母方块会继续显示。
     */
    public static void load(ImageView view, String pageUrl) {
        String host = hostOf(pageUrl);
        if (host == null) {
            return;
        }
        // 打上标记，防止列表滚动复用时图片"串位"
        view.setTag(host);

        Bitmap mem = MEMORY.get(host);
        if (mem != null) {
            show(view, mem);
            return;
        }
        // 这个域名刚才就取不到图标，别再排一次队、白等 3 秒
        if (failedRecently(host)) {
            return;
        }

        POOL.execute(() -> {
            Bitmap bmp = readFromDisk(host);
            if (bmp == null) {
                bmp = download(host);
                if (bmp != null) {
                    writeToDisk(host, bmp);
                } else {
                    markFailed(host);
                }
            }
            final Bitmap result = bmp;
            if (result != null) {
                MEMORY.put(host, result);
            }
            MAIN.post(() -> {
                // 只有还停留在同一个网址上才设置，避免图片错乱
                if (result != null && host.equals(view.getTag())) {
                    show(view, result);
                }
            });
        });
    }

    private static void show(ImageView view, Bitmap bitmap) {
        view.setImageBitmap(bitmap);
        view.setVisibility(View.VISIBLE);
    }

    /** 这个域名是不是刚失败过（6 小时内） */
    private static boolean failedRecently(String host) {
        Long t = FAILED.get(host);
        if (t == null) {
            return false;
        }
        if (System.currentTimeMillis() - t > RETRY_AFTER_FAIL) {
            FAILED.remove(host);   // 过期了，可以再试一次
            return false;
        }
        return true;
    }

    /** 记下这个域名取不到图标，避免每次都重新发请求 */
    private static void markFailed(String host) {
        // 表别无限长大：正常用不到几百个域名，超了就直接清空重来
        if (FAILED.size() > 500) {
            FAILED.clear();
        }
        FAILED.put(host, System.currentTimeMillis());
    }

    /** 从网址里取出域名，例如 https://www.baidu.com/s?wd=1 → www.baidu.com */
    private static String hostOf(String url) {
        if (url == null) {
            return null;
        }
        try {
            String host = Uri.parse(url).getHost();
            return host == null || host.isEmpty() ? null : host;
        } catch (Exception e) {
            return null;
        }
    }

    /** 下载图标：先 https 高清图标，再 https 普通图标，最后退回 http */
    private static Bitmap download(String host) {
        for (String path : PATHS) {
            Bitmap b = tryFetch("https://" + host + path);
            if (b != null) {
                return b;
            }
        }
        return tryFetch("http://" + host + "/favicon.ico");
    }

    /** 真正发起一次网络请求并解码成图片 */
    private static Bitmap tryFetch(String address) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(address).openConnection();
            conn.setConnectTimeout(3000);   // 3 秒连不上就放弃
            conn.setReadTimeout(3000);      // 3 秒读不到数据就放弃
            conn.setInstanceFollowRedirects(true);
            // 有些网站会拒绝没有浏览器的请求，这里伪装一下
            conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36");
            if (conn.getResponseCode() != 200) {
                return null;
            }
            InputStream in = conn.getInputStream();
            Bitmap bmp = BitmapFactory.decodeStream(in);
            in.close();
            return bmp;
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    // ---------- 磁盘缓存 ----------

    private static File fileFor(String host) {
        // 域名里可能有特殊字符，替换成下划线做文件名更安全
        String safe = host.replaceAll("[^a-zA-Z0-9.\\-]", "_");
        return new File(CACHE_DIR, safe + ".png");
    }

    private static Bitmap readFromDisk(String host) {
        if (CACHE_DIR == null) {
            return null;
        }
        File f = fileFor(host);
        if (!f.exists()) {
            return null;
        }
        return BitmapFactory.decodeFile(f.getAbsolutePath());
    }

    private static void writeToDisk(String host, Bitmap bitmap) {
        if (CACHE_DIR == null) {
            return;
        }
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(fileFor(host));
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        } catch (Exception ignored) {
            // 存不下就算了，下次重新下载
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Exception ignored) {
                    // 关闭失败无需处理
                }
            }
        }
    }
}
