package com.flightpricemonitor.app.util;

import com.flightpricemonitor.app.data.Config;
import com.flightpricemonitor.app.data.FlightPrice;

/**
 * 机建 / 燃油：OTA 列表价多为票面价。
 * 抓取时把标准机建/燃油写入数据库；勾选后展示总价=票价+费用，取消勾选只显示票价。
 */
public final class FeeUtil {

    public static final double DEFAULT_AIRPORT = 50;
    public static final double DEFAULT_FUEL = 20;

    private FeeUtil() {
    }

    public static boolean enabled(Config config) {
        return config != null && config.includeAirportFuel;
    }

    public static double airportFee(Config config) {
        return DEFAULT_AIRPORT;
    }

    public static double fuelFee(Config config) {
        return DEFAULT_FUEL;
    }

    /** 单条报价记录上的机建（库中无值则用标准 50）。 */
    public static double airportOf(FlightPrice p) {
        if (p != null && p.airportFee > 0) {
            return p.airportFee;
        }
        return DEFAULT_AIRPORT;
    }

    /** 单条报价记录上的燃油（库中无值则用标准 20）。 */
    public static double fuelOf(FlightPrice p) {
        if (p != null && p.fuelFee > 0) {
            return p.fuelFee;
        }
        return DEFAULT_FUEL;
    }

    /** 单航段机建+燃油合计（勾选才计入）。 */
    public static double feesPerSegment(Config config) {
        if (!enabled(config)) {
            return 0;
        }
        return airportFee(config) + fuelFee(config);
    }

    public static double feesOf(Config config, FlightPrice p) {
        if (!enabled(config) || p == null) {
            return 0;
        }
        return airportOf(p) + fuelOf(p);
    }

    public static double total(Config config, double ticketPrice, int segments) {
        if (ticketPrice < 0) {
            return ticketPrice;
        }
        int seg = Math.max(1, segments);
        return ticketPrice + feesPerSegment(config) * seg;
    }

    /** 勾选：票价+库中机建燃油；不勾选：仅票价。 */
    public static double totalOf(Config config, FlightPrice p) {
        if (p == null) {
            return 0;
        }
        return p.price + feesOf(config, p);
    }

    /** 主价格文案：未勾选=票价；勾选=含机建燃油总价。 */
    public static String priceText(Config config, double ticketPrice) {
        return priceText(config, ticketPrice, 1);
    }

    public static String priceText(Config config, double ticketPrice, int segments) {
        return "¥" + FormatUtil.money(total(config, ticketPrice, segments));
    }

    public static String priceText(Config config, FlightPrice p) {
        if (p == null) {
            return "¥0";
        }
        return "¥" + FormatUtil.money(totalOf(config, p));
    }

    /** 列表副文案：勾选时注明机建/燃油及票面价。 */
    public static String listNote(Config config, double ticketPrice) {
        return listNote(config, ticketPrice, 1);
    }

    public static String listNote(Config config, double ticketPrice, int segments) {
        if (!enabled(config)) {
            return "";
        }
        int seg = Math.max(1, segments);
        double ap = airportFee(config) * seg;
        double fl = fuelFee(config) * seg;
        StringBuilder sb = new StringBuilder();
        sb.append("含机建¥").append(FormatUtil.money(ap))
                .append("+燃油¥").append(FormatUtil.money(fl));
        sb.append("（票价¥").append(FormatUtil.money(ticketPrice)).append("）");
        if (seg > 1) {
            sb.append(" · ").append(seg).append("航段");
        }
        return sb.toString();
    }

    public static String listNote(Config config, FlightPrice p) {
        if (!enabled(config) || p == null) {
            return "";
        }
        double ap = airportOf(p);
        double fl = fuelOf(p);
        return "含机建¥" + FormatUtil.money(ap)
                + "+燃油¥" + FormatUtil.money(fl)
                + "（票价¥" + FormatUtil.money(p.price) + "）";
    }

    /** 详情里的完整分项。 */
    public static String detailBlock(Config config, double ticketPrice, int segments) {
        if (!enabled(config)) {
            return "¥" + FormatUtil.money(ticketPrice) + "（未含机建燃油）";
        }
        int seg = Math.max(1, segments);
        double ap = airportFee(config) * seg;
        double fl = fuelFee(config) * seg;
        double sum = ticketPrice + ap + fl;
        return "总价 ¥" + FormatUtil.money(sum)
                + "\n票价 ¥" + FormatUtil.money(ticketPrice)
                + "\n机建 ¥" + FormatUtil.money(ap)
                + "\n燃油 ¥" + FormatUtil.money(fl)
                + (seg > 1 ? "\n（按 " + seg + " 个航段计）" : "");
    }

    public static String feeHint(Config config) {
        if (!enabled(config)) {
            return "";
        }
        return "机建¥" + FormatUtil.money(airportFee(config))
                + " + 燃油¥" + FormatUtil.money(fuelFee(config)) + " / 航段";
    }

    /** 抓取入库时写入的标准机建/燃油。 */
    public static void fillStoredFees(FlightPrice p) {
        if (p == null) {
            return;
        }
        if (p.airportFee <= 0) {
            p.airportFee = DEFAULT_AIRPORT;
        }
        if (p.fuelFee <= 0) {
            p.fuelFee = DEFAULT_FUEL;
        }
    }
}
