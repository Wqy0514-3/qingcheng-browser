package com.qingcheng.browser;

import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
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

import java.net.URLEncoder;
import java.util.List;

/**
 * 搜索引擎管理页。
 *
 * 页面结构很简单：
 *   - 上面「当前使用」：有且只有 1 个，就是现在搜索时用的那个；
 *   - 下面「备选引擎」：可以有多个，点一下「使用」就换成当前；
 *   - 右上角「+」：添加自己的搜索引擎，添加后先放进备选里。
 */
public class EnginesActivity extends AppCompatActivity {

    private Prefs prefs;
    private LinearLayout currentContainer;   // 「当前使用」那一条
    private LinearLayout listView;           // 备选引擎列表
    private View emptyView;                  // 备选为空时的提示

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_engines);

        prefs = new Prefs(this);
        currentContainer = findViewById(R.id.current_container);
        listView = findViewById(R.id.engines_list);
        emptyView = findViewById(R.id.engines_empty);

        // 顶部标题栏避开状态栏
        View root = findViewById(R.id.engines_root);
        View header = findViewById(R.id.engines_header);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, windowInsets) -> {
            Insets safe = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout());
            ViewGroup.LayoutParams lp = header.getLayoutParams();
            lp.height = Rows.dp(EnginesActivity.this, 56) + safe.top;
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

        // 顶部的使用说明
        TextView help = findViewById(R.id.tv_engine_help);
        help.setText("只填网站网址就行，搜索方式会自动帮你补好。\n"
                + "例：填 www.douyin.com 或 douyin.com\n"
                + "搜索「青橙浏览器」时，会自动打开\n"
                + "这个网站的搜索结果页");

        findViewById(R.id.btn_engines_back).setOnClickListener(v -> finish());
        findViewById(R.id.btn_add_engine).setOnClickListener(v -> showAddDialog());

        refreshList();
    }

    /** 重新显示列表：上面 1 个当前，下面若干个备选 */
    private void refreshList() {
        List<Prefs.SearchEngine> engines = prefs.getEngines();

        // ---------- 当前正在用的（只有 1 个）----------
        currentContainer.removeAllViews();
        if (engines.isEmpty()) {
            currentContainer.setVisibility(View.GONE);
        } else {
            currentContainer.setVisibility(View.VISIBLE);
            currentContainer.addView(buildCurrentRow(engines.get(0)));
        }

        // ---------- 备选引擎 ----------
        listView.removeAllViews();
        if (engines.size() <= 1) {
            // 除了当前那个，没有别的了 → 显示空状态提示
            emptyView.setVisibility(View.VISIBLE);
            listView.setVisibility(View.GONE);
            return;
        }
        emptyView.setVisibility(View.GONE);
        listView.setVisibility(View.VISIBLE);

        // 从第 2 个开始才是备选（第 1 个是当前）
        for (int i = 1; i < engines.size(); i++) {
            listView.addView(buildRow(engines.get(i), i));
        }
    }

    /** 生成「当前正在用的」那一行：只显示名字、网址和"使用中"标签 */
    private View buildCurrentRow(Prefs.SearchEngine engine) {
        View row = LayoutInflater.from(this).inflate(R.layout.row_engine, null);

        TextView icon = row.findViewById(R.id.eng_icon);
        TextView name = row.findViewById(R.id.eng_name);
        TextView url = row.findViewById(R.id.eng_url);
        View btnRow = row.findViewById(R.id.eng_btn_row);
        TextView badge = row.findViewById(R.id.eng_badge);

        icon.setText("搜");
        icon.setBackgroundTintList(ContextCompat.getColorStateList(this, R.color.primary_light));
        icon.setTextColor(ContextCompat.getColor(this, R.color.primary));

        name.setText(engine.name);
        // 把 %s 换成"关键词"三个字更好懂
        url.setText(engine.url.replace("%s", "关键词"));

        // 当前这个不用再点"使用"了，把按钮藏起来，只留标签
        btnRow.setVisibility(View.GONE);
        badge.setVisibility(View.VISIBLE);

        return row;
    }

    /** 生成备选引擎的一行：带「使用」和「删除」两个按钮 */
    private View buildRow(final Prefs.SearchEngine engine, final int index) {
        View row = LayoutInflater.from(this).inflate(R.layout.row_engine, null);

        TextView icon = row.findViewById(R.id.eng_icon);
        TextView name = row.findViewById(R.id.eng_name);
        TextView url = row.findViewById(R.id.eng_url);
        View btnRow = row.findViewById(R.id.eng_btn_row);
        TextView badge = row.findViewById(R.id.eng_badge);
        TextView btnUse = row.findViewById(R.id.btn_use_engine);
        TextView btnDelete = row.findViewById(R.id.btn_delete_engine);

        icon.setText("搜");
        icon.setBackgroundTintList(ContextCompat.getColorStateList(this, R.color.accent_light));
        icon.setTextColor(ContextCompat.getColor(this, R.color.accent));

        name.setText(engine.name);
        url.setText(engine.url.replace("%s", "关键词"));

        // 备选这一行要显示按钮，隐藏"使用中"标签
        btnRow.setVisibility(View.VISIBLE);
        badge.setVisibility(View.GONE);

        // 点「使用」→ 把它换成当前正在用的
        btnUse.setOnClickListener(v -> {
            prefs.setCurrentEngine(index);
            refreshList();
            Toast.makeText(this, "已切换到「" + engine.name + "」", Toast.LENGTH_SHORT).show();
        });

        // 内置的三个引擎不给删（删了就没了），自己添加的可以删
        if (isBuiltIn(engine)) {
            btnDelete.setVisibility(View.GONE);
        } else {
            btnDelete.setVisibility(View.VISIBLE);
            btnDelete.setOnClickListener(v -> confirmDelete(engine, index));
        }

        return row;
    }

    /** 判断是不是内置的那三个搜索引擎 */
    private boolean isBuiltIn(Prefs.SearchEngine engine) {
        for (Engine e : Engine.values()) {
            if (e.template.equals(engine.url)) {
                return true;
            }
        }
        return false;
    }

    /** 删除前先确认 */
    private void confirmDelete(final Prefs.SearchEngine engine, final int index) {
        QCDialog.confirm(this, "删除搜索引擎",
                "确定要删除「" + engine.name + "」吗？",
                "删除", "取消", () -> {
                    prefs.removeEngine(index);
                    refreshList();
                    Toast.makeText(this, "已删除", Toast.LENGTH_SHORT).show();
                }, null);
    }

    /**
     * 弹出「添加搜索引擎」对话框。
     * 带实时预览和快捷模板，小白不用查网址格式也能填对。
     */
    private void showAddDialog() {
        View content = LayoutInflater.from(this).inflate(R.layout.dialog_add_engine, null);
        final EditText etName = content.findViewById(R.id.et_engine_name);
        final EditText etUrl = content.findViewById(R.id.et_engine_url);
        final TextView tvPreview = content.findViewById(R.id.tv_engine_preview);

        // 输入网址时，实时显示搜索效果
        etUrl.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                updatePreview(etUrl.getText().toString(), tvPreview);
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
        updatePreview("", tvPreview);

        // 快捷模板：点一下就把名字和网址都填好（只填域名就行）
        content.findViewById(R.id.btn_tpl_zhihu).setOnClickListener(v -> {
            etName.setText("知乎");
            etUrl.setText("www.zhihu.com");
        });
        content.findViewById(R.id.btn_tpl_taobao).setOnClickListener(v -> {
            etName.setText("淘宝");
            etUrl.setText("s.taobao.com");
        });
        content.findViewById(R.id.btn_tpl_bilibili).setOnClickListener(v -> {
            etName.setText("哔哩哔哩");
            etUrl.setText("search.bilibili.com");
        });
        content.findViewById(R.id.btn_tpl_douyin).setOnClickListener(v -> {
            etName.setText("抖音");
            etUrl.setText("www.douyin.com");
        });

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("添加搜索引擎")
                .setView(content)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", null)
                .create();
        dialog.show();

        // 自己接管"保存"，这样填错了可以不关闭弹窗
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = etName.getText().toString().trim();
            String url = etUrl.getText().toString().trim();

            if (name.isEmpty()) {
                Toast.makeText(this, "请填写名称", Toast.LENGTH_SHORT).show();
                return;
            }
            if (url.isEmpty()) {
                Toast.makeText(this, "请填写网站网址", Toast.LENGTH_SHORT).show();
                return;
            }

            // 只要填了网址，搜索方式就由 App 自动判断：
            // 填 www.douyin.com 会自动变成抖音的搜索地址，不用自己写搜索路径
            String template = SiteSearch.toTemplate(url);
            if (template.isEmpty()) {
                Toast.makeText(this, "网址格式不对，检查一下", Toast.LENGTH_SHORT).show();
                return;
            }

            // 新添加的先放进备选里，不会自动顶掉当前正在用的那个
            prefs.addEngine(name, template);
            refreshList();
            dialog.dismiss();
            Toast.makeText(this, "已添加到备选引擎", Toast.LENGTH_SHORT).show();
        });
    }

    /** 更新预览文字：显示"按这个网址搜索，最终会打开什么" */
    private void updatePreview(String url, TextView tv) {
        if (url.trim().isEmpty()) {
            tv.setText("填好网址后，这里会显示搜索效果预览");
            tv.setTextColor(ContextCompat.getColor(this, R.color.sub));
            return;
        }
        try {
            String sample = URLEncoder.encode("青橙浏览器", "UTF-8");
            tv.setText("预览：\n" + SiteSearch.build(url, sample));
            tv.setTextColor(ContextCompat.getColor(this, R.color.primary));
        } catch (Exception e) {
            tv.setText(url);
        }
    }
}
