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
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 去哪儿：touchInnerList 接口 + 页面文本兜底。 */
public class QunarAdapter implements PlatformAdapter {

    private static final String[] CABIN = {"", "经济舱", "公务舱", "头等舱"};

    @Override
    public String key() {
        return "qunar";
    }

    @Override
    public String label() {
        return "去哪儿";
    }

    @Override
    public String userAgent() {
        return WebViewFetcher.ANDROID_UA;
    }

    @Override
    public List<String> xhrKeys() {
        return Arrays.asList("touchInnerList");
    }

    @Override
    public List<String> preferredXhrKeys() {
        // 避免被先返回的空包/筛选包提前结束，等真正的 touchInnerList
        return Arrays.asList("touchInnerList");
    }

    @Override
    public long waitMs() {
        return 12000L;
    }

    @Override
    public boolean tryAltOnFail() {
        // PC 页同样依赖 touchInnerList，限流时再开白费时间
        return false;
    }

    @Override
    public String buildUrl(Config.Leg leg) {
        int cabinType = com.flightpricemonitor.app.util.CabinClass.qunarCabinType(
                leg == null ? "经济舱" : leg.cabinClass);
        return "https://touch.qunar.com/ncs/page/flightlist"
                + "?depCity=" + ParseUtil.encode(leg.fromName)
                + "&arrCity=" + ParseUtil.encode(leg.toName)
                + "&goDate=" + leg.date
                + "&from=touch_index_search&child=0&baby=0&cabinType=" + cabinType;
    }

    @Override
    public String buildAltUrl(Config.Leg leg) {
        // 桌面搜索页：与 touch H5 不同入口
        return "https://flight.qunar.com/site/oneway_list.htm"
                + "?searchDepartureAirport=" + ParseUtil.encode(leg.fromName)
                + "&searchArrivalAirport=" + ParseUtil.encode(leg.toName)
                + "&searchDepartureTime=" + leg.date
                + "&searchArrivalTime=" + leg.date
                + "&nextNDays=0&startSearch=true&fromCode=" + leg.fromCode
                + "&toCode=" + leg.toCode + "&from=flight_dom_search";
    }

    @Override
    public String altUserAgent() {
        return WebViewFetcher.DESKTOP_UA;
    }

    @Override
    public List<Offer> parse(List<XhrBridge.Item> captured, String domText, Config.Leg leg) {
        List<Offer> out = new ArrayList<>();
        // 页面可能先后发起多次 touchInnerList（推荐航线/筛选等），优先取带航班明细的一次
        for (XhrBridge.Item it : captured) {
            if (it.url == null || !it.url.contains("touchInnerList")) {
                continue;
            }
            List<Offer> cur = parseBody(it.body);
            if (detailCount(cur) > detailCount(out)
                    || (detailCount(cur) == detailCount(out) && cur.size() > out.size())) {
                out = cur;
            }
        }
        List<Offer> dom = (domText == null || domText.isEmpty())
                ? new ArrayList<>() : parseDom(domText);
        if (out.isEmpty()) {
            out.addAll(dom);
        } else {
            enrichFromDom(out, dom);
        }
        return out;
    }

    private static int detailCount(List<Offer> offers) {
        int n = 0;
        for (Offer o : offers) {
            if (!o.flightNo.isEmpty()) {
                n++;
            }
        }
        return n;
    }

    /** 接口响应缺航班明细时，用同页渲染文本补全最低价航班的航班号/时刻。 */
    private static void enrichFromDom(List<Offer> offers, List<Offer> dom) {
        if (dom.isEmpty()) {
            return;
        }
        Offer best = offers.get(0);
        for (Offer o : offers) {
            if (o.price < best.price) {
                best = o;
            }
        }
        if (!best.flightNo.isEmpty()) {
            return;
        }
        Offer pick = null;
        for (Offer d : dom) {
            if (d.flightNo.isEmpty()) {
                continue;
            }
            if (pick == null || Math.abs(d.price - best.price) < Math.abs(pick.price - best.price)) {
                pick = d;
            }
        }
        if (pick == null) {
            return;
        }
        best.flightNo = pick.flightNo;
        best.airline = pick.airline;
        best.departTime = pick.departTime;
        best.arriveTime = pick.arriveTime;
        best.cabin = pick.cabin;
        if (pick.tripType != null && !pick.tripType.isEmpty()) {
            best.tripType = pick.tripType;
        } else {
            best.fillTripTypeIfEmpty();
        }
    }

    private static List<Offer> parseBody(String body) {
        List<Offer> out = new ArrayList<>();
        JSONObject obj = ParseUtil.loadObject(body);
        JSONObject data = null;
        if (obj != null) {
            // JS 侧压缩包：{ qunar_slim: [ {minPrice,code,binfo,cabin} ] }
            JSONArray slim = obj.optJSONArray("qunar_slim");
            if (slim != null && slim.length() > 0) {
                for (int i = 0; i < slim.length(); i++) {
                    Offer o = fromSlim(slim.optJSONObject(i));
                    if (o != null) {
                        out.add(o);
                    }
                }
                if (!out.isEmpty()) {
                    return out;
                }
            }
            Object dataObj = obj.opt("data");
            if (dataObj instanceof JSONObject) {
                data = (JSONObject) dataObj;
            } else if (dataObj instanceof String) {
                data = ParseUtil.loadObject((String) dataObj);
            }
            if (data != null) {
                scan(data, out);
                if (out.isEmpty()) {
                    double mp = ParseUtil.num(data.opt("minPrice"));
                    if (mp >= 100 && mp <= 50000) {
                        out.add(new Offer(mp));
                    }
                }
            }
        }
        boolean hasDetail = false;
        for (Offer o : out) {
            if (!o.flightNo.isEmpty()) {
                hasDetail = true;
                break;
            }
        }
        // data 字符串常被前端混淆/截断，结构化解析拿不到明细时按片段正则补全
        if (!hasDetail) {
            List<Offer> regex = regexOffers(body);
            if (!regex.isEmpty()) {
                out = regex;
            }
        }
        if (out.isEmpty()) {
            for (double p : regexPrices(body)) {
                out.add(new Offer(p));
            }
        }
        mergeDetail(out);
        return out;
    }

    /** 最低价条目若缺航班明细，用同批带明细的航班补全（保留最低价）。 */
    private static void mergeDetail(List<Offer> offers) {
        if (offers.isEmpty()) {
            return;
        }
        Offer best = offers.get(0);
        for (Offer o : offers) {
            if (o.price < best.price) {
                best = o;
            }
        }
        if (!best.flightNo.isEmpty()) {
            return;
        }
        Offer detailed = null;
        for (Offer o : offers) {
            if (o.flightNo.isEmpty()) {
                continue;
            }
            if (detailed == null || o.price < detailed.price) {
                detailed = o;
            }
        }
        if (detailed == null) {
            return;
        }
        best.flightNo = detailed.flightNo;
        best.airline = detailed.airline;
        best.departTime = detailed.departTime;
        best.arriveTime = detailed.arriveTime;
        best.cabin = detailed.cabin;
        if (detailed.tripType != null && !detailed.tripType.isEmpty()) {
            best.tripType = detailed.tripType;
        } else {
            best.fillTripTypeIfEmpty();
        }
    }

    private static final String Q = "\\\\{0,6}\"";
    private static final Pattern P_CODE = Pattern.compile(
            Q + "code" + Q + "\\s*:\\s*" + Q + "([A-Z0-9]{2}\\d{3,4})");
    private static final Pattern P_DEP = Pattern.compile(
            Q + "depTime" + Q + "\\s*:\\s*" + Q + "(\\d{2}:\\d{2})");
    private static final Pattern P_ARR = Pattern.compile(
            Q + "arrTime" + Q + "\\s*:\\s*" + Q + "(\\d{2}:\\d{2})");
    private static final Pattern P_GO = Pattern.compile(
            Q + "goTime" + Q + "\\s*:\\s*" + Q + "(\\d{2}:\\d{2})");
    private static final Pattern P_NAME = Pattern.compile(
            Q + "name" + Q + "\\s*:\\s*\\[\\s*" + Q + "([^\"\\\\]+)");
    private static final Pattern P_DEGREE = Pattern.compile(
            Q + "cabinDegree" + Q + "\\s*:\\s*" + Q + "([A-Z])");
    private static final Pattern P_ECON = Pattern.compile(
            Q + "economyClassMinPrice" + Q + "\\s*:\\s*\"?(\\d+)");
    private static final Pattern P_BIZ = Pattern.compile(
            Q + "businessClassMinPrice" + Q + "\\s*:\\s*\"?(\\d+)");
    private static final Pattern P_MIN = Pattern.compile(
            Q + "minPrice" + Q + "\\s*:\\s*\"?(\\d{3,5})");
    private static final Pattern P_DUR = Pattern.compile(
            Q + "totalDuration" + Q + "\\s*:\\s*" + Q + "(\\d+)时(\\d+)分");

    /** 从被截断或插入干扰内容的响应文本中，以 minPrice 为锚点回溯 binfo 片段提取航班明细。 */
    private static List<Offer> regexOffers(String text) {
        List<Offer> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        Map<String, Offer> merged = new LinkedHashMap<>();
        Matcher mm = P_MIN.matcher(text);
        while (mm.find()) {
            double price;
            try {
                price = Double.parseDouble(mm.group(1));
            } catch (Exception e) {
                continue;
            }
            if (price < 100 || price > 50000) {
                continue;
            }
            int binStart = text.lastIndexOf("binfo", mm.start());
            String seg;
            if (binStart != -1) {
                seg = text.substring(Math.max(0, binStart - 10), mm.start());
                if (seg.length() > 2500) {
                    seg = seg.substring(seg.length() - 2500);
                }
            } else {
                seg = text.substring(Math.max(0, mm.start() - 2000), mm.start());
            }
            String tail = text.substring(mm.start(),
                    Math.min(text.length(), mm.start() + 1000));

            String flightNo = first(P_CODE, seg);
            String dep = first(P_DEP, seg);
            if (dep.isEmpty()) {
                dep = first(P_GO, tail);
            }
            String arr = first(P_ARR, seg);
            String airline = first(P_NAME, seg);
            if (airline.endsWith(flightNo) && !flightNo.isEmpty()) {
                airline = airline.substring(0, airline.length() - flightNo.length()).trim();
            }
            if (arr.isEmpty() && !dep.isEmpty()) {
                Matcher dm = P_DUR.matcher(seg);
                if (dm.find()) {
                    try {
                        arr = addMinutes(dep, Integer.parseInt(dm.group(1)) * 60
                                + Integer.parseInt(dm.group(2)));
                    } catch (Exception ignored) {
                    }
                }
            }
            String degree = first(P_DEGREE, seg);
            String cabin = "";
            if ("P".equals(degree)) {
                cabin = "经济舱";
            } else if ("C".equals(degree)) {
                cabin = "公务舱";
            } else if ("F".equals(degree)) {
                cabin = "头等舱";
            }
            if (cabin.isEmpty()) {
                Matcher econ = P_ECON.matcher(tail);
                Matcher biz = P_BIZ.matcher(tail);
                if (econ.find() && Math.abs(Double.parseDouble(econ.group(1)) - price) < 0.01) {
                    cabin = "经济舱";
                } else if (biz.find() && Math.abs(Double.parseDouble(biz.group(1)) - price) < 0.01) {
                    cabin = "公务舱";
                }
            }

            String key = flightNo + "|" + (long) price;
            Offer cur = merged.get(key);
            if (cur == null) {
                cur = new Offer(price);
                cur.flightNo = flightNo;
                cur.airline = airline;
                cur.departTime = dep;
                cur.arriveTime = arr;
                cur.cabin = cabin;
                merged.put(key, cur);
                out.add(cur);
            } else {
                if (cur.airline.isEmpty()) {
                    cur.airline = airline;
                }
                if (cur.departTime.isEmpty()) {
                    cur.departTime = dep;
                }
                if (cur.arriveTime.isEmpty()) {
                    cur.arriveTime = arr;
                }
                if (cur.cabin.isEmpty()) {
                    cur.cabin = cabin;
                }
            }
        }
        return out;
    }

    private static String first(Pattern p, String text) {
        Matcher m = p.matcher(text);
        return m.find() ? m.group(1) : "";
    }

    private static String addMinutes(String hhmm, int minutes) {
        try {
            String[] parts = hhmm.split(":");
            int total = (Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1])
                    + minutes) % (24 * 60);
            return String.format(Locale.US, "%02d:%02d", total / 60, total % 60);
        } catch (Exception e) {
            return "";
        }
    }

    /** 解析 JS 压缩后的单条报价。 */
    private static Offer fromSlim(JSONObject jo) {
        if (jo == null) {
            return null;
        }
        double price = ParseUtil.num(jo.opt("minPrice"));
        if (price < 100 || price > 50000) {
            return null;
        }
        JSONObject b = jo.optJSONObject("binfo");
        if (b == null) {
            b = new JSONObject();
        }
        Offer o = new Offer(price);
        o.flightNo = ParseUtil.str(jo.opt("code"));
        String airline = name0(b.opt("name"));
        if (!airline.isEmpty() && !o.flightNo.isEmpty() && airline.endsWith(o.flightNo)) {
            airline = airline.substring(0, airline.length() - o.flightNo.length()).trim();
        }
        o.airline = airline.replace("\n", " ").trim();
        o.departTime = ParseUtil.timePart(ParseUtil.str(b.opt("depTime")));
        o.arriveTime = ParseUtil.timePart(ParseUtil.str(b.opt("arrTime")));
        String cabin = ParseUtil.str(jo.opt("cabin"));
        o.cabin = cabin.isEmpty()
                ? cabinOf(ParseUtil.str(b.opt("cabinDegree")), jo, price)
                : cabin;
        o.tripType = tripTypeOf(jo, b, o.flightNo);
        fillTransfer(o, jo, b);
        return o;
    }

    private static void fillTransfer(Offer o, JSONObject jo, JSONObject b) {
        if (o == null) {
            return;
        }
        String stops = joinNames(b != null ? b.opt("stops") : null);
        if (stops.isEmpty() && b != null) {
            stops = joinNames(b.opt("stopCities"));
        }
        if (stops.isEmpty() && jo != null) {
            stops = joinNames(jo.opt("stops"));
        }
        if (stops.isEmpty() && b != null) {
            stops = ParseUtil.str(b.opt("stopCity"));
            if (stops.isEmpty()) {
                stops = ParseUtil.str(b.opt("transCity"));
            }
        }
        o.transferAirports = stops;
        double flightTime = ParseUtil.num(b != null ? b.opt("flightTime") : null);
        if (flightTime < 0 && jo != null) {
            flightTime = ParseUtil.num(jo.opt("duration"));
        }
        if (flightTime > 0 && flightTime < 60) {
            // 有的接口用小时
            o.durationMin = (int) Math.round(flightTime * 60);
        } else if (flightTime >= 60) {
            o.durationMin = (int) flightTime;
        }
        double cross = ParseUtil.num(b != null ? b.opt("crossTime") : null);
        if (cross < 0 && b != null) {
            cross = ParseUtil.num(b.opt("stopTime"));
        }
        if (cross > 0 && cross < 60) {
            o.layoverMin = (int) Math.round(cross * 60);
        } else if (cross >= 60) {
            o.layoverMin = (int) cross;
        }
        TripDuration.fillDurationIfEmpty(o);
        TripDuration.normalizeTransfer(o);
    }

    private static String joinNames(Object raw) {
        if (raw instanceof JSONArray) {
            JSONArray a = (JSONArray) raw;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < a.length(); i++) {
                String n = ParseUtil.str(a.opt(i));
                if (n.isEmpty() && a.opt(i) instanceof JSONObject) {
                    JSONObject jo = a.optJSONObject(i);
                    n = ParseUtil.str(jo.opt("name"));
                    if (n.isEmpty()) {
                        n = ParseUtil.str(jo.opt("city"));
                    }
                    if (n.isEmpty()) {
                        n = ParseUtil.str(jo.opt("airport"));
                    }
                }
                if (n.endsWith("国际机场")) {
                    n = n.substring(0, n.length() - 4);
                } else if (n.endsWith("机场")) {
                    n = n.substring(0, n.length() - 2);
                }
                if (!n.isEmpty()) {
                    if (sb.length() > 0) {
                        sb.append('/');
                    }
                    sb.append(n);
                }
            }
            return sb.toString();
        }
        return ParseUtil.str(raw);
    }

    private static void scan(Object node, List<Offer> out) {
        if (node instanceof JSONObject) {
            JSONObject jo = (JSONObject) node;
            double price = ParseUtil.num(jo.opt("minPrice"));
            if (price >= 100 && price <= 50000) {
                JSONObject b = jo.optJSONObject("binfo");
                if (b == null) {
                    b = jo.optJSONObject("binfo1");
                }
                if (b == null) {
                    b = new JSONObject();
                }
                Offer o = new Offer(price);
                String flightNo = ParseUtil.str(jo.opt("code"));
                if (flightNo.isEmpty()) {
                    flightNo = ParseUtil.str(jo.opt("flightKey"));
                }
                o.flightNo = flightNo;
                String airline = ParseUtil.str(b.opt("carrierSimpleName"));
                if (airline.isEmpty()) {
                    airline = name0(b.opt("name"));
                    if (!airline.isEmpty() && !flightNo.isEmpty() && airline.endsWith(flightNo)) {
                        airline = airline.substring(0, airline.length() - flightNo.length()).trim();
                    }
                }
                if (airline.isEmpty()) {
                    airline = ParseUtil.str(jo.opt("mixFlightName"));
                }
                o.airline = airline.replace("\n", " ").trim();
                o.departTime = ParseUtil.timePart(ParseUtil.str(b.opt("depTime")));
                o.arriveTime = ParseUtil.timePart(ParseUtil.str(b.opt("arrTime")));
                o.cabin = cabinOf(ParseUtil.str(b.opt("cabinDegree")), jo, price);
                o.tripType = tripTypeOf(jo, b, o.flightNo);
                fillTransfer(o, jo, b);
                out.add(o);
            }
            Iterator<String> it = jo.keys();
            while (it.hasNext()) {
                Object v = jo.opt(it.next());
                if (v instanceof JSONObject || v instanceof JSONArray) {
                    scan(v, out);
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                Object v = arr.opt(i);
                if (v instanceof JSONObject || v instanceof JSONArray) {
                    scan(v, out);
                }
            }
        }
    }

    private static String name0(Object names) {
        if (names instanceof JSONArray) {
            JSONArray a = (JSONArray) names;
            return a.length() > 0 ? ParseUtil.str(a.opt(0)) : "";
        }
        return ParseUtil.str(names);
    }

    private static String tripTypeOf(JSONObject jo, JSONObject binfo, String flightNo) {
        JSONObject src = binfo != null ? binfo : jo;
        if (src != null) {
            if (src.has("stop") || src.has("stops") || src.has("stopCount")) {
                Object v = src.has("stop") ? src.opt("stop")
                        : (src.has("stops") ? src.opt("stops") : src.opt("stopCount"));
                return TripType.fromStops((int) ParseUtil.num(v));
            }
            String tip = ParseUtil.str(src.opt("tips"));
            if (tip.isEmpty()) {
                tip = ParseUtil.str(src.opt("flightType"));
            }
            if (tip.contains("中转") || tip.contains("经停")) {
                return "中转";
            }
            if (tip.contains("直飞") || tip.contains("直达")) {
                return "直飞";
            }
        }
        if (jo != null && jo.optBoolean("trans", false)) {
            return "中转";
        }
        return TripType.firstNonEmpty(TripType.inferFromFlightNo(flightNo), "直飞");
    }

    private static String cabinOf(String degree, JSONObject jo, double price) {
        if ("P".equals(degree)) {
            return "经济舱";
        }
        if ("C".equals(degree)) {
            return "公务舱";
        }
        if ("F".equals(degree)) {
            return "头等舱";
        }
        Object raw = jo.opt("extparams");
        JSONObject ext = null;
        if (raw instanceof JSONObject) {
            ext = (JSONObject) raw;
        } else if (raw instanceof String) {
            ext = ParseUtil.loadObject((String) raw);
        }
        if (ext != null) {
            double biz = ParseUtil.num(ext.opt("businessClassMinPrice"));
            double econ = ParseUtil.num(ext.opt("economyClassMinPrice"));
            if (biz >= 0 && biz == price) {
                return "公务舱";
            }
            if (econ >= 0 && econ == price) {
                return "经济舱";
            }
        }
        return "";
    }

    private static List<Double> regexPrices(String body) {
        List<Double> out = new ArrayList<>();
        if (body == null) {
            return out;
        }
        Pattern p = Pattern.compile("minPrice\\\\{0,6}\"\\s*:\\s*\\\\{0,6}\"?(\\d{3,5})");
        Matcher m = p.matcher(body);
        while (m.find()) {
            try {
                double v = Double.parseDouble(m.group(1));
                if (v >= 100 && v <= 50000) {
                    out.add(v);
                }
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    /** 页面渲染文本兜底：时间 / 航班号 / 价格逐行识别。 */
    private static List<Offer> parseDom(String text) {
        List<Offer> out = new ArrayList<>();
        String[] rawLines = text.split("\\r?\\n");
        List<String> lines = new ArrayList<>();
        for (String line : rawLines) {
            if (line != null && !line.trim().isEmpty()) {
                lines.add(line.trim());
            }
        }
        Pattern timeRe = Pattern.compile("^(\\d{2}:\\d{2})$");
        Pattern priceRe = Pattern.compile("^[¥￥]?\\s*(\\d{2,5})$");
        Pattern flightRe = Pattern.compile(
                "^(?<air>[\\u4e00-\\u9fa5A-Za-z｜|·\\s]+?)(?<code>[A-Z0-9]{2}\\d{3,4})(?:\\s|$)");
        for (int i = 0; i < lines.size(); i++) {
            Matcher fm = flightRe.matcher(lines.get(i));
            if (!fm.find()) {
                continue;
            }
            List<String> times = new ArrayList<>();
            for (int j = i - 1; j >= 0 && j > i - 9; j--) {
                if (flightRe.matcher(lines.get(j)).find()) {
                    break;
                }
                Matcher tm = timeRe.matcher(lines.get(j));
                if (tm.find()) {
                    times.add(tm.group(1));
                }
                if (times.size() == 2) {
                    break;
                }
            }
            if (times.size() < 2) {
                continue;
            }
            double price = -1;
            for (int j = i + 1; j < lines.size() && j < i + 4; j++) {
                Matcher pm = priceRe.matcher(lines.get(j));
                if (pm.find()) {
                    try {
                        price = Double.parseDouble(pm.group(1));
                    } catch (Exception ignored) {
                    }
                    break;
                }
            }
            if (price < 100 || price > 50000) {
                continue;
            }
            Offer o = new Offer(price);
            o.airline = fm.group("air").trim();
            o.flightNo = fm.group("code");
            o.departTime = times.get(1);
            o.arriveTime = times.get(0);
            o.cabin = "经济舱";
            out.add(o);
        }
        return out;
    }
}
