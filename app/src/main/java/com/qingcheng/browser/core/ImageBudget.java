package com.qingcheng.browser.core;

/**
 * 图片交给 WebView 解码前的尺寸预算（v1.2.0 引入，v1.3.0 从 FileOpener 拆出，纯 Java 可测）。
 */
public final class ImageBudget {

    /** 图片直接交给 WebView 解码时的像素上限；超过先在后台缩到安全尺寸 */
    public static final long MAX_PIXELS = 40_000_000L;
    /** 图片单边最大像素 */
    public static final int MAX_SIDE = 12000;
    /** inSampleSize 的上限（2 的幂，最大 64） */
    public static final int MAX_SAMPLE = 64;

    private ImageBudget() {
    }

    /** 图片是否在安全范围内（无需缩放） */
    public static boolean withinBudget(int w, int h) {
        if (w <= 0 || h <= 0) {
            return true;
        }
        return (long) w * h <= MAX_PIXELS && Math.max(w, h) <= MAX_SIDE;
    }

    /**
     * 计算 BitmapFactory.Options.inSampleSize（只能取 2 的幂）：
     * 先粗略缩到上限的一半以内，剩下的比例由 createScaledBitmap 精调。
     */
    public static int sampleSize(int w, int h) {
        if (w <= 0 || h <= 0) {
            return 1;
        }
        int sample = 1;
        while (sample < MAX_SAMPLE
                && ((long) (w / sample) * (h / sample) > MAX_PIXELS / 2
                || Math.max(w / sample, h / sample) > MAX_SIDE / 2)) {
            sample *= 2;
        }
        return sample;
    }

    /**
     * 解码后再精调的缩放比例（1.0 表示不缩）。
     * 同时满足：总像素 ≤ MAX_PIXELS、单边 ≤ MAX_SIDE。
     */
    public static double scaleRatio(int w, int h) {
        if (w <= 0 || h <= 0) {
            return 1.0;
        }
        double ratio = 1.0;
        if ((long) w * h > MAX_PIXELS) {
            ratio = Math.min(ratio, Math.sqrt((double) MAX_PIXELS / ((double) w * h)));
        }
        if (Math.max(w, h) > MAX_SIDE) {
            ratio = Math.min(ratio, (double) MAX_SIDE / Math.max(w, h));
        }
        return ratio;
    }
}