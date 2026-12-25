package com.qingcheng.browser;

import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import java.util.Collections;
import java.util.List;

/**
 * 历史记录页。
 * 从「设置 → 历史记录」点进来，可以看到全部浏览记录并一键清空。
 *
 * v1.0.36 起数据的读取放到后台线程：SharedPreferences 第一次读取要解析整个
 * XML 文件，记录多或者手机存储慢的时候，在主线程做会让页面「点进去先愣一下」。
 * 现在先把页面画出来（空的列表 + 背景），数据读完再填行，进入永远是瞬间的。
 */
public class HistoryActivity extends AppCompatActivity {

    private Prefs prefs;
    private LinearLayout listView;
    // onCreate 之后紧跟的第一次 onResume 不用重复读（刚读过）
    private boolean firstResume = true;

    // v1.3.1：历史记录上限提到 500 条后，一次性把 500 行全建出来会卡一下。
    // 改为分批渲染：先画 60 条，底部放一个「加载更多」按钮，点一次再追加 60 条。
    private static final int PAGE_SIZE = 60;
    private List<Prefs.HistoryItem> currentData;
    private int renderedCount = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_history);

        prefs = new Prefs(this);
        listView = findViewById(R.id.history_list);

        // 顶部标题栏避开状态栏（用系统给的真实安全区，避免顶部多留空白）
        View root = findViewById(R.id.history_root);
        View header = findViewById(R.id.history_header);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, windowInsets) -> {
            Insets safe = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout());
            ViewGroup.LayoutParams lp = header.getLayoutParams();
            lp.height = Rows.dp(this, 56) + safe.top;
            header.setLayoutParams(lp);
            header.setPadding(header.getPaddingLeft(), safe.top,
                    header.getPaddingRight(), header.getPaddingBottom());
            return windowInsets;
        });

        // 浅色背景配深色状态栏图标
        Window w = getWindow();
        w.setStatusBarColor(ContextCompat.getColor(this, R.color.bg));
        WindowInsetsControllerCompat c = WindowCompat.getInsetsController(w, w.getDecorView());
        c.setAppearanceLightStatusBars(true);

        findViewById(R.id.btn_history_back).setOnClickListener(v -> finish());
        findViewById(R.id.btn_clear_all).setOnClickListener(v -> confirmClearAll());

        loadList();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从浏览器页返回时，可能刚浏览了新页面，重新读一次
        if (firstResume) {
            firstResume = false;
            return;
        }
        loadList();
    }

    /**
     * 后台读数据，读完回主线程渲染。
     * 这样「打开历史记录」这一步不会被磁盘读取拖慢。
     */
    private void loadList() {
        new Thread(() -> {
            List<Prefs.HistoryItem> history;
            try {
                // 用独立的 Prefs 实例读，避免和界面上的实例抢同一份缓存
                history = new Prefs(getApplicationContext()).getHistory();
            } catch (Exception e) {
                history = Collections.emptyList();
            }
            final List<Prefs.HistoryItem> data = history;
            runOnUiThread(() -> renderList(data));
        }, "qc-history-load").start();
    }

    /** 按数据重新生成列表（在主线程调用） */
    private void renderList(List<Prefs.HistoryItem> history) {
        if (isFinishing() || isDestroyed() || listView == null) {
            return;
        }
        listView.removeAllViews();
        currentData = history;
        renderedCount = 0;

        if (history == null || history.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("还没有浏览记录");
            empty.setTextSize(12);
            empty.setTextColor(ContextCompat.getColor(this, R.color.sub));
            empty.setGravity(android.view.Gravity.CENTER);
            empty.setPadding(0, Rows.dp(this, 30), 0, Rows.dp(this, 30));
            listView.addView(empty);
            return;
        }

        appendNextPage();
    }

    /** 追加下一页历史记录（v1.3.1 分批渲染） */
    private void appendNextPage() {
        final List<Prefs.HistoryItem> data = currentData;
        if (data == null || listView == null) {
            return;
        }
        int total = data.size();
        // 先把上一次留在底部的「加载更多」按钮摘掉，追加完再按需补新的
        if (listView.getChildCount() > 0) {
            View lastChild = listView.getChildAt(listView.getChildCount() - 1);
            if (lastChild != null && lastChild.getTag() != null
                    && "history_more".equals(lastChild.getTag())) {
                listView.removeView(lastChild);
            }
        }
        int from = renderedCount;
        int to = Math.min(total, from + PAGE_SIZE);
        for (int i = from; i < to; i++) {
            Prefs.HistoryItem item = data.get(i);
            // 整行点击 → 用浏览器重新打开这个网址
            listView.addView(Rows.historyRow(this, item, v -> {
                android.content.Intent it = new android.content.Intent(this, BrowserActivity.class);
                it.putExtra(BrowserActivity.EXTRA_URL, item.url);
                startActivity(it);
            }));

            if (i < total - 1) {
                // 行之间加一条浅色分割线
                View line = new View(this);
                LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Rows.dp(this, 1));
                llp.leftMargin = Rows.dp(this, 62);
                llp.rightMargin = Rows.dp(this, 14);
                line.setLayoutParams(llp);
                line.setBackgroundColor(ContextCompat.getColor(this, R.color.border));
                listView.addView(line);
            }
        }
        renderedCount = to;
        if (renderedCount < total) {
            // 还有更多：底部放一个「加载更多（剩余 N 条）」按钮
            TextView more = new TextView(this);
            more.setTag("history_more");
            more.setText("加载更多（剩余 " + (total - renderedCount) + " 条）");
            more.setTextSize(13);
            more.setTextColor(ContextCompat.getColor(this, R.color.primary));
            more.setGravity(android.view.Gravity.CENTER);
            more.setPadding(0, Rows.dp(this, 16), 0, Rows.dp(this, 16));
            more.setBackgroundResource(R.drawable.bg_ripple);
            more.setOnClickListener(v -> appendNextPage());
            listView.addView(more);
        }
    }

    /** 清空前先确认一下 */
    private void confirmClearAll() {
        new AlertDialog.Builder(this)
                .setTitle("清空历史记录")
                .setMessage("确定要删除全部浏览记录吗？")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空", (d, w) -> {
                    prefs.clearHistory();
                    loadList();
                    Toast.makeText(this, "已清空", Toast.LENGTH_SHORT).show();
                })
                .show();
    }
}
