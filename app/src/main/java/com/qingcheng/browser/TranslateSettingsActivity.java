package com.qingcheng.browser;

import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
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

import com.qingcheng.browser.core.TranslateConfig;

/**
 * AI 翻译设置（v1.4.0 新增）。
 *
 * 用户自己接入 AI：
 *   - 接口地址：OpenAI 兼容的 Base URL（如 https://api.deepseek.com/v1）或完整 /chat/completions 地址；
 *   - API 密钥：加密保存在本机（本地模型如 Ollama 可不填）；
 *   - 模型名称：如 deepseek-chat、qwen-plus、gpt-4o-mini。
 * 另提供常用服务商的地址 + 模型一键填入、翻译语言选择、测试连接。
 */
public class TranslateSettingsActivity extends AppCompatActivity {

    /** 常用服务商：名称、接口地址、示例模型名（只是帮用户少打字，密钥始终由用户自己填） */
    private static final String[][] TEMPLATES = {
            {"DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"},
            {"通义千问", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus"},
            {"智谱 GLM", "https://open.bigmodel.cn/api/paas/v4", "glm-4-flash"},
            {"Kimi", "https://api.moonshot.cn/v1", "moonshot-v1-8k"},
            {"OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"},
            {"硅基流动", "https://api.siliconflow.cn/v1", "Qwen/Qwen2.5-7B-Instruct"},
            {"Ollama 本地", "http://127.0.0.1:11434/v1", "qwen2.5:7b"},
    };

    private TranslateStore store;
    private EditText etEndpoint;
    private EditText etKey;
    private EditText etModel;
    private TextView tvSource;
    private TextView tvTarget;
    private TextView tvTestResult;
    private TextView btnTest;
    private boolean testing = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_translate_settings);

        store = new TranslateStore(this);

        // 顶部标题栏避开状态栏
        View root = findViewById(R.id.translate_root);
        View header = findViewById(R.id.translate_header);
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

        etEndpoint = findViewById(R.id.et_translate_endpoint);
        etKey = findViewById(R.id.et_translate_key);
        etModel = findViewById(R.id.et_translate_model);
        tvSource = findViewById(R.id.tv_setting_source);
        tvTarget = findViewById(R.id.tv_setting_target);
        tvTestResult = findViewById(R.id.tv_translate_test_result);
        btnTest = findViewById(R.id.btn_translate_test);

        findViewById(R.id.btn_translate_back).setOnClickListener(v -> finish());

        // 回填已保存的配置
        etEndpoint.setText(store.getEndpoint());
        etModel.setText(store.getModel());
        String savedKey = store.getApiKey();
        etKey.setText(savedKey);
        if (store.hasKeyError()) {
            Toast.makeText(this, "之前的 API 密钥读取失败，请重新填写一次", Toast.LENGTH_LONG).show();
        }
        refreshLanguages();

        // 常用接口一键填入
        bindTemplate(R.id.chip_deepseek, 0);
        bindTemplate(R.id.chip_qwen, 1);
        bindTemplate(R.id.chip_zhipu, 2);
        bindTemplate(R.id.chip_kimi, 3);
        bindTemplate(R.id.chip_openai, 4);
        bindTemplate(R.id.chip_silicon, 5);
        bindTemplate(R.id.chip_ollama, 6);

        // 语言选择
        findViewById(R.id.row_translate_source_setting).setOnClickListener(v -> pickSource());
        findViewById(R.id.row_translate_target_setting).setOnClickListener(v -> pickTarget());

        btnTest.setOnClickListener(v -> runTest());
        findViewById(R.id.btn_translate_save).setOnClickListener(v -> save());
    }

    private void bindTemplate(int viewId, final int index) {
        View v = findViewById(viewId);
        if (v == null) {
            return;
        }
        v.setOnClickListener(view -> {
            String[] t = TEMPLATES[index];
            etEndpoint.setText(t[1]);
            etModel.setText(t[2]);
            hideTestResult();
            if (index == 6) {
                Toast.makeText(this, "已填入 Ollama 本地地址：请把 127.0.0.1 改成运行 Ollama 的电脑的局域网 IP，模型名改成你本地已有的模型",
                        Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(this, "已填入 " + t[0] + " 的接口地址和示例模型，请填写你自己的 API 密钥",
                        Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void refreshLanguages() {
        tvSource.setText(TranslateConfig.labelOf(store.getSourceCode()));
        tvTarget.setText(TranslateConfig.target(store.getTargetCode()).label);
    }

    private void pickSource() {
        String[] labels = TranslateConfig.sourceLabels();
        int checked = 0;
        String cur = store.getSourceCode();
        for (int i = 0; i < TranslateConfig.SOURCE_LANGUAGES.length; i++) {
            if (TranslateConfig.SOURCE_LANGUAGES[i].code.equals(cur)) {
                checked = i;
                break;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("网页原文是什么语言")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    store.setSourceCode(TranslateConfig.SOURCE_LANGUAGES[which].code);
                    refreshLanguages();
                    hideTestResult();
                    d.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void pickTarget() {
        String[] labels = TranslateConfig.targetLabels();
        int checked = 0;
        String cur = store.getTargetCode();
        for (int i = 0; i < TranslateConfig.TARGET_LANGUAGES.length; i++) {
            if (TranslateConfig.TARGET_LANGUAGES[i].code.equals(cur)) {
                checked = i;
                break;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("翻译成什么语言")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    store.setTargetCode(TranslateConfig.TARGET_LANGUAGES[which].code);
                    refreshLanguages();
                    hideTestResult();
                    d.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 当前输入框里的配置（不需要先保存就能测试） */
    private TranslateStore.Config currentConfig() {
        return new TranslateStore.Config(true, store.getSourceCode(), store.getTargetCode(),
                etEndpoint.getText().toString().trim(), etModel.getText().toString().trim(),
                etKey.getText().toString().trim());
    }

    private void runTest() {
        if (testing) {
            return;
        }
        TranslateStore.Config cfg = currentConfig();
        if (etEndpoint.getText().toString().trim().isEmpty()) {
            Toast.makeText(this, "请先填写接口地址", Toast.LENGTH_SHORT).show();
            return;
        }
        if (TranslateConfig.resolveEndpoint(cfg.endpoint).isEmpty()) {
            showTestResult("接口地址格式不对，请检查（例：https://api.deepseek.com/v1）", false);
            return;
        }
        if (cfg.model.isEmpty()) {
            showTestResult("请先填写模型名称", false);
            return;
        }
        testing = true;
        btnTest.setEnabled(false);
        btnTest.setText("测试中…");
        showTestResult("正在连接 AI 接口，请稍候…", true);
        AiTranslator.test(cfg, new AiTranslator.Callback() {
            @Override
            public void onSuccess(java.util.List<String> translations) {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                endTesting();
                String out = translations == null || translations.isEmpty() ? "" : translations.get(0);
                showTestResult("连接成功！测试译文：" + out, true);
            }

            @Override
            public void onError(String message) {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                endTesting();
                showTestResult("测试失败：" + message, false);
            }
        });
    }

    private void endTesting() {
        testing = false;
        btnTest.setEnabled(true);
        btnTest.setText("测试连接");
    }

    private void showTestResult(String text, boolean ok) {
        tvTestResult.setVisibility(View.VISIBLE);
        tvTestResult.setText(text);
        int color = ContextCompat.getColor(this, ok ? R.color.primary : R.color.accent);
        tvTestResult.setTextColor(ColorStateList.valueOf(color));
    }

    private void hideTestResult() {
        tvTestResult.setVisibility(View.GONE);
    }

    private void save() {
        String endpoint = etEndpoint.getText().toString().trim();
        String model = etModel.getText().toString().trim();
        String key = etKey.getText().toString().trim();
        if (endpoint.isEmpty()) {
            Toast.makeText(this, "请填写接口地址", Toast.LENGTH_SHORT).show();
            return;
        }
        if (TranslateConfig.resolveEndpoint(endpoint).isEmpty()) {
            Toast.makeText(this, "接口地址格式不对，例：https://api.deepseek.com/v1", Toast.LENGTH_LONG).show();
            return;
        }
        if (model.isEmpty()) {
            Toast.makeText(this, "请填写模型名称，例：deepseek-chat", Toast.LENGTH_SHORT).show();
            return;
        }
        store.setEndpoint(endpoint);
        store.setModel(model);
        if (!store.setApiKey(key)) {
            Toast.makeText(this, "API 密钥保存失败，请重试", Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show();
        finish();
    }
}
