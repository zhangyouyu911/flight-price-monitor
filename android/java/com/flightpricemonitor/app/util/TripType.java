package com.flightpricemonitor.app.util;

/** 直飞 / 中转 文案与推断。 */
public final class TripType {

    public static final String DIRECT = "直飞";
    public static final String TRANSFER = "中转";

    private TripType() {
    }

    /** 是否中转（含经停）。 */
    public static boolean isTransfer(String tripType) {
        return tripType != null && (tripType.contains("中转") || tripType.contains("经停"));
    }

    /** 归一化为「直飞 / 中转」；空或未知按直飞处理。 */
    public static String normalize(String tripType) {
        return isTransfer(tripType) ? TRANSFER : DIRECT;
    }

    /** 是否符合设置里的直飞/中转偏好；未设置时全放行。 */
    public static boolean matches(String want, String actual) {
        if (want == null || want.isEmpty()) {
            return true;
        }
        return TRANSFER.equals(normalize(want)) == isTransfer(actual);
    }

    /** stops=经停/中转次数；0=直飞；&lt;0=未知。 */
    public static String fromStops(int stops) {
        if (stops < 0) {
            return "";
        }
        if (stops == 0) {
            return "直飞";
        }
        return "中转" + stops + "次";
    }

    /** 航段数：1=直飞，≥2=中转。 */
    public static String fromSegments(int segments) {
        if (segments <= 0) {
            return "";
        }
        if (segments == 1) {
            return "直飞";
        }
        return "中转" + (segments - 1) + "次";
    }

    /**
     * 从航班号推断：含 - / + 连接的多段航班号视为中转；
     * 单一航班号无法区分「经停」时返回空，避免误标。
     */
    public static String inferFromFlightNo(String flightNo) {
        if (flightNo == null) {
            return "";
        }
        String s = flightNo.trim();
        if (s.isEmpty()) {
            return "";
        }
        String[] parts = s.split("[-+/]");
        int legs = 0;
        for (String p : parts) {
            if (p != null && p.trim().matches("(?i)[A-Z0-9]{2}\\d{2,}.*")) {
                legs++;
            }
        }
        if (legs >= 2) {
            return fromSegments(legs);
        }
        return "";
    }

    public static String firstNonEmpty(String... values) {
        if (values == null) {
            return "";
        }
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return "";
    }
}
