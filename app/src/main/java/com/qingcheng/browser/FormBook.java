package com.qingcheng.browser;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONObject;

import java.util.Map;

/**
 * 按网站保存的登录信息（v1.0.33 新增，v1.1.0 安全整改）。
 *
 * 为什么需要它：安卓的 WebView 本身没有像 Chrome 那样的密码保险箱，
 * 网页登录一次，下次还得从头敲账号密码 —— 电脑版页面（1600 宽排版）
 * 输入框又小，手机上敲一遍很费劲。这里自己存一份，按「网站主机名」区分，
 * 下次同一网站打开登录页时，在用户明确同意后再填回账号、密码、手机号。
 *
 * v1.1.0 存储升级：
 *   - 新数据一律走 SecureStorage（Android Keystore + AES-256-GCM，
 *     每条记录独立随机 IV），SharedPreferences 里只有密文，看不到明文或可逆编码；
 *   - 老版本留下的「异或 + Base64」数据（JSON 对象）在读取时自动迁移：
 *     加密成功并写入后旧值被覆盖；写入失败则保留原值不动，下次再试，绝不丢密码；
 *   - 解密失败（密钥失效 / 数据损坏）不静默清空，而是返回带错误说明的 Entry 让界面提示用户；
 *   - qc_forms 这个存储文件已从系统自动备份里排除（见 res/xml/backup_rules.xml）。
 */
public final class FormBook {

    private static final String FILE = "qc_forms";
    private static final String K_PREFIX = "h:";
    // 仅用于解码老版本数据：固定字节异或（新数据不再使用）
    private static final int LEGACY_MASK = 0x5B;

    private static final Object LOCK = new Object();

    private FormBook() {
    }

    /** 一个网站存下来的一套信息；没有的字段就是空串 */
    public static final class Entry {
        public final String user;
        public final String pass;
        public final String phone;
        /** 非空表示这份数据读不出来（密钥失效 / 数据损坏），内容为给用户看的说明 */
        public final String error;

        Entry(String user, String pass, String phone) {
            this(user, pass, phone, "");
        }

        Entry(String user, String pass, String phone, String error) {
            this.user = user == null ? "" : user;
            this.pass = pass == null ? "" : pass;
            this.phone = phone == null ? "" : phone;
            this.error = error == null ? "" : error;
        }

        public boolean hasError() {
            return !error.isEmpty();
        }

        public boolean isEmpty() {
            return user.isEmpty() && pass.isEmpty() && phone.isEmpty();
        }
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** 网址转主机名：同一个网站的不同页面共用一套登录信息 */
    public static String hostOf(String url) {
        return UrlSafety.hostOf(url);
    }

    /**
     * 读取某个网站保存的登录信息。
     * 老格式数据会在这一步顺手迁移成 AES-GCM 密文；迁移失败保留老数据，仍然正常返回内容。
     * 解密失败返回带 error 的 Entry（不会删除原数据）。
     */
    public static Entry get(Context c, String host) {
        if (host == null || host.isEmpty()) {
            return new Entry("", "", "");
        }
        synchronized (LOCK) {
            String key = K_PREFIX + host;
            String raw;
            try {
                raw = sp(c).getString(key, "");
            } catch (Throwable t) {
                return new Entry("", "", "");
            }
            if (raw == null || raw.isEmpty()) {
                return new Entry("", "", "");
            }

            // 新格式：v2: 开头的 AES-GCM 密文
            if (raw.startsWith(SecureStorage.PREFIX)) {
                try {
                    String json = SecureStorage.decrypt(raw);
                    JSONObject o = new JSONObject(json);
                    return new Entry(o.optString("u", ""), o.optString("p", ""),
                            o.optString("t", ""));
                } catch (SecureStorage.StorageException e) {
                    String msg = e.keyInvalid
                            ? "加密密钥失效或不存在，已保存的账号密码无法解密"
                            : "已保存的账号密码数据已损坏，无法解密";
                    return new Entry("", "", "", msg);
                } catch (Throwable t) {
                    return new Entry("", "", "", "已保存的账号密码数据已损坏，无法解密");
                }
            }

            // 老格式：{"u":"账号","p":"异或+Base64","t":"手机号"}
            try {
                JSONObject o = new JSONObject(raw);
                Entry legacy = new Entry(o.optString("u", ""),
                        legacyDecode(o.optString("p", "")),
                        o.optString("t", ""));
                // 尝试迁移；失败就保持老数据原样，本次照样把内容返回给用户
                tryMigrate(c, key, legacy);
                return legacy;
            } catch (Throwable t) {
                return new Entry("", "", "", "已保存的账号密码数据无法读取");
            }
        }
    }

    /** 这个网站有没有存过登录信息（即使数据损坏也算存过，方便用户手动清除） */
    public static boolean has(Context c, String host) {
        if (host == null || host.isEmpty()) {
            return false;
        }
        try {
            synchronized (LOCK) {
                return sp(c).contains(K_PREFIX + host);
            }
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 保存一套信息。传空串表示「这一项不动」，避免只改密码时把账号清掉。
     *
     * @return 加密并写入成功返回 true；失败返回 false（不会把明文写进去）
     */
    public static boolean save(Context c, String host, String user, String pass, String phone) {
        if (host == null || host.isEmpty()) {
            return false;
        }
        synchronized (LOCK) {
            Entry old = get(c, host);
            String u = user == null || user.isEmpty() ? old.user : user;
            String p = pass == null || pass.isEmpty() ? old.pass : pass;
            String t = phone == null || phone.isEmpty() ? old.phone : phone;
            String stored;
            try {
                stored = SecureStorage.encrypt(payloadJson(u, p, t));
            } catch (Throwable e) {
                // 加密失败：什么都不写，老数据保持原样
                return false;
            }
            try {
                return sp(c).edit().putString(K_PREFIX + host, stored).commit();
            } catch (Throwable e) {
                return false;
            }
        }
    }

    /** 清除某个网站保存的信息（用户主动操作） */
    public static void clear(Context c, String host) {
        if (host == null || host.isEmpty()) {
            return;
        }
        synchronized (LOCK) {
            try {
                sp(c).edit().remove(K_PREFIX + host).commit();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 启动时在后台线程调用一次：把老格式（异或 + Base64）的登录信息批量迁移成 AES-GCM 密文。
     * 迁移成功的那条会被覆盖成新格式；失败的那条保留老值，下次启动或下次读取时再试。
     */
    public static void migrateAsync(Context c) {
        if (c == null) {
            return;
        }
        final Context app = c.getApplicationContext();
        try {
            new Thread(() -> migrateAll(app), "qc-forms-migrate").start();
        } catch (Throwable ignored) {
        }
    }

    /** 批量迁移（同步版，供后台线程 / 测试调用） */
    public static void migrateAll(Context c) {
        if (c == null) {
            return;
        }
        synchronized (LOCK) {
            try {
                Map<String, ?> all = sp(c).getAll();
                if (all == null || all.isEmpty()) {
                    return;
                }
                for (Map.Entry<String, ?> en : all.entrySet()) {
                    String key = en.getKey();
                    Object v = en.getValue();
                    if (key == null || !key.startsWith(K_PREFIX) || !(v instanceof String)) {
                        continue;
                    }
                    String raw = (String) v;
                    if (raw.isEmpty() || raw.startsWith(SecureStorage.PREFIX)) {
                        continue;
                    }
                    try {
                        JSONObject o = new JSONObject(raw);
                        Entry legacy = new Entry(o.optString("u", ""),
                                legacyDecode(o.optString("p", "")),
                                o.optString("t", ""));
                        tryMigrate(c, key, legacy);
                    } catch (Throwable ignored) {
                        // 这一条解析不了：保持原样，不动它
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------------
    //  内部实现
    // ------------------------------------------------------------

    /** 把一份 Entry 重新加密写回同一个 key；成功才覆盖，失败什么都不改 */
    private static void tryMigrate(Context c, String key, Entry e) {
        if (e == null || e.hasError()) {
            return;
        }
        try {
            String encrypted = SecureStorage.encrypt(payloadJson(e.user, e.pass, e.phone));
            // commit 同步写盘：写成功才算迁移完成；失败则老值还留在原处
            sp(c).edit().putString(key, encrypted).commit();
        } catch (Throwable ignored) {
            // 迁移失败：保留原始数据
        }
    }

    private static String payloadJson(String user, String pass, String phone) {
        try {
            JSONObject o = new JSONObject();
            o.put("u", user == null ? "" : user);
            o.put("p", pass == null ? "" : pass);
            o.put("t", phone == null ? "" : phone);
            return o.toString();
        } catch (Throwable t) {
            return "{}";
        }
    }

    // ------------------------------------------------------------
    //  老版本兼容：异或 + Base64（只读，用于迁移）
    // ------------------------------------------------------------

    private static String legacyDecode(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        try {
            byte[] b = Base64.decode(s, Base64.NO_WRAP);
            for (int i = 0; i < b.length; i++) {
                b[i] = (byte) (b[i] ^ LEGACY_MASK);
            }
            return new String(b, "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }
}