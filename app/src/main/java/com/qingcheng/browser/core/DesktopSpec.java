package com.qingcheng.browser.core;

/**
 * 电脑模式（桌面版浏览）的全部「身份参数」——纯 Java 数据源（v1.3.0 阶段 3）。
 *
 * 以前这些数值散落在 4 个类里各自硬编码一份：BrowserActivity.DESKTOP_UA、
 * FileActivity.DESKTOP_UA、DesktopFingerprint 的 SW=1600/SH=900/Chrome 120、
 * DesktopHtml 的 Sec-CH-UA-* 请求头、DesktopFit 的 LAYOUT_WIDTH=1600。
 * 改一处漏一处就会出现「UA 是 120、Client Hints 还是别的版本」「JS 里屏幕 1600、视口却是别的宽度」。
 * 现在统一由 DesktopSpec 提供，DesktopProfile（Android 侧）再负责套到 WebSettings 上。
 *
 * 注意：修改这里的 viewport 宽度会改变电脑模式所有页面的排版宽度；
 * 修改 Chrome 版本必须同步改 UA / Client Hints / JS userAgentData，一处改全处生效。
 */
public final class DesktopSpec {

    /** 电脑版页面布局宽度（普通电脑浏览器窗口的逻辑宽度，必须大于 1080/1024/992/768 等移动断点） */
    public static final int VIEWPORT_WIDTH = 1600;
    /** 模拟的桌面屏幕尺寸（window.screen.* / outerWidth 等） */
    public static final int SCREEN_WIDTH = VIEWPORT_WIDTH;
    public static final int SCREEN_HEIGHT = 900;

    /** 伪装的桌面 Chrome 主版本 / 完整版本 */
    public static final String CHROME_MAJOR = "120";
    public static final String CHROME_FULL = "120.0.0.0";
    /** Not_A Brand 的版本号（Chromium 的 GREASE 品牌，与真实 Chrome 120 一致） */
    public static final String GREASE_MAJOR = "24";
    public static final String GREASE_FULL = "24.0.0.0";

    public static final String PLATFORM = "Windows";
    public static final String PLATFORM_VERSION = "15.0.0";
    public static final String ARCH = "x86";
    public static final String BITNESS = "64";
    public static final String MODEL = "";

    /** 品牌三元组：{brand, majorVersion, fullVersion} */
    public static final String[][] BRANDS = {
            {"Chromium", CHROME_MAJOR, CHROME_FULL},
            {"Google Chrome", CHROME_MAJOR, CHROME_FULL},
            {"Not_A Brand", GREASE_MAJOR, GREASE_FULL}
    };

    private DesktopSpec() {
    }

    /** 电脑模式 User-Agent */
    public static String userAgent() {
        return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/" + CHROME_FULL + " Safari/537.36";
    }

    /** meta viewport 的 content 值 */
    public static String viewportContent() {
        return "width=" + VIEWPORT_WIDTH + ", user-scalable=yes";
    }

    /** 注入到 HTML &lt;head&gt; 的完整 meta viewport 标签 */
    public static String viewportMeta() {
        return "<meta name=\"viewport\" content=\"" + viewportContent() + "\">";
    }

    /**
     * 电脑模式初始缩放百分比：可用 CSS 宽度 / 布局宽度。
     * 下限 25%（Chromium 缩放下限），上限 100%（屏幕比布局宽度还宽）。
     */
    public static int scalePercentForCssWidth(float cssWidth) {
        if (cssWidth <= 0f) {
            return 0;
        }
        int pct = Math.round(cssWidth / VIEWPORT_WIDTH * 100f);
        return Math.max(25, Math.min(100, pct));
    }

    /** Sec-CH-UA 请求头的值 */
    public static String secChUa() {
        return "\"Chromium\";v=\"" + CHROME_MAJOR + "\", \"Google Chrome\";v=\""
                + CHROME_MAJOR + "\", \"Not_A Brand\";v=\"" + GREASE_MAJOR + "\"";
    }

    /** Sec-CH-UA-Full-Version-List 请求头的值 */
    public static String secChUaFullVersionList() {
        return "\"Chromium\";v=\"" + CHROME_FULL + "\", \"Google Chrome\";v=\""
                + CHROME_FULL + "\", \"Not_A Brand\";v=\"" + GREASE_FULL + "\"";
    }

    /**
     * 需要覆盖的 Sec-CH-UA-* 请求头：{名称, 值}，按顺序设置即可。
     * 内核默认会发 Sec-CH-UA-Mobile: ?1，很多网站据此直接下发手机版页面。
     */
    public static String[][] clientHintHeaders() {
        return new String[][]{
                {"Sec-CH-UA-Mobile", "?0"},
                {"Sec-CH-UA-Platform", quote(PLATFORM)},
                {"Sec-CH-UA-Platform-Version", quote(PLATFORM_VERSION)},
                {"Sec-CH-UA-Arch", quote(ARCH)},
                {"Sec-CH-UA-Bitness", quote(BITNESS)},
                {"Sec-CH-UA-Model", "\"\""},
                {"Sec-CH-UA", secChUa()},
                {"Sec-CH-UA-Full-Version", quote(CHROME_FULL)},
                {"Sec-CH-UA-Full-Version-List", secChUaFullVersionList()},
                {"Sec-CH-UA-WoW64", "?0"}
        };
    }

    private static String quote(String v) {
        return "\"" + v + "\"";
    }

    /** 生成 userAgentData.brands / fullVersionList 的 JS 数组字面量（纯 ASCII，无需转义） */
    public static String brandsJs(boolean full) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < BRANDS.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            String[] row = BRANDS[i];
            sb.append("{brand:'").append(row[0]).append("',version:'")
                    .append(full ? row[2] : row[1]).append("'}");
        }
        return sb.append(']').toString();
    }

    /** 给诊断页用的一行配置摘要 */
    public static String summary() {
        return "视口宽度 " + VIEWPORT_WIDTH + "px · Chrome " + CHROME_FULL
                + " · " + PLATFORM + " " + PLATFORM_VERSION + " " + ARCH + "/" + BITNESS
                + " · 模拟屏幕 " + SCREEN_WIDTH + "×" + SCREEN_HEIGHT;
    }
}