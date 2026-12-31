package com.qingcheng.browser;

import android.content.Context;
import android.content.SharedPreferences;

import com.qingcheng.browser.core.TranslateConfig;

/**
 * AI 翻译的用户配置（v1.4.0 新增）。
 *
 * 用户自己接入 AI：接口地址（OpenAI 兼容）、API 密钥、模型名称都由用户填写，
 * App 不内置任何密钥、也不替用户选服务商。
 *
 * 存储：
 *   - 普通配置（开关、语言、地址、模型名）明文存在 qc_translate.xml；
 *   - API 密钥用 SecureStorage（Android Keystore + AES-256-GCM）加密后再存，
 *     qc_translate.xml 已从系统自动备份中排除（见 res/xml/backup_rules.xml），
 *     密钥不会跟着备份 / 换机迁移离开设备。
 */
public final class TranslateStore {

    private static final String FILE = "qc_translate";
    private static final String K_REALTIME = "realtime_enabled";
    private static final String K_SOURCE = "source_lang";
    private static final String K_TARGET = "target_lang";
    private static final String K_ENDPOINT = "api_endpoint";
    private static final String K_MODEL = "model";
    private static final String K_API_KEY = "api_key";

    private final SharedPreferences sp;
    private boolean keyError = false;

    public TranslateStore(Context context) {
        this.sp = context.getApplicationContext()
                .getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** 一次翻译要用到的完整配置快照（都从本地读出来，线程安全，可带到后台线程） */
    public static final class Config {
        public final boolean realtimeEnabled;
        public final String sourceCode;
        public final String targetCode;
        public final String endpoint;
        public final String model;
        public final String apiKey;

        Config(boolean realtimeEnabled, String sourceCode, String targetCode,
               String endpoint, String model, String apiKey) {
            this.realtimeEnabled = realtimeEnabled;
            this.sourceCode = sourceCode;
            this.targetCode = targetCode;
            this.endpoint = endpoint;
            this.model = model;
            this.apiKey = apiKey == null ? "" : apiKey;
        }

        public boolean hasEndpoint() {
            return !TranslateConfig.resolveEndpoint(endpoint).isEmpty();
        }

        public boolean hasModel() {
            return model != null && !model.trim().isEmpty();
        }

        /** 地址和模型名都填了就能发请求（本机模型可以不填密钥） */
        public boolean isComplete() {
            return hasEndpoint() && hasModel();
        }

        public String targetLabel() {
            return TranslateConfig.target(targetCode).label;
        }

        public String sourceLabel() {
            return TranslateConfig.find(sourceCode).label;
        }
    }

    // ==================== 实时翻译开关 ====================

    public boolean isRealtimeEnabled() {
        return sp.getBoolean(K_REALTIME, false);
    }

    public void setRealtimeEnabled(boolean on) {
        sp.edit().putBoolean(K_REALTIME, on).apply();
    }

    // ==================== 语言 ====================

    /** 源语言 code，默认 auto（自动检测） */
    public String getSourceCode() {
        String c = sp.getString(K_SOURCE, TranslateConfig.DEFAULT_SOURCE);
        return TranslateConfig.find(c).code;
    }

    public void setSourceCode(String code) {
        sp.edit().putString(K_SOURCE, TranslateConfig.find(code).code).apply();
    }

    /** 目标语言 code，默认 zh-CN（简体中文） */
    public String getTargetCode() {
        String c = sp.getString(K_TARGET, TranslateConfig.DEFAULT_TARGET);
        return TranslateConfig.target(c).code;
    }

    public void setTargetCode(String code) {
        sp.edit().putString(K_TARGET, TranslateConfig.target(code).code).apply();
    }

    // ==================== 接口地址 / 模型 ====================

    public String getEndpoint() {
        return sp.getString(K_ENDPOINT, "").trim();
    }

    public void setEndpoint(String endpoint) {
        sp.edit().putString(K_ENDPOINT, endpoint == null ? "" : endpoint.trim()).apply();
    }

    public String getModel() {
        return sp.getString(K_MODEL, "").trim();
    }

    public void setModel(String model) {
        sp.edit().putString(K_MODEL, model == null ? "" : model.trim()).apply();
    }

    // ==================== API 密钥（加密保存） ====================

    /** 读取明文密钥；没有或解密失败时返回空串（失败会置 keyError） */
    public String getApiKey() {
        keyError = false;
        String stored = sp.getString(K_API_KEY, "");
        if (stored == null || stored.isEmpty()) {
            return "";
        }
        try {
            return SecureStorage.decrypt(stored);
        } catch (Throwable t) {
            keyError = true;
            return "";
        }
    }

    /** 密钥是不是读不出来（密钥失效 / 数据损坏），界面用来提示用户重新填一次 */
    public boolean hasKeyError() {
        return keyError;
    }

    /** 保存密钥：空串表示清除；加密失败返回 false，原数据不动 */
    public boolean setApiKey(String plain) {
        String v = plain == null ? "" : plain.trim();
        if (v.isEmpty()) {
            sp.edit().remove(K_API_KEY).apply();
            return true;
        }
        try {
            String enc = SecureStorage.encrypt(v);
            sp.edit().putString(K_API_KEY, enc).apply();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 解出配置快照（后台翻译请求用） */
    public Config snapshot() {
        String key = getApiKey();
        return new Config(isRealtimeEnabled(), getSourceCode(), getTargetCode(),
                getEndpoint(), getModel(), key);
    }

    /** 地址 + 模型名都填了才算配置好 */
    public boolean isConfigured() {
        return snapshot().isComplete();
    }

    /** 设置页右侧显示的简短状态 */
    public String summary() {
        Config c = snapshot();
        if (!c.isComplete()) {
            return "未配置";
        }
        return "译成 " + c.targetLabel();
    }
}
