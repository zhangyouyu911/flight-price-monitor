package com.flightpricemonitor.app.util;

/** 舱位偏好：经济舱 / 公务舱 / 头等舱。 */
public final class CabinClass {

    public static final String ECONOMY = "经济舱";
    public static final String BUSINESS = "公务舱";
    public static final String FIRST = "头等舱";

    public static final String[] LABELS = {ECONOMY, BUSINESS, FIRST};

    private CabinClass() {
    }

    public static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return "";
        }
        if (s.contains("头等") || "F".equalsIgnoreCase(s) || "A".equalsIgnoreCase(s)) {
            return FIRST;
        }
        if (s.contains("商务") || s.contains("公务")
                || "C".equalsIgnoreCase(s) || "J".equalsIgnoreCase(s) || "D".equalsIgnoreCase(s)) {
            return BUSINESS;
        }
        if (s.contains("经济") || "Y".equalsIgnoreCase(s) || "S".equalsIgnoreCase(s)
                || "W".equalsIgnoreCase(s) || s.contains("低价日历")) {
            return ECONOMY;
        }
        return s;
    }

    public static String orDefault(String raw) {
        String n = normalize(raw);
        return n.isEmpty() ? ECONOMY : n;
    }

    /**
     * 报价舱位是否符合偏好。
     * 偏好经济舱时：空舱位 / 经济 / 超级经济 / 低价日历 都算匹配。
     */
    public static boolean matches(String offerCabin, String preferred) {
        String want = orDefault(preferred);
        String got = normalize(offerCabin);
        if (ECONOMY.equals(want)) {
            return got.isEmpty() || ECONOMY.equals(got);
        }
        return want.equals(got);
    }

    /** 去哪儿 cabinType：0 经济，1 公务，2 头等。 */
    public static int qunarCabinType(String preferred) {
        String n = orDefault(preferred);
        if (BUSINESS.equals(n)) {
            return 1;
        }
        if (FIRST.equals(n)) {
            return 2;
        }
        return 0;
    }

    /** 同程 cabin：0 经济，1 公务，2 头等。 */
    public static int tongchengCabin(String preferred) {
        return qunarCabinType(preferred);
    }

    public static int indexOf(String preferred) {
        String n = orDefault(preferred);
        for (int i = 0; i < LABELS.length; i++) {
            if (LABELS[i].equals(n)) {
                return i;
            }
        }
        return 0;
    }
}
