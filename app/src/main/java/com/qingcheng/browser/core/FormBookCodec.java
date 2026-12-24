package com.qingcheng.browser.core;

import java.nio.charset.Charset;

/**
 * 按网站保存的登录信息（FormBook）的纯 Java 编解码与迁移判定（v1.3.0 阶段 5 拆出）。
 *
 * 老版本（v1.0.33 ~ v1.1.0 之前）在 SharedPreferences 里存的是：
 *   {"u":"账号","p":"异或+Base64 的密码","t":"手机号"}
 * 新版本（SecureStorage）存的是 "v2:" 开头的 AES-GCM 密文。
 *
 * 这里负责：
 *   - 老格式密码的解码（异或 0x5B + Base64）；
 *   - 新格式明文 JSON 的生成与解析（不依赖 org.json，桌面 JVM 可直接测）；
 *   - 迁移决策：加密成功才允许覆盖老数据，失败必须保留原值（绝不丢密码）。
 */
public final class FormBookCodec {

    /** 新格式前缀（与 SecureStorage.PREFIX 保持一致） */
    public static final String V2_PREFIX = "v2:";
    /** 仅用于解码老版本数据：固定字节异或（新数据不再使用） */
    public static final int LEGACY_MASK = 0x5B;

    /** 迁移决策：跳过（不是老格式 / 本来就是新格式） */
    public static final int DECISION_SKIP = 0;
    /** 迁移决策：用新密文覆盖老数据 */
    public static final int DECISION_REPLACE = 1;
    /** 迁移决策：加密失败 / 结果非法，保留老数据下次再试 */
    public static final int DECISION_KEEP = 2;

    private FormBookCodec() {
    }

    /** 保存/迁移后的三个字段（没有的就是空串） */
    public static final class Fields {
        public final String user;
        public final String pass;
        public final String phone;

        public Fields(String user, String pass, String phone) {
            this.user = user == null ? "" : user;
            this.pass = pass == null ? "" : pass;
            this.phone = phone == null ? "" : phone;
        }
    }

    /** 是不是新格式（AES-GCM 密文） */
    public static boolean isEncrypted(String raw) {
        return raw != null && raw.startsWith(V2_PREFIX);
    }

    /** 是不是需要迁移的老格式（非空且不是 v2: 密文） */
    public static boolean isLegacy(String raw) {
        return raw != null && !raw.isEmpty() && !raw.startsWith(V2_PREFIX);
    }

    /** 解码老版本密码：Base64 → 逐字节异或 0x5B → UTF-8；失败返回空串 */
    public static String legacyDecode(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        try {
            byte[] b = B64.decode(s);
            for (int i = 0; i < b.length; i++) {
                b[i] = (byte) (b[i] ^ LEGACY_MASK);
            }
            return new String(b, Charset.forName("UTF-8"));
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 迁移决策：raw 是老格式且新密文合法（v2: 开头）才覆盖；否则保留或跳过。
     */
    public static int migrationDecision(String raw, String encrypted) {
        if (!isLegacy(raw)) {
            return DECISION_SKIP;
        }
        if (encrypted == null || !encrypted.startsWith(V2_PREFIX)
                || encrypted.length() <= V2_PREFIX.length()) {
            return DECISION_KEEP;
        }
        return DECISION_REPLACE;
    }

    /** 生成新格式明文 JSON：{"u":"…","p":"…","t":"…"} */
    public static String payloadJson(String user, String pass, String phone) {
        return "{\"u\":\"" + escapeJson(user == null ? "" : user)
                + "\",\"p\":\"" + escapeJson(pass == null ? "" : pass)
                + "\",\"t\":\"" + escapeJson(phone == null ? "" : phone) + "\"}";
    }

    /**
     * 解析新格式明文 JSON（只认扁平的字符串字段 u / p / t）。
     * 解析失败或字段缺失时对应字段返回空串，不抛异常。
     */
    public static Fields parsePayload(String json) {
        String u = "";
        String p = "";
        String t = "";
        if (json == null) {
            return new Fields(u, p, t);
        }
        int n = json.length();
        int i = json.indexOf('{');
        if (i < 0) {
            return new Fields(u, p, t);
        }
        i++;
        while (i < n) {
            i = skipWs(json, i);
            if (i >= n) {
                break;
            }
            char c = json.charAt(i);
            if (c == ',' || c == '}') {
                if (c == '}') {
                    break;
                }
                i++;
                continue;
            }
            if (c != '"') {
                break;
            }
            String[] key = new String[1];
            i = readString(json, i, key);
            if (i < 0) {
                break;
            }
            i = skipWs(json, i);
            if (i >= n || json.charAt(i) != ':') {
                break;
            }
            i++;
            i = skipWs(json, i);
            if (i >= n) {
                break;
            }
            if (json.charAt(i) == '"') {
                String[] val = new String[1];
                i = readString(json, i, val);
                if (i < 0) {
                    break;
                }
                String v = val[0] == null ? "" : val[0];
                if ("u".equals(key[0])) {
                    u = v;
                } else if ("p".equals(key[0])) {
                    p = v;
                } else if ("t".equals(key[0])) {
                    t = v;
                }
            } else {
                i = skipValue(json, i);
                if (i < 0) {
                    break;
                }
            }
        }
        return new Fields(u, p, t);
    }

    // ------------------------------------------------------------
    //  内部：极简 JSON 字符串工具
    // ------------------------------------------------------------

    private static String escapeJson(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    private static int skipWs(String s, int i) {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
            i++;
        }
        return i;
    }

    /** 从 s[i]=='"' 开始读一个 JSON 字符串，结果放到 out[0]，返回闭合引号之后的位置；失败返回 -1 */
    private static int readString(String s, int i, String[] out) {
        int n = s.length();
        if (i >= n || s.charAt(i) != '"') {
            return -1;
        }
        i++;
        StringBuilder sb = new StringBuilder();
        while (i < n) {
            char c = s.charAt(i++);
            if (c == '"') {
                out[0] = sb.toString();
                return i;
            }
            if (c != '\\') {
                sb.append(c);
                continue;
            }
            if (i >= n) {
                return -1;
            }
            char e = s.charAt(i++);
            switch (e) {
                case '"':
                    sb.append('"');
                    break;
                case '\\':
                    sb.append('\\');
                    break;
                case '/':
                    sb.append('/');
                    break;
                case 'b':
                    sb.append('\b');
                    break;
                case 'f':
                    sb.append('\f');
                    break;
                case 'n':
                    sb.append('\n');
                    break;
                case 'r':
                    sb.append('\r');
                    break;
                case 't':
                    sb.append('\t');
                    break;
                case 'u':
                    if (i + 4 > n) {
                        return -1;
                    }
                    try {
                        sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                    } catch (Exception ex) {
                        return -1;
                    }
                    i += 4;
                    break;
                default:
                    sb.append(e);
            }
        }
        return -1;
    }

    /** 跳过非字符串值（数字/布尔/null/嵌套对象/数组），返回它之后的位置；失败返回 -1 */
    private static int skipValue(String s, int i) {
        int n = s.length();
        int depth = 0;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '"') {
                i = skipRawString(s, i);
                if (i < 0) {
                    return -1;
                }
                continue;
            }
            if (c == '{' || c == '[') {
                depth++;
            } else if (c == '}' || c == ']') {
                if (depth == 0) {
                    return i;
                }
                depth--;
                if (depth == 0) {
                    return i + 1;
                }
            } else if (c == ',' && depth == 0) {
                return i;
            }
            i++;
        }
        return i;
    }

    private static int skipRawString(String s, int i) {
        int n = s.length();
        i++;
        while (i < n) {
            char c = s.charAt(i++);
            if (c == '\\') {
                i++;
            } else if (c == '"') {
                return i;
            }
        }
        return -1;
    }
}