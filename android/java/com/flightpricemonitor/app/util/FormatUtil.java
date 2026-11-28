package com.flightpricemonitor.app.util;

import java.util.Locale;

/** 共用格式化，避免各处 money() 拷贝漂移。 */
public final class FormatUtil {

    private FormatUtil() {
    }

    public static String money(double v) {
        return v == Math.rint(v)
                ? String.valueOf((long) v)
                : String.format(Locale.CHINA, "%.2f", v);
    }
}
