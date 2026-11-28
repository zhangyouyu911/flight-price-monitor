package com.flightpricemonitor.app.crawl;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 从页面正文兜底解析航班号与票价（新平台 XHR 未对齐时用）。 */
public final class DomOfferParser {

    private static final Pattern FLIGHT_NO = Pattern.compile(
            "([A-Z0-9]{2}\\s?\\d{3,4}|[A-Z]{2}\\d{3,4}|Y\\d{4}|9C\\d{3,4}|HO\\d{3,4})");
    private static final Pattern PRICE = Pattern.compile(
            "(?:¥|￥|\\$)\\s*(\\d{3,5})|(?:^|\\D)(\\d{3,5})\\s*起");

    private DomOfferParser() {
    }

    public static List<Offer> parse(String domText, String defaultAirline) {
        List<Offer> out = new ArrayList<>();
        if (domText == null || domText.isEmpty()) {
            return out;
        }
        String text = domText.replace('\u00A0', ' ');
        Matcher fm = FLIGHT_NO.matcher(text);
        List<String> flights = new ArrayList<>();
        while (fm.find() && flights.size() < 40) {
            String no = fm.group(1).replace(" ", "").toUpperCase();
            if (!flights.contains(no)) {
                flights.add(no);
            }
        }
        Matcher pm = PRICE.matcher(text);
        List<Double> prices = new ArrayList<>();
        while (pm.find() && prices.size() < 40) {
            String raw = pm.group(1) != null ? pm.group(1) : pm.group(2);
            double p = ParseUtil.num(raw);
            if (p >= 100 && p <= 50000) {
                prices.add(p);
            }
        }
        int n = Math.min(Math.max(flights.size(), 1), Math.max(prices.size(), 0));
        if (prices.isEmpty()) {
            return out;
        }
        if (flights.isEmpty()) {
            Offer o = new Offer(prices.get(0));
            o.airline = defaultAirline == null ? "" : defaultAirline;
            o.cabin = "经济舱";
            out.add(o);
            return out;
        }
        for (int i = 0; i < Math.min(flights.size(), prices.size()); i++) {
            Offer o = new Offer(prices.get(i));
            o.flightNo = flights.get(i);
            o.airline = defaultAirline == null ? "" : defaultAirline;
            o.cabin = "经济舱";
            o.fillTripTypeIfEmpty();
            out.add(o);
        }
        if (out.isEmpty() && !prices.isEmpty()) {
            Offer o = new Offer(prices.get(0));
            o.airline = defaultAirline == null ? "" : defaultAirline;
            o.cabin = "经济舱";
            out.add(o);
        }
        return out;
    }
}
