package com.qingcheng.browser;

import android.content.Context;
import android.content.Intent;
import android.graphics.SurfaceTexture;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

/**
 * 音视频播放页。
 *
 * v1.0.17 新增，v1.0.18 换掉视频渲染内核。文件页、下载管理里的
 * mp3 / mp4 等音视频文件，点了直接在这个页面里播放。
 *
 * 为什么 v1.0.18 不用 VideoView 了：
 *   VideoView 的画面走 SurfaceView（硬件叠加层），部分手机上叠加层
 *   会被系统合成器吞掉——表现就是"打开 mp4 黑屏、但有声音/有控制条"。
 *   现在统一用 MediaPlayer + TextureView：画面作为普通视图参与合成，
 *   不依赖叠加层，所有机型都能正常显示。
 *
 * 两种模式共用一套控制条（标题 / 进度条 / 播放暂停 / 时间）：
 *   视频 → 画面等比缩放居中铺在控制条上方；
 *   音频 → 隐藏画面，只显示控制条。
 */
public class MediaActivity extends AppCompatActivity {

    private static final String EXTRA_TITLE = "title";
    private static final String EXTRA_AUDIO = "audio";

    private TextureView textureView;
    private TextView tvStatus;
    private LinearLayout panel;
    private TextView tvTitle;
    private TextView tvTimeCur;
    private TextView tvTimeTotal;
    private ImageButton btnPlay;
    private SeekBar seekBar;

    private MediaPlayer player;
    private Surface surface;          // 视频输出面（TextureView 提供）
    private boolean isAudio;          // 是不是音频文件
    private boolean prepared;         // 播放器是否已准备好
    private boolean surfaceAttached;  // 视频面是否已接到播放器上
    private boolean seekingByUser;    // 用户正在拖进度条
    private boolean playAtEnd;        // 播到结尾停下了（再点播放从头开始）

    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    /** 刷新进度条的循环任务：每 0.5 秒同步一次播放进度 */
    private final Runnable progressRunnable = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            uiHandler.postDelayed(this, 500);
        }
    };

    /**
     * 启动播放页。
     *
     * @param uri   文件地址（file:// 或 content://）
     * @param mime  文件类型（可为空/星号，会按文件名后缀再猜）
     * @param title 显示在播放界面上的名字；下载列表传文件名，后缀识别靠它兜底
     */
    public static void start(Context context, Uri uri, String mime, String title) {
        if (uri == null) {
            return;
        }
        // 扩展名：先看地址最后一段，下载管理的 content:// 地址没有后缀，再看文件名
        String ext = FileOpener.extensionOf(uri.getLastPathSegment());
        if (ext.isEmpty()) {
            ext = FileOpener.extensionOf(title);
        }
        // 下载管理里 mime 常常是 */*，当空值处理，交给后缀判断
        String safeMime = (mime == null || "*/*".equals(mime)) ? null : mime;
        boolean audio = FileOpener.isPlayableAudio(safeMime, ext);
        if (!audio && !FileOpener.isPlayableVideo(safeMime, ext)) {
            return;
        }
        Intent i = new Intent(context, MediaActivity.class);
        // 注意：不能先 setData 再 setType——setType 会把 data 清掉（安卓的坑），
        // 那样子页面拿到的地址是 null，播放器就永远卡在"正在加载"/黑屏。
        // 必须用 setDataAndType 一次把地址和类型都设上。
        i.setDataAndType(uri, safeMime == null ? "*/*" : safeMime);
        i.putExtra(EXTRA_TITLE, title);
        i.putExtra(EXTRA_AUDIO, audio);
        context.startActivity(i);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_media);

        textureView = findViewById(R.id.media_texture);
        tvStatus = findViewById(R.id.media_status);
        panel = findViewById(R.id.media_panel);
        tvTitle = findViewById(R.id.media_title);
        tvTimeCur = findViewById(R.id.media_time_cur);
        tvTimeTotal = findViewById(R.id.media_time_total);
        btnPlay = findViewById(R.id.media_play);
        seekBar = findViewById(R.id.media_seek);

        View root = findViewById(R.id.media_root);
        // 控制条避开刘海和手势条
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, windowInsets) -> {
            Insets safe = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout());
            panel.setPadding(panel.getPaddingLeft(), dp(10) + 0,
                    panel.getPaddingRight(), dp(10) + safe.bottom);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) tvStatus.getLayoutParams();
            lp.topMargin = safe.top;
            tvStatus.setLayoutParams(lp);
            return windowInsets;
        });

        Uri uri = getIntent().getData();
        String mime = getIntent().getType();
        String title = getIntent().getStringExtra(EXTRA_TITLE);
        String ext = FileOpener.extensionOf(
                uri == null ? null : uri.getLastPathSegment());
        if (ext.isEmpty()) {
            ext = FileOpener.extensionOf(title);
        }
        String safeMime = (mime == null || "*/*".equals(mime)) ? null : mime;
        isAudio = getIntent().getBooleanExtra(EXTRA_AUDIO,
                FileOpener.isPlayableAudio(safeMime, ext));

        if (title == null || title.isEmpty()) {
            title = uri == null ? "未命名" : uri.getLastPathSegment();
        }
        tvTitle.setText(title);

        if (isAudio) {
            // 音频：隐藏画面
            textureView.setVisibility(View.GONE);
            tvStatus.setText("正在加载…");
        } else {
            tvStatus.setText("正在加载…");
            textureView.setKeepScreenOn(true);
            textureView.setSurfaceTextureListener(surfaceListener);
        }

        if (uri == null) {
            // 兜底：地址丢了就明确提示，别让用户对着黑屏干等
            tvStatus.setText("无法读取这个文件");
            return;
        }
        setupPlayer(uri, safeMime);

        btnPlay.setOnClickListener(v -> togglePlay());

        // 拖动进度条：松手后跳到对应位置
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser && prepared) {
                    tvTimeCur.setText(formatTime(progress));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                seekingByUser = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                seekingByUser = false;
                if (player != null && prepared) {
                    player.seekTo(bar.getProgress());
                    playAtEnd = false;
                }
            }
        });

        // 屏幕旋转/尺寸变化后重新按容器大小摆放画面
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                applyVideoAspect());
    }

    // ============================================================
    //  视频画面（TextureView 提供给播放器）
    // ============================================================

    private final TextureView.SurfaceTextureListener surfaceListener =
            new TextureView.SurfaceTextureListener() {
                @Override
                public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                    // 画面就绪：接到播放器上（还没准备好也没关系，准备好后会再挂一次）
                    try {
                        if (surface != null) {
                            surface.release();
                        }
                        surface = new Surface(st);
                        attachSurfaceIfReady();
                    } catch (Exception ignored) {
                    }
                }

                @Override
                public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
                    // 尺寸变化由布局监听统一处理
                }

                @Override
                public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                    // 页面关掉：把面从播放器上摘下来再释放
                    try {
                        if (player != null) {
                            player.setSurface(null);
                        }
                    } catch (Exception ignored) {
                    }
                    surfaceAttached = false;
                    if (surface != null) {
                        surface.release();
                        surface = null;
                    }
                    return true;
                }

                @Override
                public void onSurfaceTextureUpdated(SurfaceTexture st) {
                    // 不需要处理
                }
            };

    /** 画面和播放器都就绪后，把画面挂到播放器上（只挂一次） */
    private void attachSurfaceIfReady() {
        if (surfaceAttached || surface == null || player == null || !prepared) {
            return;
        }
        try {
            player.setSurface(surface);
            surfaceAttached = true;
        } catch (Exception ignored) {
        }
    }

    /**
     * 视频比例适配：按容器大小等比缩放，居中显示（黑边留白），
     * 不拉伸变形。容器尺寸变化（旋转）时会重新算。
     */
    private void applyVideoAspect() {
        if (isAudio || player == null) {
            return;
        }
        int vw = player.getVideoWidth();
        int vh = player.getVideoHeight();
        int cw = ((View) textureView.getParent()).getWidth();
        int ch = ((View) textureView.getParent()).getHeight();
        if (vw <= 0 || vh <= 0 || cw <= 0 || ch <= 0) {
            return;
        }
        float scale = Math.min((float) cw / vw, (float) ch / vh);
        int w = Math.max(1, Math.round(vw * scale));
        int h = Math.max(1, Math.round(vh * scale));
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) textureView.getLayoutParams();
        if (lp.width == w && lp.height == h) {
            return;
        }
        lp.width = w;
        lp.height = h;
        lp.gravity = Gravity.CENTER;
        textureView.setLayoutParams(lp);
    }

    // ============================================================
    //  播放器
    // ============================================================

    private void setupPlayer(Uri uri, String mime) {
        player = new MediaPlayer();
        // 媒体用途的音频属性：视频/音乐都按媒体音量走
        try {
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(isAudio
                            ? AudioAttributes.CONTENT_TYPE_MUSIC
                            : AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build());
        } catch (Exception ignored) {
        }

        player.setOnPreparedListener(mp -> {
            prepared = true;
            tvStatus.setVisibility(View.GONE);
            int dur = mp.getDuration();
            seekBar.setMax(Math.max(1, dur));
            tvTimeTotal.setText(formatTime(dur));
            // 视频：先把画面挂上再开始播放
            attachSurfaceIfReady();
            applyVideoAspect();
            mp.start();
            btnPlay.setImageResource(R.drawable.ic_pause);
            uiHandler.post(progressRunnable);
        });

        // 视频尺寸解析出来后重新摆一次画面
        player.setOnVideoSizeChangedListener((mp, w, h) -> applyVideoAspect());

        player.setOnCompletionListener(mp -> {
            if (isAudio) {
                // 音频：停在开头，再点播放就从头放
                playAtEnd = true;
                mp.seekTo(0);
                btnPlay.setImageResource(R.drawable.ic_play);
            } else {
                // 视频：播完自动退出播放页（和 v1.0.17 一致）
                finish();
            }
        });

        player.setOnErrorListener((mp, what, extra) -> {
            tvStatus.setText("无法播放这个文件\n试试用其它应用打开");
            tvStatus.setVisibility(View.VISIBLE);
            Toast.makeText(this, "无法播放这个文件，试试用其它应用打开",
                    Toast.LENGTH_LONG).show();
            return true;
        });

        try {
            // setDataSource(Context, Uri) 对 file:// 和 content:// 都适用
            player.setDataSource(this, uri);
            player.prepareAsync();
        } catch (Exception e) {
            tvStatus.setText("无法读取这个文件");
            tvStatus.setVisibility(View.VISIBLE);
        }
    }

    /** 点播放/暂停按钮 */
    private void togglePlay() {
        if (player == null || !prepared) {
            return;
        }
        try {
            if (player.isPlaying()) {
                player.pause();
                btnPlay.setImageResource(R.drawable.ic_play);
            } else {
                if (playAtEnd) {
                    player.seekTo(0);
                    playAtEnd = false;
                }
                player.start();
                btnPlay.setImageResource(R.drawable.ic_pause);
                uiHandler.post(progressRunnable);
            }
        } catch (Exception ignored) {
        }
    }

    /** 每 0.5 秒把播放进度同步到进度条上 */
    private void updateProgress() {
        if (player == null || !prepared || seekingByUser) {
            return;
        }
        try {
            int pos = player.getCurrentPosition();
            seekBar.setProgress(pos);
            tvTimeCur.setText(formatTime(pos));
        } catch (Exception ignored) {
            // 播放器刚释放的瞬间可能拿不到进度，忽略
        }
    }

    /** 把毫秒变成 3:05 这种好认的格式 */
    private String formatTime(int ms) {
        int total = ms / 1000;
        int h = total / 3600;
        int m = (total % 3600) / 60;
        int s = total % 60;
        if (h > 0) {
            return String.format(java.util.Locale.ROOT, "%d:%02d:%02d", h, m, s);
        }
        return String.format(java.util.Locale.ROOT, "%d:%02d", m, s);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        uiHandler.removeCallbacks(progressRunnable);
        if (player != null) {
            try {
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
        if (surface != null) {
            try {
                surface.release();
            } catch (Exception ignored) {
            }
            surface = null;
        }
    }
}
