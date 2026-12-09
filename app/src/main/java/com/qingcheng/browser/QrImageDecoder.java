package com.qingcheng.browser;

import android.graphics.Bitmap;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.Result;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.GlobalHistogramBinarizer;
import com.google.zxing.common.HybridBinarizer;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 从一张图片（相册里的照片、截图）里识别二维码/条形码。
 *
 * 相机扫码是"实时取帧交给 ZXing"，相册里的图则是"解码一次"，
 * 两者的解码器是同一套（ZXing core），区别只在取像素的方式。
 *
 * 照片比相机取景麻烦得多，所以这里多做几件事：
 *   1. 用 TRY_HARDER 模式（宁可慢一点也要认出来）；
 *   2. 两种二值化算法都试（HybridBinarizer 适合清晰图，
 *      GlobalHistogramBinarizer 适合光斑不均的照片）；
 *   3. 四个方向各试一次——手机拍屏幕、拍纸的时候经常是躺着的，
 *      而相册里的图不一定带 EXIF 方向信息。
 */
public final class QrImageDecoder {

    /** 能认出来的码制：和相机扫码保持一致 */
    private static final List<BarcodeFormat> FORMATS = Arrays.asList(
            BarcodeFormat.QR_CODE,
            BarcodeFormat.DATA_MATRIX,
            BarcodeFormat.CODE_128,
            BarcodeFormat.CODE_39,
            BarcodeFormat.EAN_13,
            BarcodeFormat.EAN_8,
            BarcodeFormat.UPC_A,
            BarcodeFormat.UPC_E,
            BarcodeFormat.ITF);

    private QrImageDecoder() {
    }

    /**
     * 识别图片里的码，认不出来返回 null。
     * 注意：这是个纯计算活儿，要放到后台线程调用。
     */
    public static String decode(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()) {
            return null;
        }
        int w = bitmap.getWidth();
        int h = bitmap.getHeight();
        if (w <= 0 || h <= 0) {
            return null;
        }

        int[] pixels = new int[w * h];
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h);

        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        hints.put(DecodeHintType.CHARACTER_SET, "UTF-8");
        hints.put(DecodeHintType.POSSIBLE_FORMATS, FORMATS);

        MultiFormatReader reader = new MultiFormatReader();
        reader.setHints(hints);

        int cw = w;
        int ch = h;
        int[] cur = pixels;
        for (int turn = 0; turn < 4; turn++) {
            String text = tryDecode(reader, cur, cw, ch, true);
            if (text == null) {
                // 换一种二值化再试一次（照片常见的光照不均靠它兜底）
                text = tryDecode(reader, cur, cw, ch, false);
            }
            if (text != null) {
                reader.reset();
                return text;
            }
            // 转 90° 再来
            cur = rotate90(cur, cw, ch);
            int t = cw;
            cw = ch;
            ch = t;
        }
        reader.reset();
        return null;
    }

    /** 用指定的二值化算法解一次 */
    private static String tryDecode(MultiFormatReader reader, int[] pixels,
                                    int w, int h, boolean hybrid) {
        try {
            RGBLuminanceSource source = new RGBLuminanceSource(w, h, pixels);
            BinaryBitmap bmp = new BinaryBitmap(
                    hybrid ? new HybridBinarizer(source) : new GlobalHistogramBinarizer(source));
            Result r = reader.decodeWithState(bmp);
            if (r != null && r.getText() != null && !r.getText().trim().isEmpty()) {
                return r.getText();
            }
        } catch (Exception ignored) {
            // NotFoundException 最常见：这张方向上没找到码，继续试下一个方向
        }
        return null;
    }

    /** 把像素顺时针转 90°（宽高互换） */
    private static int[] rotate90(int[] src, int w, int h) {
        int[] dst = new int[w * h];
        for (int y = 0; y < h; y++) {
            int rowBase = y * w;
            for (int x = 0; x < w; x++) {
                dst[x * h + (h - 1 - y)] = src[rowBase + x];
            }
        }
        return dst;
    }
}
