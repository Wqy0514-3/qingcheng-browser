package com.qingcheng.browser;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

import com.google.zxing.BarcodeFormat;
import com.journeyapps.barcodescanner.BarcodeCallback;
import com.journeyapps.barcodescanner.BarcodeResult;
import com.journeyapps.barcodescanner.DecoratedBarcodeView;
import com.journeyapps.barcodescanner.DefaultDecoderFactory;

import java.io.InputStream;
import java.util.Arrays;
import java.util.List;

/**
 * 扫一扫页面。
 *
 * 用 ZXing 的 DecoratedBarcodeView 自己做，而不是用库自带的 CaptureActivity，
 * 原因是自带的那个页面只有取景框，没法加东西。这里在它上面加了：
 *   - 相册：从相册选一张图识别（截图、别人发来的二维码图片都能用）
 *   - 补光灯：晚上、地下车库、屏幕太暗时打开闪光灯
 *
 * 扫到什么就原样带回首页，由首页决定是打开网址、连 WiFi 还是复制。
 */
public class QrScanActivity extends AppCompatActivity {

    /** 扫到的原始内容，回传给首页 */
    public static final String EXTRA_RESULT = "qr_scan_result";

    private DecoratedBarcodeView barcodeView;
    private TextView tvTorch;
    private ImageView ivTorch;

    /** 补光灯现在是不是开着 */
    private boolean torchOn;
    /** 已经出结果了就不再重复处理（相机是连续取帧的） */
    private boolean handled;

    /** 选相册图片：用系统文件选择器，不需要读相册权限 */
    private final ActivityResultLauncher<String> pickLauncher =
            registerForActivityResult(new ActivityResultContracts.GetContent(), this::onImagePicked);

    /** 相机回调：认出来就带着内容关掉本页 */
    private final BarcodeCallback callback = new BarcodeCallback() {
        @Override
        public void barcodeResult(BarcodeResult result) {
            if (result == null) {
                return;
            }
            deliver(result.getText());
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_qr_scan);

        // 扫码时别让屏幕自己黑掉
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        barcodeView = findViewById(R.id.barcode_view);
        tvTorch = findViewById(R.id.tv_scan_torch);
        ivTorch = findViewById(R.id.iv_scan_torch);

        // 支持的码制和以前的扫码保持一致
        List<BarcodeFormat> formats = Arrays.asList(
                BarcodeFormat.QR_CODE,
                BarcodeFormat.DATA_MATRIX,
                BarcodeFormat.CODE_128,
                BarcodeFormat.CODE_39,
                BarcodeFormat.EAN_13,
                BarcodeFormat.EAN_8,
                BarcodeFormat.UPC_A,
                BarcodeFormat.UPC_E,
                BarcodeFormat.ITF);
        barcodeView.setDecoderFactory(new DefaultDecoderFactory(formats));
        // 库自带的状态提示是英文的，这里清掉，用我们自己的中文提示
        barcodeView.setStatusText("");

        findViewById(R.id.btn_scan_close).setOnClickListener(v -> finish());
        findViewById(R.id.btn_scan_gallery).setOnClickListener(v -> openGallery());
        findViewById(R.id.btn_scan_torch).setOnClickListener(v -> toggleTorch());

        // 没有闪光灯就直接把按钮置灰，别让用户点了没反应
        if (!getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH)) {
            tvTorch.setText("无补光灯");
            ivTorch.setAlpha(0.4f);
            findViewById(R.id.btn_scan_torch).setEnabled(false);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        barcodeView.resume();
        // 停顿一下再开始连续识别：刚回到前台时相机还没出图，
        // 立刻开识别只会白跑几帧
        barcodeView.postDelayed(() -> {
            if (!isFinishing() && !handled) {
                barcodeView.decodeContinuous(callback);
            }
        }, 200);
    }

    @Override
    protected void onPause() {
        super.onPause();
        // 必须停：不停的话相机一直占着，别的 App 打不开摄像头，也费电
        barcodeView.pause();
        // 页面切到后台就把补光灯关掉，别让手电筒一直亮着
        if (torchOn) {
            try {
                barcodeView.setTorchOff();
            } catch (Throwable ignored) {
            }
            torchOn = false;
        }
    }

    // ---------------- 补光灯 ----------------

    private void toggleTorch() {
        try {
            if (torchOn) {
                barcodeView.setTorchOff();
                torchOn = false;
            } else {
                barcodeView.setTorchOn();
                torchOn = true;
            }
        } catch (Throwable t) {
            // 个别机型相机服务不给开灯，别崩
            torchOn = false;
            Toast.makeText(this, "这台手机的相机不支持补光灯", Toast.LENGTH_SHORT).show();
        }
        tvTorch.setText(torchOn ? "关闭补光" : "补光灯");
        ivTorch.setAlpha(torchOn ? 1f : 0.85f);
    }

    // ---------------- 相册识别 ----------------

    private void openGallery() {
        try {
            pickLauncher.launch("image/*");
        } catch (Exception e) {
            Toast.makeText(this, "打不开相册", Toast.LENGTH_SHORT).show();
        }
    }

    /** 选完图片：缩小到合适尺寸后交给 ZXing 解码（在后台线程做） */
    private void onImagePicked(Uri uri) {
        if (uri == null) {
            return;   // 用户取消了
        }
        Toast.makeText(this, "正在识别图片…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String text = null;
            try {
                Bitmap bmp = loadScaled(uri, 1200);
                if (bmp != null) {
                    text = QrImageDecoder.decode(bmp);
                }
            } catch (Throwable ignored) {
                // 图片读不出来（格式怪、文件被删）就按"没识别到"处理
            }
            final String result = text;
            runOnUiThread(() -> {
                if (isFinishing() || handled) {
                    return;
                }
                if (result == null || result.trim().isEmpty()) {
                    Toast.makeText(QrScanActivity.this,
                            "这张图片里没有识别到二维码，换一张试试", Toast.LENGTH_SHORT).show();
                } else {
                    deliver(result);
                }
            });
        }, "qc-qr-image").start();
    }

    /**
     * 把相册图片读成位图，并按需缩小。
     *
     * 手机拍的照片动辄 4000×3000，直接解码要几十兆内存，
     * 低端机很容易 OOM；而且二维码识别根本用不到原图分辨率，
     * 缩到 1200 像素以内既快又准。
     */
    private Bitmap loadScaled(Uri uri, int maxSide) throws Exception {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) {
                return null;
            }
            BitmapFactory.decodeStream(in, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }

        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;

        Bitmap bmp;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) {
                return null;
            }
            bmp = BitmapFactory.decodeStream(in, null, opts);
        }
        if (bmp == null) {
            return null;
        }
        // 采样后还可能偏大，再等比缩一次
        int side = Math.max(bmp.getWidth(), bmp.getHeight());
        if (side > maxSide) {
            float scale = (float) maxSide / side;
            Bitmap small = Bitmap.createScaledBitmap(bmp,
                    Math.max(1, Math.round(bmp.getWidth() * scale)),
                    Math.max(1, Math.round(bmp.getHeight() * scale)), true);
            if (small != bmp) {
                bmp.recycle();
            }
            bmp = small;
        }
        return bmp;
    }

    // ---------------- 出结果 ----------------

    private void deliver(String text) {
        if (handled || text == null || text.trim().isEmpty()) {
            return;
        }
        handled = true;
        // 关灯、停相机再返回，避免返回瞬间闪一下
        try {
            if (torchOn) {
                barcodeView.setTorchOff();
                torchOn = false;
            }
            barcodeView.pause();
        } catch (Throwable ignored) {
        }
        Intent data = new Intent();
        data.putExtra(EXTRA_RESULT, text);
        setResult(RESULT_OK, data);
        finish();
    }

    @Override
    protected void onDestroy() {
        if (barcodeView != null) {
            barcodeView.pauseAndWait();
        }
        super.onDestroy();
    }
}
