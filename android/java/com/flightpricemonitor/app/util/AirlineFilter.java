package com.flightpricemonitor.app.util;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 航空公司偏好：不限 / 只要这些 / 排除这些。
 * 匹配时同时看航司名与航班号二字码（如 CA1234）。
 */
public final class AirlineFilter {

    public static final String MODE_ALL = "all";
    public static final String MODE_PREFER = "prefer";
    public static final String MODE_EXCLUDE = "exclude";

    public static final String[] MODE_KEYS = {MODE_ALL, MODE_PREFER, MODE_EXCLUDE};
    public static final String[] MODE_LABELS = {"不限（默认）", "只要这些航司", "排除这些航司"};

    /** 常见国内航司：显示名 → 二字码 / 别名。 */
    public static final Entry[] COMMON = {
            new Entry("中国国航", "CA", "国航", "Air China"),
            new Entry("南方航空", "CZ", "南航", "China Southern"),
            new Entry("东方航空", "MU", "东航", "China Eastern"),
            new Entry("海南航空", "HU", "海航", "Hainan"),
            new Entry("深圳航空", "ZH", "深航"),
            new Entry("厦门航空", "MF", "厦航"),
            new Entry("四川航空", "3U", "川航"),
            new Entry("山东航空", "SC", "山航"),
            new Entry("春秋航空", "9C", "春秋"),
            new Entry("吉祥航空", "HO", "吉祥"),
            new Entry("上海航空", "FM", "上航"),
            new Entry("首都航空", "JD", "首航"),
            new Entry("天津航空", "GS", "天航"),
            new Entry("成都航空", "EU", "成航"),
            new Entry("西部航空", "PN", "西部"),
            new Entry("华夏航空", "G5", "华夏"),
            new Entry("长龙航空", "GJ", "长龙"),
            new Entry("祥鹏航空", "8L", "祥鹏"),
            new Entry("西藏航空", "TV", "藏航"),
            new Entry("九元航空", "AQ", "九元"),
            new Entry("重庆航空", "OQ", "重航"),
            new Entry("河北航空", "NS", "河北"),
            new Entry("江西航空", "RY", "江西"),
            new Entry("福州航空", "FU", "福航"),
            new Entry("乌鲁木齐航空", "UQ", "乌航"),
    };

    private AirlineFilter() {
    }

    public static final class Entry {
        public final String name;
        public final String code;
        public final String[] aliases;

        Entry(String name, String code, String... aliases) {
            this.name = name;
            this.code = code == null ? "" : code.toUpperCase(Locale.US);
            this.aliases = aliases == null ? new String[0] : aliases;
        }
    }

    /** 一次过滤用的偏好快照。 */
    public static final class Pref {
        public final String mode;
        public final List<String> airlines;

        public Pref(String mode, List<String> airlines) {
            this.mode = normalizeMode(mode);
            List<String> list = new ArrayList<>();
            if (airlines != null) {
                for (String a : airlines) {
                    String t = a == null ? "" : a.trim();
                    if (!t.isEmpty() && !list.contains(t)) {
                        list.add(t);
                    }
                }
            }
            this.airlines = Collections.unmodifiableList(list);
        }

        public static Pref all() {
            return new Pref(MODE_ALL, Collections.<String>emptyList());
        }

        public boolean isAll() {
            return MODE_ALL.equals(mode) || airlines.isEmpty();
        }
    }

    public static String normalizeMode(String raw) {
        if (MODE_PREFER.equals(raw) || MODE_EXCLUDE.equals(raw)) {
            return raw;
        }
        return MODE_ALL;
    }

    public static int modeIndex(String mode) {
        String m = normalizeMode(mode);
        for (int i = 0; i < MODE_KEYS.length; i++) {
            if (MODE_KEYS[i].equals(m)) {
                return i;
            }
        }
        return 0;
    }

    public static String modeLabel(String mode) {
        return MODE_LABELS[modeIndex(mode)];
    }

    public static List<String> commonNames() {
        List<String> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Entry e : COMMON) {
            if (seen.add(e.name)) {
                out.add(e.name);
            }
        }
        return out;
    }

    public static boolean accepts(Pref pref, String airline, String flightNo) {
        if (pref == null || pref.isAll()) {
            return true;
        }
        boolean hit = matchesAny(airline, flightNo, pref.airlines);
        if (MODE_PREFER.equals(pref.mode)) {
            // 无航司信息时，偏好模式下不采纳，避免把未知航司当成「只要」
            if (isBlank(airline) && isBlank(flightNo)) {
                return false;
            }
            return hit;
        }
        if (MODE_EXCLUDE.equals(pref.mode)) {
            // 无航司信息：排除模式下仍保留，避免误杀日历价
            if (isBlank(airline) && isBlank(flightNo)) {
                return true;
            }
            return !hit;
        }
        return true;
    }

    public static boolean matchesAny(String airline, String flightNo, List<String> selected) {
        if (selected == null || selected.isEmpty()) {
            return false;
        }
        String air = airline == null ? "" : airline.trim();
        String no = flightNo == null ? "" : flightNo.trim().toUpperCase(Locale.US);
        String prefix = flightPrefix(no);
        for (String sel : selected) {
            if (sel == null || sel.trim().isEmpty()) {
                continue;
            }
            if (hitSelected(air, prefix, sel.trim())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hitSelected(String airline, String flightPrefix, String selected) {
        Entry entry = findEntry(selected);
        List<String> tokens = new ArrayList<>();
        tokens.add(selected);
        if (entry != null) {
            tokens.add(entry.name);
            if (!entry.code.isEmpty()) {
                tokens.add(entry.code);
            }
            tokens.addAll(Arrays.asList(entry.aliases));
        }
        String airLower = airline.toLowerCase(Locale.CHINA);
        for (String t : tokens) {
            if (t == null || t.isEmpty()) {
                continue;
            }
            if (t.equalsIgnoreCase(flightPrefix)) {
                return true;
            }
            if (!airline.isEmpty()) {
                String tl = t.toLowerCase(Locale.CHINA);
                if (airLower.contains(tl) || tl.contains(airLower)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Entry findEntry(String selected) {
        if (selected == null) {
            return null;
        }
        String s = selected.trim();
        for (Entry e : COMMON) {
            if (e.name.equals(s) || e.code.equalsIgnoreCase(s)) {
                return e;
            }
            for (String a : e.aliases) {
                if (a.equalsIgnoreCase(s) || s.contains(a) || a.contains(s)) {
                    return e;
                }
            }
        }
        return null;
    }

    /** 从航班号提取二字码：CA1234 → CA，3U8899 → 3U。 */
    public static String flightPrefix(String flightNo) {
        if (flightNo == null) {
            return "";
        }
        String s = flightNo.trim().toUpperCase(Locale.US).replace(" ", "");
        if (s.length() < 2) {
            return "";
        }
        // 常见：两字母 / 字母+数字 / 数字+字母
        char a = s.charAt(0);
        char b = s.charAt(1);
        if (Character.isLetterOrDigit(a) && Character.isLetterOrDigit(b)) {
            return s.substring(0, 2);
        }
        return "";
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    public static List<String> sanitizeList(List<String> raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) {
            return out;
        }
        for (String a : raw) {
            String t = a == null ? "" : a.trim();
            if (t.isEmpty() || out.contains(t)) {
                continue;
            }
            out.add(t);
        }
        return out;
    }
}
