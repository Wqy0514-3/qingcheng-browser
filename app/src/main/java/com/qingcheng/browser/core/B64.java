package com.qingcheng.browser.core;

/**
 * 极简 Base64 编解码（纯 Java，不依赖 android.util.Base64 或 java.util.Base64）。
 *
 * 为什么自己写：
 *   - 项目的纯逻辑类要在桌面 JVM 上直接跑自动化测试（不能引 Android 类）；
 *   - Android 7.0（API 24）没有 java.util.Base64（API 26 才加），不能用 JDK 版本；
 *   - 只需要标准字母表，解码时忽略空白与换行、容忍缺少 '=' 补位（和安卓 Base64.DEFAULT 一致）。
 */
public final class B64 {

    private static final char[] ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
    private static final int[] DECODE = new int[128];

    static {
        for (int i = 0; i < DECODE.length; i++) {
            DECODE[i] = -1;
        }
        for (int i = 0; i < ALPHABET.length; i++) {
            DECODE[ALPHABET[i]] = i;
        }
    }

    private B64() {
    }

    /** 编码成不带换行的标准 Base64 字符串 */
    public static String encode(byte[] data) {
        if (data == null || data.length == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(((data.length + 2) / 3) * 4);
        int i = 0;
        while (i + 2 < data.length) {
            int n = ((data[i] & 0xFF) << 16) | ((data[i + 1] & 0xFF) << 8) | (data[i + 2] & 0xFF);
            sb.append(ALPHABET[(n >> 18) & 63]).append(ALPHABET[(n >> 12) & 63])
                    .append(ALPHABET[(n >> 6) & 63]).append(ALPHABET[n & 63]);
            i += 3;
        }
        int left = data.length - i;
        if (left == 1) {
            int n = (data[i] & 0xFF) << 16;
            sb.append(ALPHABET[(n >> 18) & 63]).append(ALPHABET[(n >> 12) & 63]).append("==");
        } else if (left == 2) {
            int n = ((data[i] & 0xFF) << 16) | ((data[i + 1] & 0xFF) << 8);
            sb.append(ALPHABET[(n >> 18) & 63]).append(ALPHABET[(n >> 12) & 63])
                    .append(ALPHABET[(n >> 6) & 63]).append('=');
        }
        return sb.toString();
    }

    /**
     * 解码 Base64。忽略空白字符；遇到非法字符抛 IllegalArgumentException。
     * 允许末尾缺少 '=' 补位。
     */
    public static byte[] decode(String s) {
        if (s == null) {
            throw new IllegalArgumentException("null base64");
        }
        int len = s.length();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(len * 3 / 4 + 3);
        int buf = 0;
        int bits = 0;
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if (c == '\r' || c == '\n' || c == ' ' || c == '\t') {
                continue;
            }
            if (c == '=') {
                break;
            }
            int v = c < 128 ? DECODE[c] : -1;
            if (v < 0) {
                throw new IllegalArgumentException("bad base64 char");
            }
            buf = (buf << 6) | v;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out.write((buf >> bits) & 0xFF);
            }
        }
        return out.toByteArray();
    }
}