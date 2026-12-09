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

import java.util.List;

/**
 * 历史记录页。
 * 从「设置 → 历史记录」点进来，可以看到全部浏览记录并一键清空。
 */
public class HistoryActivity extends AppCompatActivity {

    private Prefs prefs;
    private LinearLayout listView;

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

        buildList();
    }

    /** 按当前数据重新生成列表 */
    private void buildList() {
        listView.removeAllViews();

        List<Prefs.HistoryItem> history = prefs.getHistory();
        if (history.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("还没有浏览记录");
            empty.setTextSize(12);
            empty.setTextColor(ContextCompat.getColor(this, R.color.sub));
            empty.setGravity(android.view.Gravity.CENTER);
            empty.setPadding(0, Rows.dp(this, 30), 0, Rows.dp(this, 30));
            listView.addView(empty);
            return;
        }

        for (int i = 0; i < history.size(); i++) {
            Prefs.HistoryItem item = history.get(i);
            // 整行点击 → 用浏览器重新打开这个网址
            listView.addView(Rows.historyRow(this, item, v -> {
                android.content.Intent it = new android.content.Intent(this, BrowserActivity.class);
                it.putExtra(BrowserActivity.EXTRA_URL, item.url);
                startActivity(it);
            }));

            if (i < history.size() - 1) {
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
    }

    /** 清空前先确认一下 */
    private void confirmClearAll() {
        new AlertDialog.Builder(this)
                .setTitle("清空历史记录")
                .setMessage("确定要删除全部浏览记录吗？")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空", (d, w) -> {
                    prefs.clearHistory();
                    buildList();
                    Toast.makeText(this, "已清空", Toast.LENGTH_SHORT).show();
                })
                .show();
    }
}
