package com.qingcheng.browser;

import android.webkit.WebSettings;

import androidx.webkit.WebViewFeature;

import com.qingcheng.browser.core.DesktopSpec;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 电脑模式统一配置入口（v1.3.0 阶段 3）。
 *
 * 所有「电脑模式」相关的身份参数（UA、Client Hints、viewport 宽度、模拟屏幕、
 * Chrome 版本、初始缩放换算）都从这里取；具体数值集中在 core.DesktopSpec（纯 Java 可测）。
 * DesktopFit / DesktopFingerprint / DesktopHtml / BrowserActivity / FileActivity 不再各自
 * 硬编码 1600、Chrome 120、Sec-CH-UA 等常量。
 */
public final class DesktopProfile {

    /** 电脑版页面布局宽度 */
    public static final int VIEWPORT_WIDTH = DesktopSpec.VIEWPORT_WIDTH;

    private DesktopProfile() {
    }

    /** 电脑模式 User-Agent（Windows 桌面 Chrome） */
    public static String userAgent() {
        return DesktopSpec.userAgent();
    }

    /** meta viewport 的 content 值 */
    public static String viewportContent() {
        return DesktopSpec.viewportContent();
    }

    /** 注入 HTML 的完整 viewport meta 标签 */
    public static String viewportMeta() {
        return DesktopSpec.viewportMeta();
    }

    /** 按可用 CSS 宽度算初始缩放百分比（0 表示宽度无效） */
    public static int initialScalePercent(float cssWidth) {
        return DesktopSpec.scalePercentForCssWidth(cssWidth);
    }

    /** 给诊断页看的一行配置摘要 */
    public static String summary() {
        return DesktopSpec.summary();
    }

    /** 内核是否支持「文档开始脚本」（WebViewCompat.addDocumentStartJavaScript） */
    public static boolean isDocumentStartScriptSupported() {
        try {
            return WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 把客户端提示头（Sec-CH-UA-*）也伪装成 Windows 桌面 Chrome。
     * 内核不支持 UserAgentMetadata 时静默跳过（UA 伪装本身已经生效）。
     */
    public static void applyUserAgentMetadata(WebSettings s) {
        if (s == null) {
            return;
        }
        try {
            androidx.webkit.UserAgentMetadata.Builder b =
                    new androidx.webkit.UserAgentMetadata.Builder();
            List<androidx.webkit.UserAgentMetadata.BrandVersion> brands = new ArrayList<>();
            for (String[] row : DesktopSpec.BRANDS) {
                brands.add(brand(row[0], row[1], row[2]));
            }
            b.setBrandVersionList(brands);
            b.setPlatform(DesktopSpec.PLATFORM);
            b.setPlatformVersion(DesktopSpec.PLATFORM_VERSION);
            b.setArchitecture(DesktopSpec.ARCH);
            b.setBitness(Integer.parseInt(DesktopSpec.BITNESS));
            b.setModel(DesktopSpec.MODEL);
            b.setMobile(false);
            b.setWow64(false);
            b.setFullVersion(DesktopSpec.CHROME_FULL);
            androidx.webkit.WebSettingsCompat.setUserAgentMetadata(s, b.build());
        } catch (Throwable ignored) {
            // 内核不支持就跳过（UA 伪装本身已经生效）
        }
    }

    private static androidx.webkit.UserAgentMetadata.BrandVersion brand(
            String brand, String major, String full) {
        return new androidx.webkit.UserAgentMetadata.BrandVersion.Builder()
                .setBrand(brand)
                .setMajorVersion(major)
                .setFullVersion(full)
                .build();
    }

    /** 切回手机版时把客户端提示头恢复默认 */
    public static void clearUserAgentMetadata(WebSettings s) {
        if (s == null) {
            return;
        }
        try {
            androidx.webkit.WebSettingsCompat.setUserAgentMetadata(s, null);
        } catch (Throwable ignored) {
            // 恢复不了就算了（只影响这一组请求头）
        }
    }

    /** BrowserActivity 里曾经用到的品牌列表（保留给兼容旧引用） */
    static List<String[]> brandRows() {
        return Arrays.asList(DesktopSpec.BRANDS);
    }
}