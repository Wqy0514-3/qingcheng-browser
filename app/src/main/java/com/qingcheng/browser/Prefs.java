package com.qingcheng.browser;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 本地数据仓库。
 * 这个 App 是"单机版"，不连任何服务器，
 * 所有设置、浏览记录、自定义小程序都存在手机本地的 SharedPreferences 里。
 */
public class Prefs {

    // 存储文件名，手机里就是一个 XML 文件
    private static final String FILE = "qc_browser";
    // 电脑版开关变化时发出的广播，让打开着的浏览页立刻切换显示方式
    public static final String ACTION_DESKTOP_MODE_CHANGED =
            "com.qingcheng.browser.DESKTOP_MODE_CHANGED";
    // 老版本存的"默认搜索引擎"（内置引擎的 key），现在只用于数据迁移
    private static final String K_ENGINE = "engine";
    // 浏览记录（多行文本）
    private static final String K_HISTORY = "history";
    /** 历史记录最多保存的条数（v1.3.1：20 → 500 条） */
    public static final int MAX_HISTORY = 500;
    // 自定义小程序（多行文本）
    private static final String K_MINIAPPS = "miniapps";
    // 无痕浏览开关
    private static final String K_INCOGNITO = "incognito";
    // 首页是否显示「最近访问」板块
    private static final String K_SHOW_RECENT = "show_recent";
    // 是否使用电脑版（PC 端）浏览
    private static final String K_DESKTOP = "desktop_mode";
    // 悬浮按钮是否显示
    private static final String K_FLOAT_BTN = "float_button";
    // 悬浮按钮透明度（0~100）
    private static final String K_FLOAT_ALPHA = "float_alpha";
    // 返回键是否"单按刷新、双按后退"
    private static final String K_BACK_REFRESH = "back_refresh";
    // 是否开启全屏浏览（隐藏浏览页顶部的网址工具条）
    private static final String K_FULLSCREEN = "fullscreen_mode";
    // 电脑模式下是否开启「复制模式」（在功能菜单里开关，默认关）
    private static final String K_DESK_COPY = "desk_copy_mode";
    // 是否自动检查新版本（默认开）
    private static final String K_AUTO_UPDATE = "auto_update";
    // 悬浮按钮的横向位置（0=靠左，1=靠右）
    private static final String K_FLOAT_SIDE = "float_side";
    // 悬浮按钮的纵向位置（0~1，占可用高度的比例）
    private static final String K_FLOAT_Y = "float_y";
    // 老版本存的"自定义搜索源"（多行文本），现在只用于数据迁移
    private static final String K_CUSTOM_ENGINES = "custom_engines";
    // 搜索引擎总表（多行文本）。
    // 第 1 个是"当前正在用的"，后面的都是"备选引擎"。
    private static final String K_ENGINES = "engines";

    // 记录之间用这个不可见字符分隔，避免和正常文字冲突
    private static final String RS = "\u0001";
    // 同一条记录的字段之间用这个分隔
    private static final String FS = "\u0002";

    private final SharedPreferences sp;
    // 用来发广播的上下文
    private final Context context;

    /** 写本地数据的后台线程：只有一条，按顺序执行，避免并发写乱 */
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();

    public Prefs(Context context) {
        // 每次都用同一个文件名，保证读写的是同一份数据
        this.context = context.getApplicationContext();
        sp = this.context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    // ==================== 搜索引擎 ====================

    /**
     * 一个搜索引擎：名字 + 搜索网址模板。
     * 内置的三个和用户自己添加的，用的都是同一种结构，
     * 这样它们才能放在同一个列表里（1 个当前 + 多个备选）。
     */
    public static class SearchEngine {
        public final String name;   // 显示的名字，比如"百度""知乎"
        public final String url;    // 网址模板，其中 %s 代表要搜索的关键词

        public SearchEngine(String name, String url) {
            this.name = name;
            this.url = url;
        }

        /** 把关键词拼成完整的搜索网址 */
        public String buildUrl(String keyword) {
            try {
                return url.replace("%s", java.net.URLEncoder.encode(keyword, "UTF-8"));
            } catch (Exception e) {
                // 编码失败也要能搜索，直接用原词拼上去
                return url.replace("%s", keyword);
            }
        }
    }

    /**
     * 读取全部搜索引擎。
     * 列表里的第 1 个是"当前正在用的"，其余都是"备选引擎"。
     */
    public List<SearchEngine> getEngines() {
        ensureEngines();
        List<SearchEngine> list = new ArrayList<>();
        String raw = sp.getString(K_ENGINES, "");
        if (raw == null || raw.isEmpty()) {
            return list;
        }
        for (String row : raw.split(RS)) {
            if (row.isEmpty()) {
                continue;
            }
            String[] f = row.split(FS);
            // 字段不全的记录直接跳过，防止数据异常导致崩溃
            if (f.length < 2) {
                continue;
            }
            list.add(new SearchEngine(f[0], f[1]));
        }
        return list;
    }

    /** 当前正在使用的搜索引擎（列表里的第 1 个） */
    public SearchEngine getCurrentEngine() {
        List<SearchEngine> list = getEngines();
        if (list.isEmpty()) {
            // 万一数据被清空了，至少还能用百度
            return new SearchEngine(Engine.BAIDU.label, Engine.BAIDU.template);
        }
        return list.get(0);
    }

    /**
     * 把第 index 个引擎设为"当前正在用的"。
     * 实现方式：把它挪到列表最前面，其余引擎自动变成备选。
     */
    public void setCurrentEngine(int index) {
        List<SearchEngine> list = getEngines();
        if (index < 0 || index >= list.size()) {
            return;
        }
        SearchEngine chosen = list.remove(index);
        list.add(0, chosen);
        saveEngines(list);
    }

    /**
     * 新增一个搜索引擎。
     * 新加的排在列表末尾，也就是"备选引擎"里，不会自动顶掉当前正在用的。
     */
    public void addEngine(String name, String url) {
        List<SearchEngine> list = getEngines();
        list.add(new SearchEngine(name, url));
        saveEngines(list);
    }

    /**
     * 删除第 index 个引擎。
     * 如果删掉的正好是"当前正在用的"，那下一个会自动变成当前（列表永远第 1 个是当前）。
     */
    public void removeEngine(int index) {
        List<SearchEngine> list = getEngines();
        if (index >= 0 && index < list.size()) {
            list.remove(index);
            saveEngines(list);
        }
    }

    /** 把引擎列表存到本地 */
    private void saveEngines(List<SearchEngine> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            SearchEngine e = list.get(i);
            if (i > 0) {
                sb.append(RS);
            }
            sb.append(e.name).append(FS).append(e.url);
        }
        sp.edit().putString(K_ENGINES, sb.toString()).apply();
    }

    /**
     * 第一次使用时把老的"默认搜索引擎 + 自定义搜索源"合成新的总表。
     *
     * 老版本存的是两处：K_ENGINE（内置引擎的 key）和 K_CUSTOM_ENGINES（自己加的）。
     * 新版本统一存到 K_ENGINES 里，顺序是：当前 → 其余内置 → 自己加的。
     */
    private void ensureEngines() {
        String raw = sp.getString(K_ENGINES, "");
        if (raw != null && !raw.isEmpty()) {
            // 已经初始化过了，不用再管
            return;
        }

        List<SearchEngine> list = new ArrayList<>();
        // 老版本选中的那个内置引擎，排在最前面，它就是"当前正在用的"
        Engine old = Engine.fromKey(sp.getString(K_ENGINE, Engine.BAIDU.key));
        list.add(new SearchEngine(old.label, old.template));
        // 其余内置引擎作为备选
        for (Engine e : Engine.values()) {
            if (e != old) {
                list.add(new SearchEngine(e.label, e.template));
            }
        }
        // 老版本自己添加的搜索源，全部变成备选
        for (SearchEngine e : getLegacyCustomEngines()) {
            list.add(e);
        }
        saveEngines(list);
    }

    /** 读取老版本存的"自定义搜索源"，只在新版第一次初始化时用一次 */
    private List<SearchEngine> getLegacyCustomEngines() {
        List<SearchEngine> list = new ArrayList<>();
        String raw = sp.getString(K_CUSTOM_ENGINES, "");
        if (raw == null || raw.isEmpty()) {
            return list;
        }
        for (String row : raw.split(RS)) {
            if (row.isEmpty()) {
                continue;
            }
            String[] f = row.split(FS);
            if (f.length < 2) {
                continue;
            }
            list.add(new SearchEngine(f[0], f[1]));
        }
        return list;
    }

    // ==================== 无痕浏览 ====================

    public boolean isIncognito() {
        return sp.getBoolean(K_INCOGNITO, false);
    }

    public void setIncognito(boolean on) {
        sp.edit().putBoolean(K_INCOGNITO, on).apply();
    }

    // ==================== 首页是否显示最近访问 ====================

    /** 默认关闭：只有用户在设置里打开，首页才会出现「最近访问」 */
    public boolean isShowRecent() {
        return sp.getBoolean(K_SHOW_RECENT, false);
    }

    public void setShowRecent(boolean on) {
        sp.edit().putBoolean(K_SHOW_RECENT, on).apply();
    }

    // ==================== 电脑版（PC 端）浏览 ====================

    /** 是否用电脑版的方式打开网页：默认关闭，用手机版 */
    public boolean isDesktopMode() {
        return sp.getBoolean(K_DESKTOP, false);
    }

    public void setDesktopMode(boolean on) {
        sp.edit().putBoolean(K_DESKTOP, on).apply();
        // 通知所有打开着的浏览页：设置变了，立刻切换显示方式
        Intent intent = new Intent(Prefs.ACTION_DESKTOP_MODE_CHANGED);
        intent.setPackage(context.getPackageName());
        context.sendBroadcast(intent);
    }

    // ==================== 悬浮按钮 ====================

    /** 是否显示网页内的悬浮按钮（三个点）：默认显示 */
    public boolean isFloatButtonShown() {
        return sp.getBoolean(K_FLOAT_BTN, true);
    }

    public void setFloatButtonShown(boolean on) {
        sp.edit().putBoolean(K_FLOAT_BTN, on).apply();
    }

    /** 悬浮按钮的不透明度百分比：0~100，默认 100（完全不透明） */
    public int getFloatAlpha() {
        int v = sp.getInt(K_FLOAT_ALPHA, 100);
        if (v < 0) {
            v = 0;
        }
        if (v > 100) {
            v = 100;
        }
        return v;
    }

    public void setFloatAlpha(int value) {
        sp.edit().putInt(K_FLOAT_ALPHA, value).apply();
    }

    // ==================== 返回键行为 ====================

    /**
     * 返回键是否为"单按刷新、双按后退"。
     * 默认关闭，此时返回键就是常规行为（后退一页，退无可退就关闭页面）。
     */
    public boolean isBackRefreshMode() {
        return sp.getBoolean(K_BACK_REFRESH, false);
    }

    public void setBackRefreshMode(boolean on) {
        sp.edit().putBoolean(K_BACK_REFRESH, on).apply();
    }

    // ==================== 全屏模式 ====================

    /**
     * 是否开启全屏浏览：开启后浏览页隐藏顶部的网址工具条，
     * 网页铺满整个屏幕。要改回来可以从悬浮菜单的"退出全屏"，
     * 或者到「设置 → 浏览体验」把这个开关关掉。
     */
    public boolean isFullscreenMode() {
        return sp.getBoolean(K_FULLSCREEN, false);
    }

    public void setFullscreenMode(boolean on) {
        sp.edit().putBoolean(K_FULLSCREEN, on).apply();
    }

    // ==================== 电脑模式 · 复制模式 ====================

    /**
     * 电脑模式下是否开启「复制模式」：默认关闭。
     *
     * 关闭时触控板就是普通鼠标：单击、单指拖光标、双击按住拖动滑块等元素，拖动不会选字；
     * 到功能菜单（右上角 ⋮）里手动开启后，触控板变成选字复制工具：
     * 单击松开在光标处放下起点 → 再按住拖动拉出选区 → 松手把选中的文字复制进剪贴板。
     */
    public boolean isDeskCopyMode() {
        return sp.getBoolean(K_DESK_COPY, false);
    }

    public void setDeskCopyMode(boolean on) {
        sp.edit().putBoolean(K_DESK_COPY, on).apply();
    }

    // ==================== 版本更新 ====================

    /** 是否自动检查新版本，默认开启 */
    public boolean isAutoUpdate() {
        return sp.getBoolean(K_AUTO_UPDATE, true);
    }

    public void setAutoUpdate(boolean on) {
        sp.edit().putBoolean(K_AUTO_UPDATE, on).apply();
    }

    // ==================== 悬浮按钮位置 ====================

    /** 悬浮按钮靠哪一边：0=左边，1=右边 */
    public int getFloatSide() {
        return sp.getInt(K_FLOAT_SIDE, 1);
    }

    public void setFloatSide(int side) {
        sp.edit().putInt(K_FLOAT_SIDE, side).apply();
    }

    /** 悬浮按钮的纵向位置（0~1，占可用高度的比例） */
    public float getFloatYRatio() {
        float v = sp.getFloat(K_FLOAT_Y, 0.88f);
        if (v < 0f) {
            v = 0f;
        }
        if (v > 1f) {
            v = 1f;
        }
        return v;
    }

    public void setFloatYRatio(float ratio) {
        sp.edit().putFloat(K_FLOAT_Y, ratio).apply();
    }

    // ==================== 自定义搜索源 ====================

    // ==================== 浏览记录 ====================

    /** 一条浏览记录：网页标题 + 网址 + 访问时间 */
    public static class HistoryItem {
        public final String title;
        public final String url;
        public final long time;

        public HistoryItem(String title, String url, long time) {
            this.title = title;
            this.url = url;
            this.time = time;
        }
    }

    /**
     * 浏览记录的内存缓存。
     *
     * 首页 onResume 会同时刷新「最近访问」和「历史记录条数」，
     * 以前这两处各调一次 getHistory()：SharedPreferences 要读一遍、
     * 字符串要 split 两遍、每条记录再解析一次。记录少时看不出来，
     * 但每次回首页都白做一遍。缓存之后只有数据变了才重新解析。
     */
    private volatile List<HistoryItem> historyCache;

    /** 读取全部浏览记录，最新的一条排在最前面 */
    public List<HistoryItem> getHistory() {
        List<HistoryItem> cached = historyCache;
        if (cached != null) {
            return cached;
        }
        List<HistoryItem> list = new ArrayList<>();
        String raw = sp.getString(K_HISTORY, "");
        if (raw == null || raw.isEmpty()) {
            historyCache = list;
            return list;
        }
        String[] rows = raw.split(RS);
        for (String row : rows) {
            if (row.isEmpty()) {
                continue;
            }
            String[] f = row.split(FS);
            // 字段不全的记录直接跳过，防止历史数据格式异常导致崩溃
            if (f.length < 3) {
                continue;
            }
            try {
                list.add(new HistoryItem(f[0], f[1], Long.parseLong(f[2])));
            } catch (NumberFormatException ignored) {
                // 时间字段坏了就忽略这一条
            }
        }
        historyCache = list;
        return list;
    }

    /**
     * 新增一条浏览记录。
     * 同一个网址只保留最新的一条（会先把旧的删掉），最多存 {@link #MAX_HISTORY} 条。
     */
    public void addHistory(String title, String url) {
        if (isIncognito()) {
            return; // 无痕模式下不记录
        }
        List<HistoryItem> list = getHistory();
        // 去掉同网址的旧记录
        List<HistoryItem> filtered = new ArrayList<>();
        for (HistoryItem it : list) {
            if (!it.url.equals(url)) {
                filtered.add(it);
            }
        }
        // 新记录插到最前面
        filtered.add(0, new HistoryItem(title, url, System.currentTimeMillis()));
        // 只保留最近 MAX_HISTORY 条（v1.3.1 起为 500 条）
        while (filtered.size() > MAX_HISTORY) {
            filtered.remove(filtered.size() - 1);
        }
        saveHistory(filtered);
    }

    /**
     * 后台记一条浏览记录，不占主线程。
     *
     * 网页刚加载完那一下要画首屏，这时候在主线程读一遍、拼一遍、写一遍
     * 本地文件，页面就会出现肉眼可见的一顿。放到后台线程写，
     * 顺序由单线程队列保证，不会乱。
     */
    public void addHistoryAsync(final String title, final String url) {
        if (isIncognito()) {
            return;   // 无痕模式在主线程就判掉，连排队都省了
        }
        IO.execute(() -> addHistory(title, url));
    }

    /** 清空全部浏览记录 */
    public void clearHistory() {
        historyCache = null;
        sp.edit().putString(K_HISTORY, "").apply();
    }

    private void saveHistory(List<HistoryItem> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            HistoryItem it = list.get(i);
            if (i > 0) {
                sb.append(RS);
            }
            sb.append(it.title).append(FS).append(it.url).append(FS).append(it.time);
        }
        // 先清缓存：写入之后主线程再读，一定是这次的新数据
        historyCache = null;
        sp.edit().putString(K_HISTORY, sb.toString()).apply();
    }

    // ==================== 自定义小程序 ====================

    /** 一个小程序：名称 + 网址 */
    public static class MiniApp {
        public final String name;
        public final String url;

        public MiniApp(String name, String url) {
            this.name = name;
            this.url = url;
        }
    }

    /** 读取全部自定义小程序 */
    public List<MiniApp> getMiniApps() {
        List<MiniApp> list = new ArrayList<>();
        String raw = sp.getString(K_MINIAPPS, "");
        if (raw.isEmpty()) {
            return list;
        }
        for (String row : raw.split(RS)) {
            if (row.isEmpty()) {
                continue;
            }
            String[] f = row.split(FS);
            if (f.length < 2) {
                continue;
            }
            list.add(new MiniApp(f[0], f[1]));
        }
        return list;
    }

    /** 新增一个小程序 */
    public void addMiniApp(String name, String url) {
        List<MiniApp> list = getMiniApps();
        list.add(new MiniApp(name, url));
        saveMiniApps(list);
    }

    /** 按序号删除一个小程序 */
    public void removeMiniApp(int index) {
        List<MiniApp> list = getMiniApps();
        if (index >= 0 && index < list.size()) {
            list.remove(index);
            saveMiniApps(list);
        }
    }

    private void saveMiniApps(List<MiniApp> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            MiniApp it = list.get(i);
            if (i > 0) {
                sb.append(RS);
            }
            sb.append(it.name).append(FS).append(it.url);
        }
        sp.edit().putString(K_MINIAPPS, sb.toString()).apply();
    }
}
