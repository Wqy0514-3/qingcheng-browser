package com.qingcheng.browser;

import android.app.DownloadManager;
import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 「青橙浏览器自己的」下载记录存档。
 *
 * 为什么要这个东西？
 *   安卓 11 起的存储规则是：应用只能看到自己下载 / 自己保存的文件。
 *   想看微信、QQ 等其它应用下载的东西，就得申请「所有文件访问」这个特殊权限，
 *   而那等于把整台手机的存储都摊开给浏览器看——对用户来说太重了，也没必要。
 *
 * 所以现在改成：青橙自己发起下载、自己保存的文件，在这里记一笔；
 * 下载管理只读这份记录，不再去翻系统「下载」文件夹，
 * 别家 App 下的东西一概不碰。
 *
 * 记录写在 App 私有目录的 downloads.json 里，卸载 App 才会一起消失。
 */
public class DownloadStore {

    /** 来源：系统下载器下载的（网页里点下载链接） */
    public static final int KIND_DOWNLOAD = 0;
    /** 来源：文件查看页点了「保存」存进下载目录的 */
    public static final int KIND_SAVED = 1;

    private static final String FILE_NAME = "downloads.json";
    /** 一条记录最多留这么多条，太老的自动丢掉，避免文件无限变大 */
    private static final int MAX_RECORDS = 300;

    private static final Object LOCK = new Object();

    /** 一条下载记录 */
    public static class Rec {
        public long id = -1;          // 系统下载器编号（KIND_SAVED 时是 -1）
        public int kind = KIND_DOWNLOAD;
        public String name;           // 显示用的文件名（网页给的中文名优先）
        public String mime;           // 文件类型
        public String url;            // 下载地址（只做排查用，不显示）
        public String uri;            // 媒体库地址（KIND_SAVED 时才有）
        public long time;             // 开始下载的时间
    }

    /** 带上下载进度的记录，给列表直接用 */
    public static class Entry extends Rec {
        public int status = DownloadManager.STATUS_SUCCESSFUL;  // 下载状态
        public long size;      // 已经下载了多少字节
        public long total;     // 一共多少字节
        public int type = -1;  // 分类（图片/视频/安装包/文档），由界面自己判断后填进来
    }

    // ============================================================
    //  增删改查
    // ============================================================

    /** 记一笔「网页里下载的」——在 enqueue 拿到 id 之后调用 */
    public static void addDownload(Context ctx, long id, String name, String mime, String url) {
        Rec r = new Rec();
        r.id = id;
        r.kind = KIND_DOWNLOAD;
        r.name = name;
        r.mime = mime;
        r.url = url;
        r.time = System.currentTimeMillis();
        synchronized (LOCK) {
            List<Rec> all = read(ctx);
            all.add(0, r);            // 新的放最前面
            write(ctx, all);
        }
    }

    /** 记一笔「文件页保存到下载目录的」——在 MediaStore 插入成功后调用 */
    public static void addSaved(Context ctx, String uri, String name, String mime) {
        if (uri == null) {
            return;
        }
        Rec r = new Rec();
        r.kind = KIND_SAVED;
        r.name = name;
        r.mime = mime;
        r.uri = uri;
        r.time = System.currentTimeMillis();
        synchronized (LOCK) {
            List<Rec> all = read(ctx);
            all.add(0, r);
            write(ctx, all);
        }
    }

    /** 下载完成后用磁盘上的真实文件名回填（系统可能给重名文件加了后缀） */
    public static void updateName(Context ctx, long id, String name) {
        if (name == null || name.isEmpty()) {
            return;
        }
        synchronized (LOCK) {
            List<Rec> all = read(ctx);
            boolean changed = false;
            for (Rec r : all) {
                if (r.kind == KIND_DOWNLOAD && r.id == id && !name.equals(r.name)) {
                    r.name = name;
                    changed = true;
                }
            }
            if (changed) {
                write(ctx, all);
            }
        }
    }

    /** 删掉一条（下载器来源） */
    public static void removeDownload(Context ctx, long id) {
        synchronized (LOCK) {
            List<Rec> all = read(ctx);
            List<Rec> keep = new ArrayList<>();
            for (Rec r : all) {
                if (!(r.kind == KIND_DOWNLOAD && r.id == id)) {
                    keep.add(r);
                }
            }
            write(ctx, keep);
        }
    }

    /** 删掉一条（保存到下载目录来源） */
    public static void removeSaved(Context ctx, String uri) {
        synchronized (LOCK) {
            List<Rec> all = read(ctx);
            List<Rec> keep = new ArrayList<>();
            for (Rec r : all) {
                if (!(r.kind == KIND_SAVED && uri != null && uri.equals(r.uri))) {
                    keep.add(r);
                }
            }
            write(ctx, keep);
        }
    }

    /** 清空全部记录（配合删文件一起用） */
    public static void clear(Context ctx) {
        synchronized (LOCK) {
            write(ctx, new ArrayList<>());
        }
    }

    /**
     * 取出所有「文件还在」的下载记录，并顺手清掉已经不存在的。
     *
     * 下载器来源的：按 id 回系统下载器问一次状态和进度；
     * 保存来源的：按 content 地址回媒体库问一次，查不到说明被用户删了。
     */
    public static List<Entry> visible(Context ctx) {
        List<Rec> all = load(ctx);
        List<Entry> result = new ArrayList<>();
        List<Rec> keep = new ArrayList<>();
        DownloadManager dm = (DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);

        for (Rec r : all) {
            Entry e = r.kind == KIND_DOWNLOAD ? resolveDownload(ctx, dm, r) : resolveSaved(ctx, r);
            if (e != null) {
                result.add(e);
                keep.add(r);
            }
        }

        // 有记录已经失效就写回一份干净的，避免下次还查一遍
        if (keep.size() != all.size()) {
            synchronized (LOCK) {
                write(ctx, keep);
            }
        }
        return result;
    }

    /** 下载管理右上角的数量：只数还存在的记录 */
    public static int count(Context ctx) {
        return visible(ctx).size();
    }

    /** 读原始记录（不校验文件是否存在） */
    public static List<Rec> load(Context ctx) {
        synchronized (LOCK) {
            return read(ctx);
        }
    }

    // ============================================================
    //  向系统核对每一条记录
    // ============================================================

    /** 下载器来源：问下载器要状态、进度 */
    private static Entry resolveDownload(Context ctx, DownloadManager dm, Rec r) {
        if (dm == null || r.id < 0) {
            return null;
        }
        Cursor c = null;
        try {
            c = dm.query(new DownloadManager.Query().setFilterById(r.id));
            if (c == null || !c.moveToFirst()) {
                return null;     // 下载器里已经没有这条了（被系统清理或用户删了）
            }
            Entry e = new Entry();
            e.id = r.id;
            e.kind = KIND_DOWNLOAD;
            e.url = r.url;
            e.time = r.time;
            e.mime = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_MEDIA_TYPE));
            e.status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
            e.size = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
            e.total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));

            // 名字以记录里的为准（记录里存的是网页给的中文名），
            // 记录里没有才退回下载器里的标题
            String title = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE));
            e.name = (r.name != null && !r.name.isEmpty()) ? r.name : title;
            if (e.name == null || e.name.isEmpty()) {
                e.name = "未命名文件";
            }
            return e;
        } catch (Exception ex) {
            return null;
        } finally {
            if (c != null) {
                c.close();
            }
        }
    }

    /** 保存来源：问媒体库这个文件还在不在 */
    private static Entry resolveSaved(Context ctx, Rec r) {
        if (r.uri == null) {
            return null;
        }
        // 安卓 9 及以下保存的是磁盘上的普通文件（file:// 地址），直接看文件在不在
        if (r.uri.startsWith("file://")) {
            try {
                File f = new File(Uri.parse(r.uri).getPath());
                if (!f.isFile()) {
                    return null;
                }
                Entry e = new Entry();
                e.kind = KIND_SAVED;
                e.uri = r.uri;
                e.url = r.url;
                e.time = r.time;
                e.status = DownloadManager.STATUS_SUCCESSFUL;
                e.size = f.length();
                e.total = e.size;
                e.mime = r.mime;
                e.name = (r.name != null && !r.name.isEmpty()) ? r.name : f.getName();
                return e;
            } catch (Exception ex) {
                return null;
            }
        }
        Cursor c = null;
        try {
            ContentResolver cr = ctx.getContentResolver();
            c = cr.query(Uri.parse(r.uri),
                    new String[]{MediaStore.MediaColumns.SIZE,
                            MediaStore.MediaColumns.DISPLAY_NAME,
                            MediaStore.MediaColumns.MIME_TYPE},
                    null, null, null);
            if (c == null || !c.moveToFirst()) {
                return null;   // 文件被删了，媒体库里也没了
            }
            Entry e = new Entry();
            e.kind = KIND_SAVED;
            e.uri = r.uri;
            e.url = r.url;
            e.time = r.time;
            e.status = DownloadManager.STATUS_SUCCESSFUL;
            e.size = c.isNull(0) ? 0 : c.getLong(0);
            e.total = e.size;
            String diskName = c.isNull(1) ? null : c.getString(1);
            String mime = c.isNull(2) ? null : c.getString(2);
            e.mime = (mime != null && !mime.isEmpty()) ? mime : r.mime;
            e.name = (r.name != null && !r.name.isEmpty()) ? r.name : diskName;
            if (e.name == null || e.name.isEmpty()) {
                e.name = "未命名文件";
            }
            return e;
        } catch (Exception ex) {
            return null;
        } finally {
            if (c != null) {
                c.close();
            }
        }
    }

    // ============================================================
    //  JSON 读写
    // ============================================================

    private static File fileOf(Context ctx) {
        return new File(ctx.getFilesDir(), FILE_NAME);
    }

    private static List<Rec> read(Context ctx) {
        List<Rec> list = new ArrayList<>();
        File f = fileOf(ctx);
        if (!f.exists()) {
            return list;
        }
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int len;
            while ((len = in.read(buf)) > 0) {
                bos.write(buf, 0, len);
            }
            JSONArray arr = new JSONArray(new String(bos.toByteArray(), StandardCharsets.UTF_8));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                Rec r = new Rec();
                r.id = o.optLong("id", -1);
                r.kind = o.optInt("kind", KIND_DOWNLOAD);
                r.name = o.optString("name", null);
                r.mime = o.optString("mime", null);
                r.url = o.optString("url", null);
                r.uri = o.optString("uri", null);
                r.time = o.optLong("time", 0L);
                list.add(r);
            }
        } catch (Exception e) {
            // 文件坏了就当没有记录，不要让下载管理打不开
            list.clear();
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Exception ignored) {
            }
        }
        return list;
    }

    private static void write(Context ctx, List<Rec> list) {
        // 只留最近的若干条
        List<Rec> out = list.size() > MAX_RECORDS ? list.subList(0, MAX_RECORDS) : list;
        JSONArray arr = new JSONArray();
        for (Rec r : out) {
            JSONObject o = new JSONObject();
            try {
                o.put("id", r.id);
                o.put("kind", r.kind);
                o.put("name", r.name == null ? "" : r.name);
                o.put("mime", r.mime == null ? "" : r.mime);
                o.put("url", r.url == null ? "" : r.url);
                o.put("uri", r.uri == null ? "" : r.uri);
                o.put("time", r.time);
                arr.put(o);
            } catch (Exception ignored) {
            }
        }
        FileOutputStream fout = null;
        try {
            fout = new FileOutputStream(fileOf(ctx));
            fout.write(arr.toString().getBytes(StandardCharsets.UTF_8));
            fout.flush();
        } catch (Exception ignored) {
            // 写不进去最多是这次记录丢了，不影响下载本身
        } finally {
            try {
                if (fout != null) {
                    fout.close();
                }
            } catch (Exception ignored) {
            }
        }
    }

    // ============================================================
    //  老版本记录导入（只导一次）
    // ============================================================

    private static final String PREF_MIGRATED = "download_store_migrated";

    /**
     * v1.0.3 及以前的版本把下载记录只存在系统下载器里（没有本地存档）。
     * 这里在升级后第一次打开下载管理时，把那时自己下的文件补进存档，
     * 免得用户一看"下载记录全空了"。
     *
     * 只认 description 是「青橙浏览器下载」的那些——那是老版本下载时统一写的备注，
     * 别家 App 的下载不会带这句话，所以不会把别人的文件扯进来。
     */
    public static void migrateLegacy(Context ctx, DownloadManager dm) {
        if (dm == null) {
            return;
        }
        boolean done = ctx.getSharedPreferences("qingcheng_downloads", Context.MODE_PRIVATE)
                .getBoolean(PREF_MIGRATED, false);
        if (done) {
            return;
        }

        List<Rec> found = new ArrayList<>();
        Cursor c = null;
        try {
            c = dm.query(new DownloadManager.Query());
            if (c != null) {
                int idCol = c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID);
                int titleCol = c.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE);
                int descCol = c.getColumnIndexOrThrow(DownloadManager.COLUMN_DESCRIPTION);
                int mimeCol = c.getColumnIndexOrThrow(DownloadManager.COLUMN_MEDIA_TYPE);
                int uriCol = c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI);
                while (c.moveToNext()) {
                    String desc = c.getString(descCol);
                    if (desc == null || !desc.startsWith("青橙浏览器")) {
                        continue;         // 不是自己下的，跳过
                    }
                    Rec r = new Rec();
                    r.id = c.getLong(idCol);
                    r.kind = KIND_DOWNLOAD;
                    r.mime = c.getString(mimeCol);
                    r.url = null;
                    // 优先用磁盘上的真实文件名（可能是中文），没有就用标题
                    r.name = nameFromLocalUri(c.getString(uriCol));
                    if (r.name == null || r.name.isEmpty()) {
                        r.name = c.getString(titleCol);
                    }
                    found.add(r);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }

        if (!found.isEmpty()) {
            synchronized (LOCK) {
                List<Rec> all = read(ctx);
                for (Rec r : found) {
                    boolean exists = false;
                    for (Rec old : all) {
                        if (old.kind == KIND_DOWNLOAD && old.id == r.id) {
                            exists = true;
                            break;
                        }
                    }
                    if (!exists) {
                        r.time = System.currentTimeMillis();
                        all.add(r);
                    }
                }
                write(ctx, all);
            }
        }

        ctx.getSharedPreferences("qingcheng_downloads", Context.MODE_PRIVATE)
                .edit().putBoolean(PREF_MIGRATED, true).apply();
    }

    /** 从 file:///storage/emulated/0/Download/xx.apk 里取出文件名 */
    private static String nameFromLocalUri(String localUri) {
        if (localUri == null || localUri.isEmpty()) {
            return null;
        }
        try {
            String path = Uri.parse(localUri).getPath();
            if (path == null) {
                return null;
            }
            int idx = path.lastIndexOf('/');
            String name = idx >= 0 ? path.substring(idx + 1) : path;
            return name.isEmpty() ? null : Uri.decode(name);
        } catch (Exception e) {
            return null;
        }
    }

    /** 下载目录里这个文件名是否已经被占用（自己下过的才算） */
    public static File publicDownloadFile(String name) {
        try {
            File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            return new File(dir, name);
        } catch (Exception e) {
            return null;
        }
    }
}
