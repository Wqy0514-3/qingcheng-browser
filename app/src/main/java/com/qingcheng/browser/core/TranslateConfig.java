package com.qingcheng.browser.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * AI 翻译的纯逻辑部分（v1.4.0 新增，不依赖 Android，可被 QCSelfTest 直接测试）。
 *
 * 负责四件小事：
 *   1. 语言表：用户能选哪些源语言 / 目标语言，以及给 AI 看的英文语言名；
 *   2. 接口地址归一化：用户可能只填 https://api.deepseek.com，也可能填完整的
 *      .../v1/chat/completions，统一整理成真正要请求的 OpenAI 兼容地址；
 *   3. 拼请求体：把「模型名 + 源语言 + 目标语言 + 一批待翻译文字」拼成
 *      /chat/completions 所需的 JSON（不引第三方库，自己转义）；
 *   4. 解析 AI 返回：从 choices[0].message.content 里取出 JSON 字符串数组，
 *      兼容 ```json 代码块、前后废话、单条纯文本等常见情况。
 */
public final class TranslateConfig {

    private TranslateConfig() {
    }

    /** 一种语言：code 存本地设置；label 显示给用户；promptName 给 AI 看 */
    public static final class Language {
        public final String code;
        public final String label;
        public final String promptName;

        Language(String code, String label, String promptName) {
            this.code = code;
            this.label = label;
            this.promptName = promptName;
        }
    }

    /** 全部源语言（第一个是「自动检测」） */
    public static final Language[] SOURCE_LANGUAGES = {
            new Language("auto", "自动检测", "the automatically detected source language"),
            new Language("zh-CN", "简体中文", "Simplified Chinese"),
            new Language("zh-TW", "繁體中文", "Traditional Chinese"),
            new Language("en", "英语", "English"),
            new Language("ja", "日语", "Japanese"),
            new Language("ko", "韩语", "Korean"),
            new Language("fr", "法语", "French"),
            new Language("de", "德语", "German"),
            new Language("es", "西班牙语", "Spanish"),
            new Language("ru", "俄语", "Russian"),
            new Language("pt", "葡萄牙语", "Portuguese"),
            new Language("ar", "阿拉伯语", "Arabic"),
            new Language("th", "泰语", "Thai"),
            new Language("vi", "越南语", "Vietnamese"),
            new Language("it", "意大利语", "Italian"),
            new Language("id", "印尼语", "Indonesian"),
            new Language("tr", "土耳其语", "Turkish"),
            new Language("hi", "印地语", "Hindi"),
    };

    /** 目标语言：不能选「自动检测」 */
    public static final Language[] TARGET_LANGUAGES = buildTargets();

    private static Language[] buildTargets() {
        List<Language> list = new ArrayList<>();
        for (Language l : SOURCE_LANGUAGES) {
            if (!"auto".equals(l.code)) {
                list.add(l);
            }
        }
        return list.toArray(new Language[0]);
    }

    public static final String AUTO = "auto";
    public static final String DEFAULT_SOURCE = "auto";
    /** 默认翻译成简体中文（面向中文用户最常用） */
    public static final String DEFAULT_TARGET = "zh-CN";

    /** 按 code 找语言；找不到时：auto 回退成「自动检测」，其余回退成简体中文 */
    public static Language find(String code) {
        String c = code == null ? "" : code.trim();
        for (Language l : SOURCE_LANGUAGES) {
            if (l.code.equals(c)) {
                return l;
            }
        }
        if (AUTO.equals(c)) {
            return SOURCE_LANGUAGES[0];
        }
        return languageByCode(DEFAULT_TARGET);
    }

    /** 目标语言按 code 找；不允许 auto（传 auto 或找不到都回退成默认目标语言） */
    public static Language target(String code) {
        String c = code == null ? "" : code.trim();
        for (Language l : TARGET_LANGUAGES) {
            if (l.code.equals(c)) {
                return l;
            }
        }
        return languageByCode(DEFAULT_TARGET);
    }

    private static Language languageByCode(String code) {
        for (Language l : SOURCE_LANGUAGES) {
            if (l.code.equals(code)) {
                return l;
            }
        }
        return SOURCE_LANGUAGES[1];   // zh-CN
    }

    /** 把语言 code 换成显示名（找不到返回原串） */
    public static String labelOf(String code) {
        Language l = find(code);
        return l.label;
    }

    public static String[] sourceLabels() {
        String[] out = new String[SOURCE_LANGUAGES.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = SOURCE_LANGUAGES[i].label;
        }
        return out;
    }

    public static String[] targetLabels() {
        String[] out = new String[TARGET_LANGUAGES.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = TARGET_LANGUAGES[i].label;
        }
        return out;
    }

    // ==================== 接口地址 ====================

    /**
     * 把用户填的接口地址整理成真正要 POST 的 chat/completions 地址。
     * 不合法的地址返回空串。
     *
     * 例：
     *   https://api.deepseek.com                 → https://api.deepseek.com/v1/chat/completions
     *   https://api.deepseek.com/v1              → https://api.deepseek.com/v1/chat/completions
     *   https://dashscope.aliyuncs.com/compatible-mode/v1
     *                                            → .../compatible-mode/v1/chat/completions
     *   https://xxx/v1/chat/completions          → 原样
     *   http://192.168.1.5:11434/v1              → http://192.168.1.5:11434/v1/chat/completions
     */
    public static String resolveEndpoint(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        if (s.isEmpty() || s.length() > 500) {
            return "";
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c == '"' || c == '\'' || c == '<' || c == '>' || c == '\\') {
                return "";   // 空白、控制字符、引号、尖括号都不该出现在接口地址里
            }
        }
        if (!s.contains("://")) {
            // 先挡住没写 // 的协议头：javascript:xxx、ftp:xxx、http:xxx 都不是合法接口地址；
            // 而 example.com:8080、localhost:11434 这种「主机:端口」冒号后面是数字，不算协议头
            int colon = s.indexOf(':');
            int slash0 = s.indexOf('/');
            if (colon > 0 && (slash0 < 0 || colon < slash0)) {
                String maybeScheme = s.substring(0, colon);
                if (maybeScheme.matches("[A-Za-z][A-Za-z0-9+.\\-]*")) {
                    char next = colon + 1 < s.length() ? s.charAt(colon + 1) : 0;
                    if (!Character.isDigit(next)) {
                        return "";
                    }
                }
            }
            // 没写协议：本机 / 局域网地址按 http 处理（本地模型多半没证书），其余默认 https
            s = (looksLocal(s) ? "http://" : "https://") + s;
        }
        int p = s.indexOf("://");
        String scheme = s.substring(0, p).toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return "";
        }
        String rest = s.substring(p + 3);
        int slash = rest.indexOf('/');
        String authority = slash < 0 ? rest : rest.substring(0, slash);
        String path = slash < 0 ? "" : rest.substring(slash);
        // 去掉查询串和锚点（接口地址不需要它们）
        int q = path.indexOf('?');
        if (q >= 0) {
            path = path.substring(0, q);
        }
        int h = path.indexOf('#');
        if (h >= 0) {
            path = path.substring(0, h);
        }
        if (authority.isEmpty() || authority.startsWith(":") || authority.endsWith(":")) {
            return "";
        }
        // 去掉路径末尾多余的斜杠
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        String lowerPath = path.toLowerCase(Locale.ROOT);
        String base = scheme + "://" + authority + path;
        if (lowerPath.endsWith("/chat/completions")) {
            return base;
        }
        if (path.isEmpty()) {
            return base + "/v1/chat/completions";
        }
        // 形如 /v1、/v4、/v1beta 这类版本段结尾：直接补 /chat/completions；
        // 其它路径（如 .../compatible-mode/v1、.../v1beta/openai）也按 OpenAI 兼容约定补同样的路径
        return base + "/chat/completions";
    }

    private static boolean looksLocal(String s) {
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.startsWith("localhost") || lower.startsWith("127.")
                || lower.startsWith("10.") || lower.startsWith("192.168.")
                || lower.startsWith("[::1]")) {
            return true;
        }
        if (lower.startsWith("172.")) {
            // 172.16.0.0 ~ 172.31.255.255 是局域网段
            int dot = lower.indexOf('.');
            int second = lower.indexOf('.', dot + 1);
            if (dot > 0 && second > dot + 1) {
                try {
                    int n = Integer.parseInt(lower.substring(dot + 1, second));
                    return n >= 16 && n <= 31;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return false;
    }

    // ==================== 拼请求 ====================

    /** 给 AI 的系统提示词 */
    public static String buildSystemPrompt(String sourceCode, String targetCode) {
        Language src = find(sourceCode);
        Language dst = target(targetCode);
        return "You are a professional translation engine. Translate each string in the JSON array sent "
                + "by the user from " + src.promptName + " to " + dst.promptName + ". "
                + "Rules: 1) Output ONLY a JSON array of strings with exactly the same length and order "
                + "as the input. 2) Do not add explanations, numbering, or markdown code fences. "
                + "3) Preserve line breaks, URLs, numbers, placeholders and proper nouns. "
                + "4) Each output string must contain only the translation.";
    }

    /**
     * 拼 /chat/completions 的请求体。
     * texts 里的每一段会作为 JSON 数组的一个元素发给模型，模型也按同样顺序返回数组。
     */
    public static String buildRequestBody(String model, String sourceCode, String targetCode,
                                          List<String> texts) {
        StringBuilder arr = new StringBuilder();
        arr.append('[');
        if (texts != null) {
            for (int i = 0; i < texts.size(); i++) {
                if (i > 0) {
                    arr.append(',');
                }
                arr.append(jsonQuote(texts.get(i) == null ? "" : texts.get(i)));
            }
        }
        arr.append(']');
        String sys = buildSystemPrompt(sourceCode, targetCode);
        return "{\"model\":" + jsonQuote(model == null ? "" : model.trim())
                + ",\"temperature\":0.2,\"stream\":false,\"messages\":["
                + "{\"role\":\"system\",\"content\":" + jsonQuote(sys) + "},"
                + "{\"role\":\"user\",\"content\":" + jsonQuote(arr.toString()) + "}]}";
    }

    /** 把任意字符串转成合法的 JSON 字符串字面量（含双引号） */
    public static String jsonQuote(String s) {
        if (s == null) {
            return "\"\"";
        }
        StringBuilder sb = new StringBuilder(s.length() + 16);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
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
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    // ==================== 解析返回 ====================

    /**
     * 从 AI 回复的正文（choices[0].message.content）里解析出译文数组。
     * 解析失败返回 null（调用方据此提示用户换个模型 / 稍后重试）。
     *
     * 兼容：
     *   - 纯 JSON 数组：["译文1","译文2"]
     *   - 带 ```json 代码块 / 前后有解释文字：截取第一个 [ 到最后一个 ]
     *   - 译文里包含 [ ] { } 引号换行等：按完整 JSON 字符串规则解析
     *   - 只有一段且模型直接回了纯文本：去掉代码块与首尾引号后当作译文
     *   - 多段但模型按行输出："1. 译文" 这样的编号行也会尝试按行拆分
     */
    public static List<String> parseTranslations(String content, int expected) {
        if (content == null || expected <= 0) {
            return null;
        }
        String s = content.trim();
        if (s.isEmpty()) {
            return null;
        }
        s = stripFences(s);

        // 1) 尝试解析 JSON 字符串数组
        int start = s.indexOf('[');
        int end = s.lastIndexOf(']');
        if (start >= 0 && end > start) {
            List<String> arr = parseStringArray(s.substring(start, end + 1));
            if (arr != null) {
                // 是合法 JSON 数组：条数不够就是模型没按数量返回，别把 [] 之类当成译文
                if (arr.size() >= expected) {
                    return new ArrayList<>(arr.subList(0, expected));
                }
                return null;
            }
        }

        // 2) 只有一段：整个回复就是译文（去掉首尾引号）
        if (expected == 1) {
            String one = s;
            if (one.length() >= 2 && one.startsWith("\"") && one.endsWith("\"")) {
                List<String> q = parseStringArray("[" + one + "]");
                if (q != null && q.size() == 1) {
                    one = q.get(0);
                }
            }
            one = one.trim();
            return one.isEmpty() ? null : singleton(one);
        }

        // 3) 多段：按行拆（模型没按 JSON 输出时的兜底）
        List<String> lines = new ArrayList<>();
        for (String line : s.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty()) {
                continue;
            }
            t = stripLinePrefix(t);
            if (!t.isEmpty()) {
                lines.add(t);
            }
        }
        if (lines.size() == expected) {
            return lines;
        }
        return null;
    }

    private static List<String> singleton(String v) {
        List<String> out = new ArrayList<>();
        out.add(v);
        return out;
    }

    /** 去掉 ``` 或 ```json 这样的代码块围栏 */
    private static String stripFences(String s) {
        String t = s.trim();
        if (!t.startsWith("```")) {
            return t;
        }
        int firstNl = t.indexOf('\n');
        if (firstNl < 0) {
            return t;
        }
        t = t.substring(firstNl + 1).trim();
        if (t.endsWith("```")) {
            t = t.substring(0, t.length() - 3).trim();
        }
        return t;
    }

    /** 去掉行首的编号 / 列表符号："1. "、"2) "、"3、"、"- " 等 */
    private static String stripLinePrefix(String t) {
        String s = t;
        int i = 0;
        while (i < s.length() && Character.isDigit(s.charAt(i))) {
            i++;
        }
        if (i > 0 && i < s.length()) {
            char c = s.charAt(i);
            if (c == '.' || c == ')' || c == '、' || c == ':' || c == '：') {
                s = s.substring(i + 1).trim();
            }
        }
        if ((s.startsWith("- ") || s.startsWith("* ") || s.startsWith("• ")) && s.length() > 2) {
            s = s.substring(2).trim();
        }
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            List<String> q = parseStringArray("[" + s + "]");
            if (q != null && q.size() == 1) {
                s = q.get(0);
            }
        }
        return s;
    }

    /**
     * 解析一个「只含字符串元素」的 JSON 数组。
     * 只支持标准 JSON 字符串转义（双引号、反斜杠、斜杠、退格、换页、换行、回车、制表符和四位的 Unicode 转义）；
     * 遇到非字符串元素、非法转义、缺引号等情况返回 null。
     */
    static List<String> parseStringArray(String json) {
        if (json == null) {
            return null;
        }
        final int n = json.length();
        int i = skipWs(json, 0);
        if (i >= n || json.charAt(i) != '[') {
            return null;
        }
        i = skipWs(json, i + 1);
        List<String> out = new ArrayList<>();
        if (i < n && json.charAt(i) == ']') {
            return out;
        }
        while (i < n) {
            if (json.charAt(i) != '"') {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            i++;
            boolean closed = false;
            while (i < n) {
                char c = json.charAt(i++);
                if (c == '"') {
                    closed = true;
                    break;
                }
                if (c == '\\') {
                    if (i >= n) {
                        return null;
                    }
                    char e = json.charAt(i++);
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
                                return null;
                            }
                            try {
                                int code = Integer.parseInt(json.substring(i, i + 4), 16);
                                sb.append((char) code);
                            } catch (NumberFormatException ex) {
                                return null;
                            }
                            i += 4;
                            break;
                        default:
                            return null;
                    }
                } else if (c < 0x20) {
                    return null;   // 字符串里不能有未转义的控制字符
                } else {
                    sb.append(c);
                }
            }
            if (!closed) {
                return null;
            }
            out.add(sb.toString());
            i = skipWs(json, i);
            if (i >= n) {
                return null;
            }
            char c = json.charAt(i);
            if (c == ',') {
                i = skipWs(json, i + 1);
                if (i < n && json.charAt(i) == ']') {
                    // 容忍尾随逗号
                    return out;
                }
                continue;
            }
            if (c == ']') {
                return out;
            }
            return null;
        }
        return null;
    }

    private static int skipWs(String s, int i) {
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                i++;
            } else {
                break;
            }
        }
        return i;
    }
}
