package com.flightpricemonitor.app.crawl;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** 平台解析公共工具。 */
public final class ParseUtil {

    private ParseUtil() {
    }

    public static String encode(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return "";
        }
    }

    /** 解析普通 JSON 或 JSONP（截取首尾大括号）。 */
    public static JSONObject loadObject(String text) {
        if (text == null) {
            return null;
        }
        String s = text.trim();
        if (s.isEmpty()) {
            return null;
        }
        try {
            return new JSONObject(s);
        } catch (Exception ignored) {
        }
        int i = s.indexOf('{');
        int j = s.lastIndexOf('}');
        if (i >= 0 && j > i) {
            try {
                return new JSONObject(s.substring(i, j + 1));
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    public static double num(Object v) {
        if (v == null || v == JSONObject.NULL) {
            return -1;
        }
        if (v instanceof Number) {
            return ((Number) v).doubleValue();
        }
        try {
            return Double.parseDouble(String.valueOf(v).trim());
        } catch (Exception e) {
            return -1;
        }
    }

    public static String str(Object v) {
        if (v == null || v == JSONObject.NULL) {
            return "";
        }
        return String.valueOf(v).trim();
    }

    /** 只保留 HH:mm 形式的时间。 */
    public static String hhmm(String value) {
        String s = value == null ? "" : value.trim();
        int p = s.indexOf(':');
        if (p < 0) {
            return "";
        }
        if (p >= 2 && p + 2 < s.length() + 1) {
            String out = s.substring(p - 2, Math.min(s.length(), p + 3));
            return out.matches("\\d{2}:\\d{2}") ? out : "";
        }
        return "";
    }

    public static String timePart(String value) {
        String s = value == null ? "" : value.trim();
        if (s.matches("\\d{2}:\\d{2}(:\\d{2})?")) {
            return s.substring(0, 5);
        }
        if (s.length() >= 16) {
            String t = s.substring(11, 16);
            if (t.matches("\\d{2}:\\d{2}")) {
                return t;
            }
        }
        return hhmm(s);
    }

    /** 起飞时间是否落在时间段内；支持只填最早或最晚；两端都空不过滤。 */
    public static boolean inWindow(String departTime, String from, String to) {
        boolean hasFrom = from != null && !from.isEmpty();
        boolean hasTo = to != null && !to.isEmpty();
        if (!hasFrom && !hasTo) {
            return true;
        }
        String t = timePart(departTime);
        if (t.isEmpty()) {
            // 有时段限制时，无时刻的报价不计入（避免日历价忽略偏好）
            return false;
        }
        if (hasFrom && t.compareTo(from) < 0) {
            return false;
        }
        if (hasTo && t.compareTo(to) > 0) {
            return false;
        }
        return true;
    }

    /** 携程 /Date(1795104000000+0800)/ 转 yyyy-MM-dd。 */
    public static String ctripDate(Object value) {
        String s = str(value);
        int i = s.indexOf("/Date(");
        int j = s.indexOf(')', i + 6);
        if (i < 0 || j < 0) {
            return "";
        }
        String inner = s.substring(i + 6, j);
        int plus = inner.indexOf('+');
        int minus = inner.indexOf('-', 1);
        int sign = plus > 0 ? plus : minus;
        String msPart = sign > 0 ? inner.substring(0, sign) : inner;
        String off = sign > 0 ? inner.substring(sign) : "+0800";
        try {
            long ms = Long.parseLong(msPart.trim());
            int offMin = 8 * 60;
            if (off.length() >= 5) {
                int h = Integer.parseInt(off.substring(1, 3));
                int m = Integer.parseInt(off.substring(3, 5));
                offMin = (off.charAt(0) == '-' ? -1 : 1) * (h * 60 + m);
            }
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA);
            f.setTimeZone(TimeZone.getTimeZone("GMT" + fmtOffset(offMin)));
            return f.format(new Date(ms));
        } catch (Exception e) {
            return "";
        }
    }

    private static String fmtOffset(int minutes) {
        int v = Math.abs(minutes);
        return (minutes < 0 ? "-" : "+") + String.format(Locale.US, "%02d:%02d", v / 60, v % 60);
    }

    public static Offer lowest(java.util.List<Offer> offers) {
        Offer best = null;
        for (Offer o : offers) {
            if (!o.valid()) {
                continue;
            }
            if (best == null || o.price < best.price) {
                best = o;
            }
        }
        return best;
    }

    public static boolean isArray(Object v) {
        return v instanceof JSONArray;
    }

    public static JSONArray array(Object v) {
        return v instanceof JSONArray ? (JSONArray) v : null;
    }
}
