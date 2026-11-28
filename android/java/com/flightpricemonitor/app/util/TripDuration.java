package com.flightpricemonitor.app.util;

import com.flightpricemonitor.app.crawl.Offer;
import com.flightpricemonitor.app.data.FlightPrice;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 航程时长 / 中转等待时间计算与展示。 */
public final class TripDuration {

    /** 国内直飞极少超过此时长；超过则优先按中转展示。 */
    private static final int LONG_TRIP_MIN = 360;

    private TripDuration() {
    }

    public static boolean isTransfer(String tripType) {
        if (tripType == null || tripType.isEmpty()) {
            return false;
        }
        return tripType.contains("中转") || tripType.contains("经停");
    }

    public static boolean isTransfer(FlightPrice p) {
        if (p == null) {
            return false;
        }
        if (isTransfer(p.tripType)) {
            return true;
        }
        if (p.layoverMin > 0) {
            return true;
        }
        if (p.transferAirports != null && !p.transferAirports.isEmpty()) {
            return true;
        }
        if (p.legDurations != null && p.legDurations.contains("/")) {
            return true;
        }
        return multiLegFlightNo(p.flightNo);
    }

    public static boolean isTransfer(Offer o) {
        if (o == null) {
            return false;
        }
        if (isTransfer(o.tripType)) {
            return true;
        }
        if (o.layoverMin > 0) {
            return true;
        }
        if (o.transferAirports != null && !o.transferAirports.isEmpty()) {
            return true;
        }
        if (o.legDurations != null && o.legDurations.contains("/")) {
            return true;
        }
        return multiLegFlightNo(o.flightNo);
    }

    /** 两时刻相差分钟；仅 HH:mm 且到达早于起飞时按跨天 +24h。 */
    public static int minutesBetween(String start, String end) {
        int a = toMinutesOfDay(start);
        int b = toMinutesOfDay(end);
        if (a < 0 || b < 0) {
            return 0;
        }
        int dayOffset = dayIndex(end) - dayIndex(start);
        if (dayOffset == 0 && b < a) {
            dayOffset = 1;
        }
        if (dayOffset < 0) {
            dayOffset = 0;
        }
        return dayOffset * 24 * 60 + (b - a);
    }

    public static String formatMinutes(int minutes) {
        if (minutes <= 0) {
            return "";
        }
        int h = minutes / 60;
        int m = minutes % 60;
        if (h > 0 && m > 0) {
            return h + "小时" + m + "分";
        }
        if (h > 0) {
            return h + "小时";
        }
        return m + "分";
    }

    /** 列表用短写法：3h20m / 45m */
    public static String formatMinutesShort(int minutes) {
        if (minutes <= 0) {
            return "";
        }
        int h = minutes / 60;
        int m = minutes % 60;
        if (h > 0 && m > 0) {
            return h + "h" + m + "m";
        }
        if (h > 0) {
            return h + "h";
        }
        return m + "m";
    }

    /**
     * 入库/展示前规范化：长航程或有中转线索时标为中转，避免只显示「总十几小时」。
     */
    public static void normalizeTransfer(FlightPrice p) {
        if (p == null) {
            return;
        }
        fillDurationIfEmpty(p);
        boolean multi = multiLegFlightNo(p.flightNo)
                || (p.legDurations != null && p.legDurations.contains("/"))
                || (p.transferAirports != null && !p.transferAirports.isEmpty())
                || p.layoverMin > 0;
        boolean longTrip = p.durationMin >= LONG_TRIP_MIN;
        if (!multi && !longTrip) {
            return;
        }
        if (!isTransfer(p.tripType)) {
            if (multiLegFlightNo(p.flightNo)) {
                String inferred = TripType.inferFromFlightNo(p.flightNo);
                p.tripType = inferred.isEmpty() ? "中转" : inferred;
            } else if (p.legDurations != null && p.legDurations.contains("/")) {
                int segs = p.legDurations.split("/").length;
                p.tripType = TripType.fromSegments(Math.max(2, segs));
            } else if (longTrip) {
                p.tripType = "中转";
            }
        }
        // 有总时长和中转等待、但无分段飞行时，用「总-等待」回填两段等分近似，便于展示
        if ((p.legDurations == null || p.legDurations.isEmpty())
                && p.durationMin > 0 && p.layoverMin > 0
                && p.durationMin > p.layoverMin + 30) {
            int fly = p.durationMin - p.layoverMin;
            int a = Math.max(30, fly / 2);
            int b = Math.max(30, fly - a);
            p.legDurations = a + "/" + b;
        }
    }

    public static void normalizeTransfer(Offer o) {
        if (o == null) {
            return;
        }
        fillDurationIfEmpty(o);
        FlightPrice tmp = new FlightPrice();
        tmp.tripType = o.tripType;
        tmp.transferAirports = o.transferAirports;
        tmp.durationMin = o.durationMin;
        tmp.layoverMin = o.layoverMin;
        tmp.legDurations = o.legDurations;
        tmp.flightNo = o.flightNo;
        tmp.departTime = o.departTime;
        tmp.arriveTime = o.arriveTime;
        normalizeTransfer(tmp);
        o.tripType = tmp.tripType;
        o.legDurations = tmp.legDurations;
    }

    /**
     * 列表摘要（尽量一行）：中转机场 + 飞/转/飞；不把十几小时糊成「总时长」。
     */
    public static String transferSummary(FlightPrice p) {
        if (p == null) {
            return "";
        }
        normalizeTransfer(p);
        if (!isTransfer(p) && p.durationMin < LONG_TRIP_MIN) {
            return "";
        }
        if (!isTransfer(p)) {
            String dur = formatMinutesShort(p.durationMin);
            return dur.isEmpty() ? "" : dur;
        }

        StringBuilder sb = new StringBuilder("中转");
        if (p.transferAirports != null && !p.transferAirports.trim().isEmpty()) {
            sb.append(' ').append(p.transferAirports.trim());
        }
        String legs = formatLegBreakdownShort(p);
        if (!legs.isEmpty()) {
            sb.append(" · ").append(legs);
        } else {
            int fly = Math.max(0, p.durationMin - Math.max(0, p.layoverMin));
            String flyText = formatMinutesShort(fly);
            String layText = formatMinutesShort(p.layoverMin);
            if (!flyText.isEmpty()) {
                sb.append(" · 飞").append(flyText);
            }
            if (!layText.isEmpty()) {
                sb.append(" · 转").append(layText);
            }
        }
        return sb.toString();
    }

    /** 短版分段：飞3h · 转2h · 飞4h */
    public static String formatLegBreakdownShort(FlightPrice p) {
        if (p == null) {
            return "";
        }
        List<Integer> legs = parseLegMinutes(p.legDurations);
        if (legs.size() < 2) {
            return "";
        }
        List<Integer> lays = splitLayover(p.layoverMin, Math.max(1, legs.size() - 1));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < legs.size(); i++) {
            if (i > 0) {
                int lay = i - 1 < lays.size() ? lays.get(i - 1) : 0;
                String layText = formatMinutesShort(lay);
                if (layText.isEmpty() && p.layoverMin > 0 && i == 1) {
                    layText = formatMinutesShort(p.layoverMin);
                }
                if (!layText.isEmpty()) {
                    sb.append(" · 转").append(layText).append(" · ");
                } else {
                    sb.append(" · ");
                }
            }
            String fly = formatMinutesShort(legs.get(i));
            sb.append("飞").append(fly.isEmpty() ? "?" : fly);
        }
        return sb.toString();
    }

    /** 详情页用：分段说明。 */
    public static String transferDetailLines(FlightPrice p) {
        if (p == null) {
            return "";
        }
        normalizeTransfer(p);
        if (!isTransfer(p)) {
            return formatMinutes(p.durationMin);
        }
        StringBuilder sb = new StringBuilder();
        if (p.transferAirports != null && !p.transferAirports.isEmpty()) {
            sb.append("中转机场 ").append(p.transferAirports);
        }
        String legs = formatLegBreakdown(p);
        if (!legs.isEmpty()) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(legs);
        }
        String total = formatMinutes(p.durationMin);
        if (!total.isEmpty()) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append("门到门 ").append(total);
        }
        return sb.toString();
    }

    /** 「飞2小时 · 转1小时40分 · 飞3小时」 */
    public static String formatLegBreakdown(FlightPrice p) {
        if (p == null) {
            return "";
        }
        List<Integer> legs = parseLegMinutes(p.legDurations);
        List<Integer> lays = splitLayover(p.layoverMin, Math.max(1, legs.size() - 1));
        if (legs.size() >= 2) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < legs.size(); i++) {
                if (i > 0) {
                    int lay = i - 1 < lays.size() ? lays.get(i - 1) : 0;
                    String layText = formatMinutes(lay);
                    if (layText.isEmpty() && p.layoverMin > 0 && i == 1) {
                        layText = formatMinutes(p.layoverMin);
                    }
                    if (!layText.isEmpty()) {
                        sb.append(" · 转").append(layText).append(" · ");
                    } else {
                        sb.append(" · ");
                    }
                }
                String fly = formatMinutes(legs.get(i));
                sb.append("飞").append(fly.isEmpty() ? "?" : fly);
            }
            return sb.toString();
        }
        if (p.layoverMin > 0 && p.durationMin > p.layoverMin) {
            int fly = p.durationMin - p.layoverMin;
            String flyText = formatMinutes(fly);
            String layText = formatMinutes(p.layoverMin);
            if (!flyText.isEmpty() && !layText.isEmpty()) {
                return "飞行 " + flyText + " · 中转 " + layText;
            }
        }
        return "";
    }

    public static List<Integer> parseLegMinutes(String raw) {
        List<Integer> out = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) {
            return out;
        }
        for (String part : raw.split("[/|,，]")) {
            if (part == null) {
                continue;
            }
            String s = part.trim();
            if (s.isEmpty()) {
                continue;
            }
            try {
                int v = Integer.parseInt(s);
                if (v > 0) {
                    out.add(v);
                }
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private static List<Integer> splitLayover(int totalLay, int gaps) {
        List<Integer> out = new ArrayList<>();
        if (gaps <= 0 || totalLay <= 0) {
            return out;
        }
        if (gaps == 1) {
            out.add(totalLay);
            return out;
        }
        int each = totalLay / gaps;
        int rem = totalLay - each * gaps;
        for (int i = 0; i < gaps; i++) {
            out.add(each + (i == 0 ? rem : 0));
        }
        return out;
    }

    private static boolean multiLegFlightNo(String flightNo) {
        if (flightNo == null || flightNo.isEmpty()) {
            return false;
        }
        return TripType.inferFromFlightNo(flightNo).contains("中转");
    }

    /** 从起降时刻回填总时长（尚无中转明细时的兜底）。 */
    public static void fillDurationIfEmpty(Offer o) {
        if (o == null || o.durationMin > 0) {
            return;
        }
        int d = minutesBetween(o.departTime, o.arriveTime);
        if (d > 0) {
            o.durationMin = d;
        }
    }

    public static void fillDurationIfEmpty(FlightPrice p) {
        if (p == null || p.durationMin > 0) {
            return;
        }
        int d = minutesBetween(p.departTime, p.arriveTime);
        if (d > 0) {
            p.durationMin = d;
        }
    }

    private static int toMinutesOfDay(String value) {
        if (value == null) {
            return -1;
        }
        String s = value.trim();
        if (s.isEmpty()) {
            return -1;
        }
        String hm;
        if (s.length() >= 16 && s.charAt(10) == ' ') {
            hm = s.substring(11, 16);
        } else if (s.matches("\\d{2}:\\d{2}(:\\d{2})?")) {
            hm = s.substring(0, 5);
        } else {
            int p = s.indexOf(':');
            if (p >= 2 && p + 2 < s.length()) {
                hm = s.substring(p - 2, p + 3);
            } else {
                return -1;
            }
        }
        if (!hm.matches("\\d{2}:\\d{2}")) {
            return -1;
        }
        try {
            int h = Integer.parseInt(hm.substring(0, 2));
            int m = Integer.parseInt(hm.substring(3, 5));
            if (h < 0 || h > 47 || m < 0 || m > 59) {
                return -1;
            }
            return h * 60 + m;
        } catch (Exception e) {
            return -1;
        }
    }

    private static int dayIndex(String value) {
        if (value == null || value.length() < 10) {
            return 0;
        }
        String s = value.trim();
        if (!s.matches("\\d{4}-\\d{2}-\\d{2}.*")) {
            return 0;
        }
        try {
            int y = Integer.parseInt(s.substring(0, 4));
            int mo = Integer.parseInt(s.substring(5, 7));
            int d = Integer.parseInt(s.substring(8, 10));
            return y * 372 + mo * 31 + d;
        } catch (Exception e) {
            return 0;
        }
    }

    public static String debug(int duration, int layover) {
        return String.format(Locale.US, "dur=%d lay=%d", duration, layover);
    }
}
