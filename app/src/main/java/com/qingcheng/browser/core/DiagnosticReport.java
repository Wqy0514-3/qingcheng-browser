package com.qingcheng.browser.core;

import java.util.ArrayList;
import java.util.List;

/**
 * 诊断页的纯 Java 文本拼装（v1.3.0 阶段 3）：按「分组 + 条目」排成方便复制给开发者排查的文本。
 */
public final class DiagnosticReport {

    public static final class Item {
        public final String group;
        public final String label;
        public final String value;

        public Item(String group, String label, String value) {
            this.group = group == null ? "" : group;
            this.label = label == null ? "" : label;
            this.value = value == null ? "" : value;
        }
    }

    private DiagnosticReport() {
    }

    /** 按加入顺序分组输出：每组第一行是「【分组】」，之后每行「名称：值」 */
    public static String format(List<Item> items) {
        StringBuilder sb = new StringBuilder();
        if (items == null) {
            return "";
        }
        List<String> groups = new ArrayList<>();
        for (Item it : items) {
            if (it != null) {
                groups.add(it.group);
            }
        }
        List<String> done = new ArrayList<>();
        for (String g : groups) {
            if (done.contains(g)) {
                continue;
            }
            done.add(g);
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append("【").append(g).append("】\n");
            for (Item it : items) {
                if (it != null && g.equals(it.group)) {
                    sb.append(it.label).append("：").append(it.value).append('\n');
                }
            }
        }
        if (sb.length() > 0 && sb.charAt(sb.length() - 1) == '\n') {
            sb.setLength(sb.length() - 1);
        }
        return sb.toString();
    }
}