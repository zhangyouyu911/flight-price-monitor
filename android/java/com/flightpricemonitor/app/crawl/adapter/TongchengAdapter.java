package com.flightpricemonitor.app.crawl.adapter;

import com.flightpricemonitor.app.crawl.Offer;
import com.flightpricemonitor.app.util.TripDuration;
import com.flightpricemonitor.app.util.TripType;
import com.flightpricemonitor.app.crawl.ParseUtil;
import com.flightpricemonitor.app.crawl.PlatformAdapter;
import com.flightpricemonitor.app.crawl.WebViewFetcher;
import com.flightpricemonitor.app.crawl.XhrBridge;
import com.flightpricemonitor.app.data.Config;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 同程旅行：book1/flights 接口。 */
public class TongchengAdapter implements PlatformAdapter {

    private static final String[] CABIN = {"", "经济舱", "公务舱", "头等舱", "超级经济舱"};

    @Override
    public String key() {
        return "tongcheng";
    }

    @Override
    public String label() {
        return "同程";
    }

    @Override
    public String userAgent() {
        return WebViewFetcher.MOBILE_UA;
    }

    @Override
    public List<String> xhrKeys() {
        return Arrays.asList("flightbffv2/book1/flights");
    }

    @Override
    public String buildUrl(Config.Leg leg) {
        int cabin = com.flightpricemonitor.app.util.CabinClass.tongchengCabin(
                leg == null ? "经济舱" : leg.cabinClass);
        return "https://m.ly.com/ft/touch/book1?date=" + leg.date
                + "&childticket=0,0&an=1&cn=0&baby=0"
                + "&fromCity=" + ParseUtil.encode(leg.fromName)
                + "&toCity=" + ParseUtil.encode(leg.toName)
                + "&fromcitycode=" + leg.fromCode + "&fromCode=" + leg.fromCode
                + "&tocitycode=" + leg.toCode + "&toCode=" + leg.toCode
                + "&acn=" + ParseUtil.encode(leg.toName) + "&dcn=" + ParseUtil.encode(leg.fromName)
                + "&refId=&cabin=" + cabin + "&platcode=518&direct=0&thirdMemberId="
                + "&fPassType=&nametype=0,0&frompage=HOME&outrefid=";
    }

    @Override
    public List<Offer> parse(List<XhrBridge.Item> captured, String domText, Config.Leg leg) {
        List<Offer> out = new ArrayList<>();
        for (XhrBridge.Item it : captured) {
            if (it.url == null || !it.url.contains("flightbffv2/book1/flights")) {
                continue;
            }
            out.addAll(parseBody(it.body));
        }
        return out;
    }

    private static List<Offer> parseBody(String body) {
        List<Offer> out = new ArrayList<>();
        JSONObject obj = ParseUtil.loadObject(body);
        if (obj == null) {
            return out;
        }
        JSONObject data = obj.optJSONObject("data");
        if (data == null) {
            return out;
        }
        JSONArray fl = data.optJSONArray("fl");
        if (fl != null) {
            for (int i = 0; i < fl.length(); i++) {
                JSONObject flt = fl.optJSONObject(i);
                if (flt == null) {
                    continue;
                }
                JSONArray lps = flt.optJSONArray("lps");
                if (lps == null) {
                    continue;
                }
                for (int j = 0; j < lps.length(); j++) {
                    JSONObject policy = lps.optJSONObject(j);
                    if (policy == null || !hasTicket(policy.optJSONArray("brs"))) {
                        continue;
                    }
                    double price = ParseUtil.num(policy.opt("atp"));
                    if (price < 100 || price > 50000) {
                        continue;
                    }
                    Offer o = new Offer(price);
                    o.airline = firstNonEmpty(ParseUtil.str(flt.opt("asn")), ParseUtil.str(flt.opt("ac")));
                    o.flightNo = ParseUtil.str(flt.opt("fn"));
                    o.departTime = ParseUtil.timePart(ParseUtil.str(flt.opt("dst")));
                    o.arriveTime = ParseUtil.timePart(ParseUtil.str(flt.opt("ast")));
                    o.cabin = cabinOf(policy.opt("ccid"));
                    o.tripType = tripTypeOf(flt, o.flightNo);
                    fillTransfer(o, flt);
                    out.add(o);
                }
            }
        }
        double lp = ParseUtil.num(data.opt("lp"));
        if (lp >= 100 && lp <= 50000) {
            Offer base = ParseUtil.lowest(out);
            if (base != null) {
                if (lp < base.price) {
                    Offer adjusted = new Offer(lp);
                    adjusted.airline = base.airline;
                    adjusted.flightNo = base.flightNo;
                    adjusted.departTime = base.departTime;
                    adjusted.arriveTime = base.arriveTime;
                    adjusted.cabin = base.cabin;
                    adjusted.tripType = base.tripType;
                    adjusted.transferAirports = base.transferAirports;
                    adjusted.durationMin = base.durationMin;
                    adjusted.layoverMin = base.layoverMin;
                    out.add(adjusted);
                }
            } else {
                out.add(new Offer(lp));
            }
        }
        return out;
    }

    private static void fillTransfer(Offer o, JSONObject flt) {
        if (o == null || flt == null) {
            return;
        }
        String stop = ParseUtil.str(flt.opt("scn"));
        if (stop.isEmpty()) {
            stop = ParseUtil.str(flt.opt("scity"));
        }
        if (stop.isEmpty()) {
            stop = ParseUtil.str(flt.opt("tn"));
            if (stop.contains("直")) {
                stop = "";
            }
        }
        o.transferAirports = stop;
        double dur = ParseUtil.num(flt.opt("tt"));
        if (dur < 0) {
            dur = ParseUtil.num(flt.opt("ft"));
        }
        if (dur > 0 && dur < 60) {
            o.durationMin = (int) Math.round(dur * 60);
        } else if (dur >= 60) {
            o.durationMin = (int) dur;
        }
        TripDuration.fillDurationIfEmpty(o);
        TripDuration.normalizeTransfer(o);
    }

    private static boolean hasTicket(JSONArray brs) {
        if (brs == null || brs.length() == 0) {
            return true;
        }
        for (int i = 0; i < brs.length(); i++) {
            JSONObject b = brs.optJSONObject(i);
            if (b == null) {
                continue;
            }
            Object al = b.opt("al");
            if (al == null || al == JSONObject.NULL) {
                return true;
            }
            double v = ParseUtil.num(al);
            if (v < 0 || v != 0) {
                return true;
            }
        }
        return false;
    }

    private static String cabinOf(Object ccid) {
        double v = ParseUtil.num(ccid);
        int idx = (int) v;
        if (idx >= 1 && idx < CABIN.length) {
            return CABIN[idx];
        }
        return ccid == null || ccid == JSONObject.NULL ? "" : "舱位" + ccid;
    }

    private static String tripTypeOf(JSONObject flt, String flightNo) {
        if (flt == null) {
            return TripType.inferFromFlightNo(flightNo);
        }
        if (flt.has("sc") || flt.has("stc") || flt.has("stop")) {
            Object v = flt.has("sc") ? flt.opt("sc") : (flt.has("stc") ? flt.opt("stc") : flt.opt("stop"));
            int stops = (int) ParseUtil.num(v);
            if (stops >= 0) {
                return TripType.fromStops(stops);
            }
        }
        String tn = ParseUtil.str(flt.opt("tn"));
        if (tn.contains("中转") || tn.contains("经停")) {
            return "中转";
        }
        if (tn.contains("直")) {
            return "直飞";
        }
        return TripType.firstNonEmpty(TripType.inferFromFlightNo(flightNo), "直飞");
    }

    private static String firstNonEmpty(String a, String b) {
        return a != null && !a.isEmpty() ? a : (b == null ? "" : b);
    }
}
