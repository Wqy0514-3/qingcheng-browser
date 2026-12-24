package com.qingcheng.browser.core;

/**
 * PDF 逐页渲染的像素预算（v1.2.0 引入，v1.3.0 从 FileOpener 拆出，纯 Java 可测）。
 *
 * 防止超大页面 / 超多页 PDF 把内存和缓存目录撑爆：
 *   - 最多渲染 MAX_PAGES 页；
 *   - 单页像素（宽×高）不超过 MAX_PAGE_PIXELS，超了按比例等比降采样；
 *   - 全部页面累计像素不超过 MAX_TOTAL_PIXELS，用完就停。
 */
public final class PdfBudget {

    /** PDF 最多渲染的页数 */
    public static final int MAX_PAGES = 200;
    /** PDF 单页渲染像素上限（宽×高） */
    public static final long MAX_PAGE_PIXELS = 8_000_000L;
    /** PDF 全部页面渲染像素预算 */
    public static final long MAX_TOTAL_PIXELS = 48_000_000L;
    /** 默认清晰度倍数（PDF 点 → 像素） */
    public static final int DEFAULT_SCALE = 2;

    private PdfBudget() {
    }

    /** 实际要渲染的页数 = min(总页数, 上限)；总页数非法时按 0 处理 */
    public static int pagesToRender(int pageCount) {
        if (pageCount <= 0) {
            return 0;
        }
        return Math.min(pageCount, MAX_PAGES);
    }

    /**
     * 计算单页实际渲染像素（宽高各取整到至少 1）。
     * 单页像素超过 MAX_PAGE_PIXELS 时，按面积等比缩小（保持宽高比）。
     *
     * @return long[]{width, height}
     */
    public static long[] fitPagePixels(int pointsW, int pointsH, int scale) {
        long baseW = Math.max(1, (long) pointsW * scale);
        long baseH = Math.max(1, (long) pointsH * scale);
        long pixels = baseW * baseH;
        if (pixels > MAX_PAGE_PIXELS) {
            double ratio = (double) MAX_PAGE_PIXELS / (double) pixels;
            double f = Math.sqrt(ratio);
            baseW = Math.max(1, (long) (baseW * f));
            baseH = Math.max(1, (long) (baseH * f));
        }
        return new long[]{baseW, baseH};
    }

    /** 在当前已用像素基础上，还能不能渲染 width×height 的一页 */
    public static boolean fitsBudget(long usedPixels, long width, long height) {
        if (usedPixels < 0 || width <= 0 || height <= 0) {
            return false;
        }
        // 先判断单页本身不超限，避免 usedPixels + width*height 溢出
        if (width > MAX_PAGE_PIXELS / height) {
            return false;
        }
        long page = width * height;
        return usedPixels + page <= MAX_TOTAL_PIXELS;
    }
}