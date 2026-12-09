package com.qingcheng.browser;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 界面小工具集合。
 * 因为"浏览记录"这一行在首页和"历史记录"页都要用，
 * 所以抽出来放这里，避免两处写重复代码。
 */
public class Rows {

    /**
     * 生成一条浏览记录行：左边圆形字母图标 + 中间标题和网址 + 右边时间。
     *
     * @param activity 用来取颜色和密度
     * @param item     一条历史数据
     * @param onClick  整行点击后要做什么
     */
    public static View historyRow(Activity activity, Prefs.HistoryItem item, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(activity, 14), dp(activity, 10), dp(activity, 14), dp(activity, 10));
        row.setBackgroundResource(R.drawable.bg_ripple);

        // 左侧图标：用标题第一个字顶着
        TextView icon = new TextView(activity);
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(activity, 38), dp(activity, 38)));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ContextCompat.getColor(activity, R.color.primary_light));
        bg.setCornerRadius(dp(activity, 11));
        icon.setBackground(bg);
        icon.setGravity(Gravity.CENTER);
        icon.setText(firstChar(item.title));
        icon.setTextColor(ContextCompat.getColor(activity, R.color.primary));
        icon.setTextSize(13);
        icon.setTypeface(null, Typeface.BOLD);
        row.addView(icon);

        // 中间：标题 + 网址
        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(activity, 10);
        texts.setLayoutParams(tlp);

        TextView title = new TextView(activity);
        title.setText(item.title);
        title.setTextSize(13);
        title.setTextColor(ContextCompat.getColor(activity, R.color.text));
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(title);

        TextView url = new TextView(activity);
        url.setText(item.url);
        url.setTextSize(11);
        url.setTextColor(ContextCompat.getColor(activity, R.color.sub));
        url.setMaxLines(1);
        url.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(url);
        row.addView(texts);

        // 右侧：访问时间
        TextView time = new TextView(activity);
        time.setText(formatTime(item.time));
        time.setTextSize(10);
        time.setTextColor(ContextCompat.getColor(activity, R.color.sub));
        row.addView(time);

        row.setOnClickListener(onClick);
        return row;
    }

    /** 取标题第一个字做图标，空标题用「网」兜底 */
    public static String firstChar(String s) {
        if (s == null || s.trim().isEmpty()) {
            return "网";
        }
        return s.trim().substring(0, 1);
    }

    /** 时间戳转成「刚刚 / 5 分钟前 / 昨天 / 12-01」 */
    public static String formatTime(long t) {
        long diff = System.currentTimeMillis() - t;
        if (diff < 60 * 1000L) {
            return "刚刚";
        }
        if (diff < 60 * 60 * 1000L) {
            return (diff / (60 * 1000L)) + " 分钟前";
        }
        if (diff < 24 * 60 * 60 * 1000L) {
            return (diff / (60 * 60 * 1000L)) + " 小时前";
        }
        if (diff < 48 * 60 * 60 * 1000L) {
            return "昨天";
        }
        return new SimpleDateFormat("MM-dd", Locale.getDefault()).format(new Date(t));
    }

    /** dp 转像素 */
    public static int dp(Activity activity, int v) {
        return Math.round(activity.getResources().getDisplayMetrics().density * v);
    }
}
