package com.qingcheng.browser;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;

/**
 * 内置搜索引擎。
 *
 * 每个引擎 = 一个显示名称 + 一段搜索网址模板，
 * 模板里的 %s 代表"用户输入的关键词"，
 * 搜索时把关键词替换进去就得到真正的搜索地址。
 *
 * 说明：这三个内置引擎只是"初始素材"。
 * 它们会和用户自己添加的搜索引擎放在同一个列表里，
 * 列表第一个是"当前正在用的"，其余都是"备选引擎"。
 */
public enum Engine {

    // 百度：国内访问最快
    BAIDU("baidu", "百度", "https://m.baidu.com/s?wd=%s"),
    // 必应：国内可以直接访问的微软搜索
    BING("bing", "必应", "https://cn.bing.com/search?q=%s"),
    // 谷歌：需要能访问谷歌的网络环境
    GOOGLE("google", "Google", "https://www.google.com/search?q=%s");

    // 存到本地用的英文标识（老版本数据迁移时用得上）
    public final String key;
    // 界面上显示的名字
    public final String label;
    // 搜索网址模板，其中 %s 是关键词的位置
    public final String template;

    Engine(String key, String label, String template) {
        this.key = key;
        this.label = label;
        this.template = template;
    }

    /**
     * 把用户输入的关键词拼成完整的搜索网址。
     * 关键词要先做 URL 编码（把中文、空格、& 等特殊字符转成安全形式），
     * 否则拼出来的网址会被浏览器截断。
     */
    public String buildUrl(String keyword) {
        try {
            return template.replace("%s", URLEncoder.encode(keyword, "UTF-8"));
        } catch (UnsupportedEncodingException e) {
            // UTF-8 是 Java 必备编码，理论上不会走到这里，兜底直接拼接
            return template.replace("%s", keyword);
        }
    }

    /**
     * 根据本地存的英文标识找回对应的搜索引擎，
     * 找不到就默认用百度。
     */
    public static Engine fromKey(String key) {
        for (Engine e : values()) {
            if (e.key.equals(key)) {
                return e;
            }
        }
        return BAIDU;
    }
}
