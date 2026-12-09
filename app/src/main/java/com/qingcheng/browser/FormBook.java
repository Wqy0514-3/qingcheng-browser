package com.qingcheng.browser;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONObject;

/**
 * 按网站保存的登录信息（v1.0.33 新增）。
 *
 * 为什么需要它：安卓的 WebView 本身没有像 Chrome 那样的密码保险箱，
 * 网页登录一次，下次还得从头敲账号密码 —— 电脑版页面（1600 宽排版）
 * 输入框又小，手机上敲一遍很费劲。这里自己存一份，按「网站主机名」区分，
 * 下次同一网站打开登录页时自动填回账号、密码、手机号。
 *
 * 存哪：单独的 SharedPreferences 文件（不跟浏览记录混在一起），
 * 密码做一层简单的异或 + Base64，避免手机备份/导出时直接以明文出现。
 * 注意这是「防手滑被看到」级别，不是加密保险箱 —— 设备本身就由用户掌握。
 */
public final class FormBook {

    private static final String FILE = "qc_forms";
    private static final String K_PREFIX = "h:";
    // 存储混淆用的固定字节：只求备份文件里不出现明文密码
    private static final int MASK = 0x5B;

    private FormBook() {
    }

    /** 一个网站存下来的一套信息；没有的字段就是空串 */
    public static final class Entry {
        public final String user;
        public final String pass;
        public final String phone;

        Entry(String user, String pass, String phone) {
            this.user = user == null ? "" : user;
            this.pass = pass == null ? "" : pass;
            this.phone = phone == null ? "" : phone;
        }

        public boolean isEmpty() {
            return user.isEmpty() && pass.isEmpty() && phone.isEmpty();
        }

        /** 给网页脚本用的 JSON（脚本那边直接 JSON.parse） */
        public String toJson() {
            try {
                JSONObject o = new JSONObject();
                o.put("user", user);
                o.put("pass", pass);
                o.put("phone", phone);
                return o.toString();
            } catch (Throwable t) {
                return "{}";
            }
        }
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** 网址转主机名：同一个网站的不同页面共用一套登录信息 */
    public static String hostOf(String url) {
        if (url == null) {
            return "";
        }
        try {
            android.net.Uri u = android.net.Uri.parse(url);
            String h = u.getHost();
            return h == null ? "" : h.toLowerCase();
        } catch (Throwable t) {
            return "";
        }
    }

    public static Entry get(Context c, String host) {
        if (host == null || host.isEmpty()) {
            return new Entry("", "", "");
        }
        try {
            String raw = sp(c).getString(K_PREFIX + host, "");
            if (raw == null || raw.isEmpty()) {
                return new Entry("", "", "");
            }
            JSONObject o = new JSONObject(raw);
            return new Entry(o.optString("u", ""),
                    decode(o.optString("p", "")),
                    o.optString("t", ""));
        } catch (Throwable t) {
            return new Entry("", "", "");
        }
    }

    public static boolean has(Context c, String host) {
        return !get(c, host).isEmpty();
    }

    /**
     * 保存一套信息。传空串表示「这一项不动」，避免只改密码时把账号清掉。
     */
    public static void save(Context c, String host, String user, String pass, String phone) {
        if (host == null || host.isEmpty()) {
            return;
        }
        Entry old = get(c, host);
        String u = user == null || user.isEmpty() ? old.user : user;
        String p = pass == null || pass.isEmpty() ? old.pass : pass;
        String t = phone == null || phone.isEmpty() ? old.phone : phone;
        try {
            JSONObject o = new JSONObject();
            o.put("u", u);
            o.put("p", encode(p));
            o.put("t", t);
            sp(c).edit().putString(K_PREFIX + host, o.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    public static void clear(Context c, String host) {
        if (host == null || host.isEmpty()) {
            return;
        }
        sp(c).edit().remove(K_PREFIX + host).apply();
    }

    // ------------------------------------------------------------
    //  存储混淆：内容换了位，备份文件里翻不到明文
    // ------------------------------------------------------------

    private static String encode(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        try {
            byte[] b = s.getBytes("UTF-8");
            for (int i = 0; i < b.length; i++) {
                b[i] = (byte) (b[i] ^ MASK);
            }
            return Base64.encodeToString(b, Base64.NO_WRAP);
        } catch (Throwable t) {
            return "";
        }
    }

    private static String decode(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        try {
            byte[] b = Base64.decode(s, Base64.NO_WRAP);
            for (int i = 0; i < b.length; i++) {
                b[i] = (byte) (b[i] ^ MASK);
            }
            return new String(b, "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }
}
