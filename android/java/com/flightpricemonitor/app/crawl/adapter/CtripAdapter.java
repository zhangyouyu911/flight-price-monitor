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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 携程：优先航班列表（含航班号/时刻），低价日历与 DOM 文本兜底。
 * 列表接口字段：fltitem[].mutilstn[].basinfo.flgno / dateinfo.ddate|adate。
 */
public class CtripAdapter implements PlatformAdapter {

    private static final Pattern DOM_FLIGHT = Pattern.compile(
            "([A-Z0-9]{2}\\d{3,4})[^\\n]{0,48}?(\\d{1,2}:\\d{2})[^\\n]{0,24}?(\\d{1,2}:\\d{2})[^\\n]{0,48}?¥\\s*(\\d{3,5})",
            Pattern.CASE_INSENSITIVE);

    @Override
    public String key() {
        return "ctrip";
    }

    @Override
    public String label() {
        return "携程";
    }

    @Override
    public String userAgent() {
        // 使用 Android Chrome UA：iPhone Safari UA + Chromium WebView 可能返回 430 或空页面
        // 空串则抓取器改用 WebSettings.getDefaultUserAgent()
        return WebViewFetcher.SYSTEM_UA;
    }

    @Override
    public List<String> xhrKeys() {
        return Arrays.asList("flightListSearchForH5", "FlightIntlAndInlandLowestPriceSearch");
    }

    @Override
    public List<String> preferredXhrKeys() {
        // 日历会先返回；必须等列表，否则只有价格没有航班信息
        return Arrays.asList("flightListSearchForH5");
    }

    @Override
    public long waitMs() {
        return 9000L;
    }

    @Override
    public String buildUrl(Config.Leg leg) {
        return "https://m.ctrip.com/html5/flight/taro/first?from=inner&tripType=ONE_WAY"
                + "&dcity=" + leg.fromCode + "&dcityName=" + ParseUtil.encode(leg.fromName)
                + "&acity=" + leg.toCode + "&acityName=" + ParseUtil.encode(leg.toName)
                + "&ddate=" + leg.date;
    }

    @Override
    public String buildAltUrl(Config.Leg leg) {
        // 桌面列表页：与 H5 不同入口，部分环境下更易拿到报价数据
        String from = leg.fromCode == null ? "" : leg.fromCode.toLowerCase();
        String to = leg.toCode == null ? "" : leg.toCode.toLowerCase();
        return "https://flights.ctrip.com/online/list/oneway-" + from + "-" + to
                + "?depdate=" + leg.date + "&cabin=y_s&adult=1&child=0&infant=0";
    }

    @Override
    public String altUserAgent() {
        return WebViewFetcher.DESKTOP_UA;
    }

    @Override
    public List<Offer> parse(List<XhrBridge.Item> captured, String domText, Config.Leg leg) {
        List<Offer> list = new ArrayList<>();
        for (XhrBridge.Item it : captured) {
            if (it.url == null || !it.url.contains("flightListSearchForH5")) {
                continue;
            }
            if (isBlocked(it.body)) {
                continue;
            }
            list.addAll(parseList(it.body));
        }
        if (!list.isEmpty()) {
            return dedupe(list);
        }

        List<Offer> fromDom = parseDom(domText);
        if (!fromDom.isEmpty()) {
            return dedupe(fromDom);
        }

        List<Offer> calendar = new ArrayList<>();
        for (XhrBridge.Item it : captured) {
            if (it.url != null && it.url.contains("FlightIntlAndInlandLowestPriceSearch")) {
                calendar.addAll(parseCalendar(it.body, leg.date));
            }
        }
        return calendar;
    }

    private static boolean isBlocked(String body) {
        if (body == null || body.isEmpty()) {
            return true;
        }
        String s = body.toLowerCase();
        if (s.contains("whaleguard") || s.contains("\"ack\":\"failure\"")
                || (body.length() < 80 && s.contains("block"))) {
            return true;
        }
        // 无航班列表的短错误包（如 430/431 等限制响应）视为无效
        return body.length() < 500 && !body.contains("fltitem") && !body.contains("flgno");
    }

    private static List<Offer> parseList(String body) {
        List<Offer> out = new ArrayList<>();
        JSONObject obj = ParseUtil.loadObject(body);
        if (obj == null) {
            return regexFallback(body);
        }
        // JS 侧压缩后的报价（避免 JavascriptInterface 大包截断）
        JSONArray slim = obj.optJSONArray("fltitem_slim");
        if (slim != null && slim.length() > 0) {
            for (int i = 0; i < slim.length(); i++) {
                JSONObject row = slim.optJSONObject(i);
                if (row == null) {
                    continue;
                }
                double price = ParseUtil.num(row.opt("tprice"));
                Object q = row.opt("quantity");
                boolean ticket = q != null && q != JSONObject.NULL;
                if (ticket) {
                    double qd = ParseUtil.num(q);
                    ticket = qd < 0 || qd > 0;
                }
                if (!ticket || price < 100 || price > 50000) {
                    continue;
                }
                Offer o = new Offer(price);
                o.flightNo = ParseUtil.str(row.opt("flgno"));
                o.airline = ParseUtil.str(row.opt("air"));
                o.departTime = ParseUtil.timePart(ParseUtil.str(row.opt("ddate")));
                o.arriveTime = ParseUtil.timePart(ParseUtil.str(row.opt("adate")));
                o.cabin = normalizeCabin(ParseUtil.str(row.opt("cabin")));
                int segs = (int) ParseUtil.num(row.opt("segs"));
                if (segs <= 0) {
                    segs = (int) ParseUtil.num(row.opt("stops")) + 1;
                }
                o.tripType = TripType.firstNonEmpty(
                        ParseUtil.str(row.opt("trip")),
                        segs > 0 ? TripType.fromSegments(segs) : "",
                        TripType.inferFromFlightNo(o.flightNo));
                o.transferAirports = ParseUtil.str(row.opt("stops"));
                o.durationMin = (int) ParseUtil.num(row.opt("dur"));
                o.layoverMin = (int) ParseUtil.num(row.opt("lay"));
                o.legDurations = ParseUtil.str(row.opt("legs"));
                if (o.durationMin < 0) {
                    o.durationMin = 0;
                }
                if (o.layoverMin < 0) {
                    o.layoverMin = 0;
                }
                // slim 里 adate 可能是末段到达
                String lastArr = ParseUtil.str(row.opt("ladate"));
                if (!lastArr.isEmpty()) {
                    o.arriveTime = ParseUtil.timePart(lastArr);
                }
                String multiNo = ParseUtil.str(row.opt("flgnos"));
                if (!multiNo.isEmpty()) {
                    o.flightNo = multiNo;
                }
                TripDuration.fillDurationIfEmpty(o);
                TripDuration.normalizeTransfer(o);
                out.add(o);
            }
            if (!out.isEmpty()) {
                return out;
            }
        }
        JSONArray flts = obj.optJSONArray("fltitem");
        if (flts == null) {
            // 有时包在 data / flightList 下
            JSONObject data = obj.optJSONObject("data");
            if (data != null) {
                flts = data.optJSONArray("fltitem");
            }
        }
        if (flts == null) {
            return regexFallback(body);
        }
        for (int i = 0; i < flts.length(); i++) {
            JSONObject flight = flts.optJSONObject(i);
            if (flight == null) {
                continue;
            }
            String[] detail = flightDetail(flight);
            scanPolicies(flight, detail, out);
        }
        if (out.isEmpty()) {
            return regexFallback(body);
        }
        return out;
    }

    /** 从 mutilstn[0].basinfo / dateinfo 取航班明细（携程 H5 真实字段）。 */
    private static String[] flightDetail(JSONObject flight) {
        JSONObject seg = firstSegment(flight);
        JSONObject bas = seg != null ? seg.optJSONObject("basinfo") : null;
        JSONObject date = seg != null ? seg.optJSONObject("dateinfo") : null;

        // 共享航班优先展示实际承运航班号（crerflgno），否则用销售航班号 flgno
        String flightNo = firstOf(bas, "crerflgno", "flgno", "flightNo", "flightno", "fltNo");
        String airline = firstOf(bas, "airname", "airsname", "aname", "airlineName", "shortName");
        if (airline.isEmpty()) {
            airline = firstOf(bas, "crerairlinecode", "aircode", "airCode");
        }
        String dep = "";
        String arr = "";
        if (date != null) {
            dep = ParseUtil.timePart(ParseUtil.str(date.opt("ddate")));
            arr = ParseUtil.timePart(ParseUtil.str(date.opt("adate")));
            if (dep.isEmpty()) {
                dep = ParseUtil.timePart(ParseUtil.str(date.opt("dtime")));
            }
            if (arr.isEmpty()) {
                arr = ParseUtil.timePart(ParseUtil.str(date.opt("atime")));
            }
        }
        if (flightNo.isEmpty()) {
            flightNo = deepFind(flight, 0, "flgno", "flightNo", "flightNumber", "fltNo");
        }
        if (airline.isEmpty()) {
            airline = deepFind(flight, 0, "airname", "airlineName", "airsname", "airLine", "shortName");
        }
        if (dep.isEmpty()) {
            dep = ParseUtil.timePart(deepFind(flight, 0, "ddate", "departTime", "depTime", "dtime"));
        }
        if (arr.isEmpty()) {
            arr = ParseUtil.timePart(deepFind(flight, 0, "adate", "arriveTime", "arrTime", "atime"));
        }
        String cabin = cabinOf(flight);
        String trip = tripTypeOf(flight, flightNo);
        return new String[]{flightNo, airline, dep, arr, cabin, trip};
    }

    private static String tripTypeOf(JSONObject flight, String flightNo) {
        if (flight == null) {
            return TripType.inferFromFlightNo(flightNo);
        }
        JSONArray mutil = flight.optJSONArray("mutilstn");
        if (mutil != null && mutil.length() > 0) {
            return TripType.fromSegments(mutil.length());
        }
        if (flight.has("stps")) {
            return TripType.fromStops((int) ParseUtil.num(flight.opt("stps")));
        }
        if (flight.has("stopcount") || flight.has("stopCount")) {
            Object v = flight.has("stopcount") ? flight.opt("stopcount") : flight.opt("stopCount");
            return TripType.fromStops((int) ParseUtil.num(v));
        }
        String flag = ParseUtil.str(flight.opt("isdirect"));
        if (flag.isEmpty()) {
            flag = ParseUtil.str(flight.opt("isDirect"));
        }
        if ("1".equals(flag) || "true".equalsIgnoreCase(flag)) {
            return "直飞";
        }
        if ("0".equals(flag) || "false".equalsIgnoreCase(flag)) {
            return "中转";
        }
        return TripType.inferFromFlightNo(flightNo);
    }

    private static JSONObject firstSegment(JSONObject flight) {
        if (flight == null) {
            return null;
        }
        JSONArray mutil = flight.optJSONArray("mutilstn");
        if (mutil != null && mutil.length() > 0) {
            JSONObject seg = mutil.optJSONObject(0);
            if (seg != null) {
                return seg;
            }
        }
        return flight;
    }

    private static String cabinOf(JSONObject flight) {
        JSONArray policies = flight.optJSONArray("policyinfo");
        if (policies != null) {
            for (int i = 0; i < policies.length(); i++) {
                JSONObject p = policies.optJSONObject(i);
                if (p == null) {
                    continue;
                }
                String fromNote = cabinFromNotes(p);
                if (!fromNote.isEmpty()) {
                    return fromNote;
                }
                String c = firstOf(p, "gradesname", "cabinClass", "cabinClassName",
                        "cabinName", "className", "baseCabin", "seatsName", "grade");
                if (!c.isEmpty()) {
                    return normalizeCabin(c);
                }
                JSONArray grades = p.optJSONArray("grades");
                if (grades != null && grades.length() > 0) {
                    String g = ParseUtil.str(grades.opt(0));
                    if (!g.isEmpty()) {
                        return normalizeCabin(g);
                    }
                }
                JSONArray classInfo = p.optJSONArray("classinfor");
                if (classInfo != null && classInfo.length() > 0) {
                    JSONObject ci = classInfo.optJSONObject(0);
                    if (ci != null) {
                        String g = firstOf(ci, "gradesname", "cabinName", "className", "name");
                        if (!g.isEmpty()) {
                            return normalizeCabin(g);
                        }
                    }
                }
            }
        }
        return deepFind(flight, 0, "gradesname", "cabinClass", "cabinName", "className");
    }

    /** 携程政策里舱位常见于 fnotelst（notetype=4, notecnt=经济舱）。 */
    private static String cabinFromNotes(JSONObject policy) {
        JSONArray notes = policy.optJSONArray("fnotelst");
        if (notes == null) {
            return "";
        }
        for (int i = 0; i < notes.length(); i++) {
            JSONObject n = notes.optJSONObject(i);
            if (n == null) {
                continue;
            }
            int type = (int) ParseUtil.num(n.opt("notetype"));
            String cnt = ParseUtil.str(n.opt("notecnt"));
            if ((type == 4 || cnt.contains("舱")) && !cnt.isEmpty()) {
                return normalizeCabin(cnt);
            }
        }
        return "";
    }

    private static String normalizeCabin(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) {
            return "";
        }
        if (s.contains("经济") || "Y".equalsIgnoreCase(s) || "S".equalsIgnoreCase(s)) {
            return "经济舱";
        }
        if (s.contains("商务") || s.contains("公务") || "C".equalsIgnoreCase(s) || "J".equalsIgnoreCase(s)) {
            return "公务舱";
        }
        if (s.contains("头等") || "F".equalsIgnoreCase(s) || "A".equalsIgnoreCase(s)) {
            return "头等舱";
        }
        return s.length() > 12 ? s.substring(0, 12) : s;
    }

    private static void scanPolicies(JSONObject flight, String[] detail, List<Offer> out) {
        JSONArray policies = flight.optJSONArray("policyinfo");
        if (policies != null && policies.length() > 0) {
            for (int i = 0; i < policies.length(); i++) {
                JSONObject p = policies.optJSONObject(i);
                if (p == null) {
                    continue;
                }
                maybeAdd(p, detail, out, flight);
            }
            if (!out.isEmpty()) {
                return;
            }
        }
        // 兜底：整棵航班树里扫 tprice
        scan(flight, detail, out, flight);
    }

    private static void maybeAdd(JSONObject node, String[] detail, List<Offer> out) {
        maybeAdd(node, detail, out, null);
    }

    private static void maybeAdd(JSONObject node, String[] detail, List<Offer> out, JSONObject flight) {
        if (!node.has("tprice")) {
            return;
        }
        double price = ParseUtil.num(node.opt("tprice"));
        Object q = node.opt("quantity");
        boolean ticket = q != null && q != JSONObject.NULL;
        if (ticket) {
            double qd = ParseUtil.num(q);
            // quantity>0 有票；部分接口用 -1 表示充足
            ticket = qd < 0 || qd > 0;
        } else {
            // 无 quantity 字段时仍采纳合理价格（部分新结构）
            ticket = true;
        }
        if (!ticket || price < 100 || price > 50000) {
            return;
        }
        Offer offer = new Offer(price);
        offer.flightNo = detail[0];
        offer.airline = detail[1];
        offer.departTime = detail[2];
        offer.arriveTime = detail[3];
        String cabin = cabinFromNotes(node);
        if (cabin.isEmpty()) {
            cabin = firstOf(node, "gradesname", "cabinClass", "cabinName", "className");
            cabin = cabin.isEmpty() ? detail[4] : normalizeCabin(cabin);
        }
        offer.cabin = cabin;
        offer.tripType = detail.length > 5 ? detail[5] : "";
        offer.fillTripTypeIfEmpty();
        if (flight != null) {
            applyTransfer(offer, flight);
        } else {
            TripDuration.fillDurationIfEmpty(offer);
        }
        out.add(offer);
    }

    /** 从 mutilstn 多段提取中转机场、总时长、中转等待。 */
    static void applyTransfer(Offer offer, JSONObject flight) {
        if (offer == null || flight == null) {
            return;
        }
        JSONArray mutil = flight.optJSONArray("mutilstn");
        if (mutil == null || mutil.length() <= 1) {
            TripDuration.fillDurationIfEmpty(offer);
            return;
        }
        StringBuilder stops = new StringBuilder();
        StringBuilder flts = new StringBuilder();
        StringBuilder legs = new StringBuilder();
        String firstDep = "";
        String lastArr = "";
        String prevArr = "";
        int layover = 0;
        for (int i = 0; i < mutil.length(); i++) {
            JSONObject seg = mutil.optJSONObject(i);
            if (seg == null) {
                continue;
            }
            JSONObject bas = seg.optJSONObject("basinfo");
            JSONObject date = seg.optJSONObject("dateinfo");
            String fn = firstOf(bas, "crerflgno", "flgno", "flightNo");
            if (!fn.isEmpty()) {
                if (flts.length() > 0) {
                    flts.append('/');
                }
                flts.append(fn);
            }
            String depRaw = date == null ? "" : ParseUtil.str(date.opt("ddate"));
            String arrRaw = date == null ? "" : ParseUtil.str(date.opt("adate"));
            if (depRaw.isEmpty() && date != null) {
                depRaw = ParseUtil.str(date.opt("dtime"));
            }
            if (arrRaw.isEmpty() && date != null) {
                arrRaw = ParseUtil.str(date.opt("atime"));
            }
            int legMin = TripDuration.minutesBetween(depRaw, arrRaw);
            if (legMin > 0) {
                if (legs.length() > 0) {
                    legs.append('/');
                }
                legs.append(legMin);
            }
            if (i == 0) {
                firstDep = depRaw;
                offer.departTime = ParseUtil.timePart(depRaw);
            } else {
                String stop = firstOf(bas, "dportname", "dcityname", "dport", "dcity");
                if (stop.isEmpty()) {
                    // 上一程到达机场
                    JSONObject prev = mutil.optJSONObject(i - 1);
                    JSONObject pbas = prev == null ? null : prev.optJSONObject("basinfo");
                    stop = firstOf(pbas, "aportname", "acityname", "aport", "acity");
                }
                stop = shortAirport(stop);
                if (!stop.isEmpty()) {
                    if (stops.length() > 0) {
                        stops.append('/');
                    }
                    stops.append(stop);
                }
                int wait = TripDuration.minutesBetween(prevArr, depRaw);
                if (wait > 0) {
                    layover += wait;
                }
            }
            lastArr = arrRaw;
            prevArr = arrRaw;
        }
        offer.arriveTime = ParseUtil.timePart(lastArr);
        if (flts.length() > 0) {
            offer.flightNo = flts.toString();
        }
        offer.transferAirports = stops.toString();
        offer.layoverMin = layover;
        offer.legDurations = legs.toString();
        int total = TripDuration.minutesBetween(firstDep, lastArr);
        if (total <= 0) {
            total = TripDuration.minutesBetween(offer.departTime, offer.arriveTime);
        }
        offer.durationMin = Math.max(0, total);
        offer.tripType = TripType.fromSegments(mutil.length());
        TripDuration.normalizeTransfer(offer);
    }

    private static String shortAirport(String name) {
        if (name == null) {
            return "";
        }
        String s = name.trim();
        if (s.endsWith("国际机场")) {
            s = s.substring(0, s.length() - 4);
        } else if (s.endsWith("机场")) {
            s = s.substring(0, s.length() - 2);
        }
        return s;
    }

    private static String firstOf(JSONObject jo, String... keys) {
        if (jo == null) {
            return "";
        }
        for (String k : keys) {
            String v = ParseUtil.str(jo.opt(k));
            if (!v.isEmpty() && !"null".equalsIgnoreCase(v)) {
                return v;
            }
        }
        return "";
    }

    private static String deepFind(Object node, int depth, String... keys) {
        if (node == null || depth > 5) {
            return "";
        }
        if (node instanceof JSONObject) {
            JSONObject jo = (JSONObject) node;
            for (String k : keys) {
                String v = ParseUtil.str(jo.opt(k));
                if (v.isEmpty() || "null".equalsIgnoreCase(v)) {
                    continue;
                }
                // 航班号类字段需要带数字
                if ("flgno".equals(k) || "flightNo".equals(k) || "flightNumber".equals(k)
                        || "fltNo".equals(k) || "flightno".equals(k)) {
                    if (v.matches(".*\\d.*")) {
                        return v;
                    }
                    continue;
                }
                return v;
            }
            Iterator<String> it = jo.keys();
            while (it.hasNext()) {
                Object v = jo.opt(it.next());
                if (v instanceof JSONObject || v instanceof JSONArray) {
                    String s = deepFind(v, depth + 1, keys);
                    if (!s.isEmpty()) {
                        return s;
                    }
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                String s = deepFind(arr.opt(i), depth + 1, keys);
                if (!s.isEmpty()) {
                    return s;
                }
            }
        }
        return "";
    }

    private static void scan(Object node, String[] detail, List<Offer> out, JSONObject flight) {
        if (node instanceof JSONObject) {
            JSONObject jo = (JSONObject) node;
            maybeAdd(jo, detail, out, flight);
            Iterator<String> it = jo.keys();
            while (it.hasNext()) {
                Object v = jo.opt(it.next());
                if (v instanceof JSONObject || v instanceof JSONArray) {
                    scan(v, detail, out, flight);
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                Object v = arr.opt(i);
                if (v instanceof JSONObject || v instanceof JSONArray) {
                    scan(v, detail, out, flight);
                }
            }
        }
    }

    private static List<Offer> regexFallback(String body) {
        List<Offer> out = new ArrayList<>();
        if (body == null) {
            return out;
        }
        // 尽量把邻近的 flgno / ddate 绑到价格上
        Pattern block = Pattern.compile(
                "\"flgno\"\\s*:\\s*\"([^\"]+)\".{0,800}?\"ddate\"\\s*:\\s*\"([^\"]+)\".{0,400}?\"adate\"\\s*:\\s*\"([^\"]+)\".{0,1200}?\"tprice\"\\s*:\\s*(\\d+(?:\\.\\d+)?)\\s*,\\s*\"quantity\"\\s*:\\s*(null|\"?\\d+\"?)",
                Pattern.DOTALL);
        Matcher bm = block.matcher(body);
        while (bm.find()) {
            String qty = bm.group(5);
            if ("null".equals(qty)) {
                continue;
            }
            try {
                if (Integer.parseInt(qty.replace("\"", "")) == 0) {
                    continue;
                }
            } catch (Exception ignored) {
            }
            try {
                double v = Double.parseDouble(bm.group(4));
                if (v < 100 || v > 50000) {
                    continue;
                }
                Offer o = new Offer(v);
                o.flightNo = bm.group(1);
                o.departTime = ParseUtil.timePart(bm.group(2));
                o.arriveTime = ParseUtil.timePart(bm.group(3));
                o.fillTripTypeIfEmpty();
                out.add(o);
            } catch (Exception ignored) {
            }
        }
        if (!out.isEmpty()) {
            return out;
        }
        Pattern p = Pattern.compile(
                "\"tprice\"\\s*:\\s*(\\d+(?:\\.\\d+)?)\\s*,\\s*\"quantity\"\\s*:\\s*(null|\"?\\d+\"?)");
        Matcher m = p.matcher(body);
        while (m.find()) {
            String qty = m.group(2);
            if ("null".equals(qty)) {
                continue;
            }
            try {
                if (Integer.parseInt(qty.replace("\"", "")) <= 0) {
                    continue;
                }
            } catch (Exception ignored) {
            }
            try {
                double v = Double.parseDouble(m.group(1));
                if (v >= 100 && v <= 50000) {
                    out.add(new Offer(v));
                }
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private static List<Offer> parseDom(String domText) {
        List<Offer> out = new ArrayList<>();
        if (domText == null || domText.isEmpty()) {
            return out;
        }
        Matcher m = DOM_FLIGHT.matcher(domText);
        while (m.find()) {
            try {
                double price = Double.parseDouble(m.group(4));
                if (price < 100 || price > 50000) {
                    continue;
                }
                Offer o = new Offer(price);
                o.flightNo = m.group(1).toUpperCase();
                o.departTime = normalizeHm(m.group(2));
                o.arriveTime = normalizeHm(m.group(3));
                o.fillTripTypeIfEmpty();
                out.add(o);
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private static String normalizeHm(String t) {
        if (t == null) {
            return "";
        }
        String s = t.trim();
        if (s.matches("\\d:\\d{2}")) {
            return "0" + s;
        }
        return ParseUtil.timePart(s);
    }

    private static List<Offer> parseCalendar(String body, String date) {
        List<Offer> out = new ArrayList<>();
        JSONObject obj = ParseUtil.loadObject(body);
        if (obj == null) {
            return out;
        }
        JSONArray arr = obj.optJSONArray("priceList");
        if (arr == null) {
            return out;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject entry = arr.optJSONObject(i);
            if (entry == null) {
                continue;
            }
            if (!date.equals(ParseUtil.ctripDate(entry.opt("departDate")))) {
                continue;
            }
            double v = firstPositive(entry, new String[]{"price", "totalPrice", "transportPrice"});
            if (v > 0) {
                Offer o = new Offer(v);
                // 日历接口 flightNo/airLine 多为空；有值则带上
                o.flightNo = ParseUtil.str(entry.opt("flightNo"));
                o.airline = ParseUtil.str(entry.opt("airLine"));
                o.cabin = "低价日历";
                out.add(o);
            }
        }
        return out;
    }

    private static double firstPositive(JSONObject entry, String[] keys) {
        for (String k : keys) {
            double v = ParseUtil.num(entry.opt(k));
            if (v > 0) {
                return v;
            }
        }
        return -1;
    }

    private static List<Offer> dedupe(List<Offer> list) {
        List<Offer> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Offer o : list) {
            if (o == null || !o.valid()) {
                continue;
            }
            String k = o.key();
            if (seen.add(k)) {
                out.add(o);
            }
        }
        return out;
    }
}
