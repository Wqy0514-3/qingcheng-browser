package com.qingcheng.browser;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;

/**
 * 搜索网址生成器。
 *
 * 用户只要填一个网站网址（比如 www.douyin.com、douyin.com），
 * 就能自动补出这个网站的搜索地址，不用自己研究
 * "搜关键词的网址到底长什么样"。
 *
 * 原理：
 *   1. 用户填的如果是完整搜索网址（带 %s 或带 ? 或路径里有 search）→ 原样尊重；
 *   2. 如果只填了域名 → 查内置的网站对照表，找到这个网站该用的搜索方式；
 *   3. 表里没有的网站 → 用最通用的 "/search?q=" 方式。
 */
public class SiteSearch {

    /** 一条对照规则：域名关键字 + 规范域名 + 搜索前缀 */
    private static class Rule {
        final String key;    // 在用户填的域名里找的关键字
        final String host;   // 这个网站真正该用的域名
        final String prefix; // 搜索前缀，关键词直接接在它后面

        Rule(String key, String host, String prefix) {
            this.key = key;
            this.host = host;
            this.prefix = prefix;
        }
    }

    /**
     * 常见网站的搜索方式对照表。
     * 前缀分两种：
     *   - "/search?q=" 这种，关键词接在等号后面（大部分网站）；
     *   - "/search/" 这种，关键词直接接在斜杠后面（抖音就是这样）。
     */
    private static final Rule[] RULES = {
            new Rule("baidu.com", "www.baidu.com", "/s?wd="),
            new Rule("bing.com", "cn.bing.com", "/search?q="),
            new Rule("google.com", "www.google.com", "/search?q="),
            new Rule("zhihu.com", "www.zhihu.com", "/search?q="),
            new Rule("taobao.com", "s.taobao.com", "/search?q="),
            new Rule("tmall.com", "list.tmall.com", "/search?q="),
            new Rule("jd.com", "search.jd.com", "/Search?keyword="),
            new Rule("bilibili.com", "search.bilibili.com", "/all?keyword="),
            new Rule("douyin.com", "www.douyin.com", "/search/"),
            new Rule("kuaishou.com", "www.kuaishou.com", "/search/video?searchKey="),
            new Rule("xiaohongshu.com", "www.xiaohongshu.com", "/search_result?keyword="),
            new Rule("weibo.com", "s.weibo.com", "/weibo?q="),
            new Rule("sogou.com", "www.sogou.com", "/web?query="),
            new Rule("soso.com", "www.soso.com", "/web?query="),
            new Rule("so.com", "www.so.com", "/s?q="),
            new Rule("juejin.cn", "juejin.cn", "/search?query="),
            new Rule("jianshu.com", "www.jianshu.com", "/search?q="),
            new Rule("csdn.net", "so.csdn.net", "/so/search?q="),
            new Rule("github.com", "github.com", "/search?q="),
            new Rule("youtube.com", "www.youtube.com", "/results?search_query="),
    };

    /** 表里找不到时用的通用搜索方式 */
    private static final String DEFAULT_PREFIX = "/search?q=";

    /**
     * 生成最终的搜索网址。
     *
     * @param userInput 用户填的网址（比如 www.douyin.com）
     * @param keyword   要搜索的关键词
     */
    public static String build(String userInput, String keyword) {
        String template = toTemplate(userInput);
        if (template.isEmpty()) {
            return "";
        }
        return template.replace("%s", encode(keyword));
    }

    /**
     * 把用户填的东西变成"搜索网址模板"（里面有 %s）。
     * 列表里显示的、预览里显示的，都是这个模板。
     */
    public static String toTemplate(String userInput) {
        if (userInput == null) {
            return "";
        }
        String input = userInput.trim();
        if (input.isEmpty()) {
            return "";
        }

        // 已经写了 %s 的，直接拿来用（老数据和用户手写的完整网址都走这条）
        if (input.contains("%s")) {
            return withProtocol(input);
        }

        // 先把协议头补上，没有的话一律按 https 处理
        String url = withProtocol(input);

        String host = hostOf(url);
        String path = pathOf(url);

        // 用户自己写了搜索路径（比如 https://www.douyin.com/search/xxx）
        // → 尊重用户的写法，把路径最后那一段换成关键词
        if (url.contains("?") || path.toLowerCase().contains("search")) {
            if (url.contains("?")) {
                // 已经有问号了，用 & 接着加
                return url.endsWith("?") || url.endsWith("&") ? url + "%s" : url + "&%s";
            }
            // 路径型：把最后一段换成关键词
            int slash = url.lastIndexOf('/');
            if (slash < 0) {
                return url + "/%s";
            }
            String last = url.substring(slash + 1);
            if (last.isEmpty()) {
                // 以斜杠结尾，直接接在后面
                return url + "%s";
            }
            if (last.equalsIgnoreCase("search")) {
                // 最后一段就是 search，说明只写了搜索入口
                return url + "/%s";
            }
            // 最后一段是用户写的搜索词位置，换成 %s
            return url.substring(0, slash + 1) + "%s";
        }

        // 只填了域名 → 查表看这个网站该怎么搜
        Rule rule = match(host);
        if (rule != null) {
            return "https://" + rule.host + rule.prefix + "%s";
        }

        // 表里没有 → 用通用方式
        return url + DEFAULT_PREFIX + "%s";
    }

    /**
     * 在对照表里找这个域名。
     * 用"包含"来匹配（用户可能写 www. 或不带 www.），
     * 多个都能匹配上时，取匹配关键字最长的那个（最精确）。
     */
    private static Rule match(String host) {
        if (host == null) {
            return null;
        }
        String lower = host.toLowerCase();
        Rule best = null;
        for (Rule r : RULES) {
            if (lower.contains(r.key)) {
                if (best == null || r.key.length() > best.key.length()) {
                    best = r;
                }
            }
        }
        return best;
    }

    /** 补上协议头 */
    private static String withProtocol(String url) {
        String lower = url.toLowerCase();
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return url;
        }
        return "https://" + url;
    }

    /** 从网址里取出域名部分 */
    private static String hostOf(String url) {
        String rest = stripProtocol(url);
        // 域名到第一个 "/" 或 "?" 为止
        int end = rest.length();
        for (int i = 0; i < rest.length(); i++) {
            char c = rest.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                end = i;
                break;
            }
        }
        String host = rest.substring(0, end);
        // 去掉可能带的端口号（比如 example.com:8080）
        int colon = host.indexOf(':');
        if (colon > 0) {
            host = host.substring(0, colon);
        }
        return host;
    }

    /** 从网址里取出路径部分（不含域名和后面的问号） */
    private static String pathOf(String url) {
        String rest = stripProtocol(url);
        int start = rest.indexOf('/');
        if (start < 0) {
            return "";
        }
        // 路径到第一个 "?" 或 "#" 为止
        int end = rest.length();
        for (int i = start; i < rest.length(); i++) {
            char c = rest.charAt(i);
            if (c == '?' || c == '#') {
                end = i;
                break;
            }
        }
        return rest.substring(start, end);
    }

    /** 去掉网址前面的协议头 */
    private static String stripProtocol(String url) {
        String lower = url.toLowerCase();
        if (lower.startsWith("https://")) {
            return url.substring(8);
        }
        if (lower.startsWith("http://")) {
            return url.substring(7);
        }
        return url;
    }

    /** 把关键词做 URL 编码，中文和空格才不会把网址弄坏 */
    private static String encode(String keyword) {
        try {
            return URLEncoder.encode(keyword == null ? "" : keyword, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return keyword == null ? "" : keyword;
        }
    }
}
