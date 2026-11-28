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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 飞猪：优先 HTTP JSONP（searchow/search.htm，匿名可查），
 * 失败再走 PC 结果页 WebView。旧 MTOP 接口已下线。
 */
public class FliggyAdapter implements PlatformAdapter {

    @Override
    public String key() {
        return "fliggy";
    }

    @Override
    public String label() {
        return "飞猪";
    }

    @Override
    public String userAgent() {
        return WebViewFetcher.DESKTOP_UA;
    }

    @Override
    public List<String> xhrKeys() {
        return Arrays.asList("searchow/search.htm");
    }

    @Override
    public boolean prefersHttp() {
        return true;
    }

    @Override
    public List<Offer> fetchHttp(Config.Leg leg) {
        return com.flightpricemonitor.app.crawl.HttpAltQuery.fromFliggySearch(leg);
    }

    @Override
    public String buildUrl(Config.Leg leg) {
        return "https://sjipiao.fliggy.com/homeow/trip_flight_search.htm?"
                + "depCity=" + leg.fromCode + "&arrCity=" + leg.toCode
                + "&tripType=0&depDate=" + leg.date + "&searchBy=1314";
    }

    @Override
    public String altUserAgent() {
        // 主用桌面 UA；备用改用 Android，部分环境更稳
        return WebViewFetcher.ANDROID_UA;
    }

    @Override
    public List<Offer> parse(List<XhrBridge.Item> captured, String domText, Config.Leg leg) {
        List<Offer> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (XhrBridge.Item it : captured) {
            if (it.url == null || !it.url.contains("searchow/search.htm")) {
                continue;
            }
            JSONObject obj = ParseUtil.loadObject(it.body);
            if (obj == null) {
                continue;
            }
            JSONObject data = obj.optJSONObject("data");
            if (data == null) {
                continue;
            }
            JSONObject nameMap = data.optJSONObject("aircodeNameMap");
            JSONArray flights = data.optJSONArray("flight");
            if (flights == null) {
                continue;
            }
            for (int i = 0; i < flights.length(); i++) {
                JSONObject f = flights.optJSONObject(i);
                if (f == null) {
                    continue;
                }
                Offer o = toOffer(f, nameMap);
                if (o == null || !o.valid()) {
                    continue;
                }
                String dep = ParseUtil.str(f.opt("depTime"));
                if (!dep.isEmpty() && !dep.startsWith(leg.date)) {
                    continue;
                }
                if (seen.add(o.key())) {
                    out.add(o);
                }
            }
        }
        return out;
    }

    private static Offer toOffer(JSONObject f, JSONObject nameMap) {
        JSONObject cabin = f.optJSONObject("cabin");
        if (cabin == null) {
            cabin = new JSONObject();
        }
        double price = ParseUtil.num(cabin.opt("bestPrice"));
        if (price <= 0) {
            price = ParseUtil.num(cabin.opt("price"));
        }
        if (price <= 0) {
            return null;
        }
        Offer o = new Offer(price);
        String code = ParseUtil.str(f.opt("airlineCode"));
        String airline = nameMap == null ? "" : ParseUtil.str(nameMap.opt(code));
        o.airline = airline.isEmpty() ? code : airline;
        o.flightNo = ParseUtil.str(f.opt("flightNo"));
        o.departTime = ParseUtil.timePart(ParseUtil.str(f.opt("depTime")));
        o.arriveTime = ParseUtil.timePart(ParseUtil.str(f.opt("arrTime")));
        o.cabin = ParseUtil.str(cabin.opt("specialType"));
        o.tripType = tripTypeOf(f, o.flightNo);
        fillTransfer(o, f);
        return o;
    }

    private static void fillTransfer(Offer o, JSONObject f) {
        if (o == null || f == null) {
            return;
        }
        JSONArray stops = f.optJSONArray("stopCities");
        if (stops == null) {
            stops = f.optJSONArray("stopCityList");
        }
        if (stops != null && stops.length() > 0) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < stops.length(); i++) {
                String n = ParseUtil.str(stops.opt(i));
                if (n.isEmpty() && stops.opt(i) instanceof JSONObject) {
                    JSONObject jo = stops.optJSONObject(i);
                    n = ParseUtil.str(jo.opt("cityName"));
                    if (n.isEmpty()) {
                        n = ParseUtil.str(jo.opt("name"));
                    }
                }
                if (!n.isEmpty()) {
                    if (sb.length() > 0) {
                        sb.append('/');
                    }
                    sb.append(n);
                }
            }
            o.transferAirports = sb.toString();
        }
        double dur = ParseUtil.num(f.opt("flightTime"));
        if (dur < 0) {
            dur = ParseUtil.num(f.opt("duration"));
        }
        if (dur > 0 && dur < 60) {
            o.durationMin = (int) Math.round(dur * 60);
        } else if (dur >= 60) {
            o.durationMin = (int) dur;
        }
        TripDuration.fillDurationIfEmpty(o);
        TripDuration.normalizeTransfer(o);
    }

    private static String tripTypeOf(JSONObject f, String flightNo) {
        if (f == null) {
            return TripType.inferFromFlightNo(flightNo);
        }
        if (f.has("stopCount") || f.has("stopoverCount")) {
            Object v = f.has("stopCount") ? f.opt("stopCount") : f.opt("stopoverCount");
            return TripType.fromStops((int) ParseUtil.num(v));
        }
        JSONArray stops = f.optJSONArray("stopCities");
        if (stops == null) {
            stops = f.optJSONArray("stopCityList");
        }
        if (stops != null) {
            return TripType.fromStops(stops.length());
        }
        String t = ParseUtil.str(f.opt("flightType"));
        if (t.contains("中转") || t.contains("经停")) {
            return t.contains("直") ? "直飞" : "中转";
        }
        if (t.contains("直")) {
            return "直飞";
        }
        boolean direct = f.optBoolean("direct", f.optBoolean("isDirect", false));
        if (f.has("direct") || f.has("isDirect")) {
            return direct ? "直飞" : "中转";
        }
        return TripType.inferFromFlightNo(flightNo);
    }
}
