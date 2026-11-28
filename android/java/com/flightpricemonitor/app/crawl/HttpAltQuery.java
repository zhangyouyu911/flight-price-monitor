package com.flightpricemonitor.app.crawl;

import com.flightpricemonitor.app.data.CityMap;
import com.flightpricemonitor.app.data.Config;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 备用直连查询（不经 WebView）：
 * · 飞猪 PC searchow JSONP（匿名可查，含航班明细）
 * · 携程低价日历 HTTP（稳定，约 1 秒）
 * · 南航公开最低价 JSONP（仅南航有位时有价）
 */
public final class HttpAltQuery {

    private static final String CSAIR_MIN =
            "https://b2c.csair.com/portal/minPrice/queryMinPriceInAirLines?inter=N&jsoncallback=getMinPrice";
    private static final String CTRIP_CAL =
            "https://m.ctrip.com/restapi/soa2/15380/bjjson/FlightIntlAndInlandLowestPriceSearch";
    private static final String FLIGGY_PAGE =
            "https://sjipiao.fliggy.com/homeow/trip_flight_search.htm";
    private static final String FLIGGY_API =
            "https://sjipiao.fliggy.com/searchow/search.htm";
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";
    private static final Pattern DATE_MS = Pattern.compile("/Date\\((-?\\d+)");

    private static final AtomicReference<String> CSAIR_CACHE = new AtomicReference<String>();
    private static final AtomicLong CSAIR_CACHE_AT = new AtomicLong(0L);
    private static final long CACHE_TTL_MS = 10 * 60 * 1000L;

    private HttpAltQuery() {
    }

    /** 汇总可用备用源；按价格从低到高。 */
    public static List<Offer> query(Config.Leg leg) {
        List<Offer> out = new ArrayList<>();
        if (leg == null) {
            return out;
        }
        List<Offer> fliggy = fromFliggySearch(leg);
        if (fliggy != null && !fliggy.isEmpty()) {
            Offer best = fliggy.get(0);
            for (Offer o : fliggy) {
                if (o != null && o.valid() && o.price < best.price) {
                    best = o;
                }
            }
            out.add(best);
        }
        Offer ctrip = fromCtripCalendar(leg);
        if (ctrip != null) {
            out.add(ctrip);
        }
        Offer csair = fromCsair(leg);
        if (csair != null) {
            out.add(csair);
        }
        return out;
    }

    /**
     * 飞猪 PC 搜索 JSONP（匿名）。
     * 先打开结果页拿 Cookie，再请求 searchow/search.htm；返回含航班号/时刻的明细。
     */
    public static List<Offer> fromFliggySearch(Config.Leg leg) {
        List<Offer> out = new ArrayList<>();
        if (leg == null || leg.fromCode == null || leg.toCode == null || leg.date == null) {
            return out;
        }
        try {
            String pageUrl = FLIGGY_PAGE
                    + "?depCity=" + urlEnc(leg.fromCode)
                    + "&arrCity=" + urlEnc(leg.toCode)
                    + "&tripType=0&depDate=" + urlEnc(leg.date)
                    + "&searchBy=1314";
            java.util.Map<String, String> cookies = new java.util.LinkedHashMap<>();
            httpGetCookies(pageUrl, DESKTOP_UA, "https://sjipiao.fliggy.com/", cookies);
            String apiUrl = FLIGGY_API
                    + "?callback=jsonp1"
                    + "&tripType=0"
                    + "&depCity=" + urlEnc(leg.fromCode)
                    + "&arrCity=" + urlEnc(leg.toCode)
                    + "&depDate=" + urlEnc(leg.date)
                    + "&searchBy=1314"
                    + "&airlineCode="
                    + "&searchType=1"
                    + "&supportChildInfant=true";
            String body = httpGetCookies(apiUrl, DESKTOP_UA, pageUrl, cookies);
            if (body == null || body.length() < 20) {
                return out;
            }
            JSONObject root = ParseUtil.loadObject(stripJsonp(body));
            if (root == null) {
                return out;
            }
            JSONObject data = root.optJSONObject("data");
            if (data == null) {
                return out;
            }
            JSONObject nameMap = data.optJSONObject("aircodeNameMap");
            JSONArray flights = data.optJSONArray("flight");
            if (flights == null) {
                return out;
            }
            for (int i = 0; i < flights.length(); i++) {
                JSONObject f = flights.optJSONObject(i);
                if (f == null) {
                    continue;
                }
                String dep = ParseUtil.str(f.opt("depTime"));
                if (!dep.isEmpty() && !dep.startsWith(leg.date)) {
                    continue;
                }
                Offer o = fliggyToOffer(f, nameMap);
                if (o != null && o.valid()) {
                    out.add(o);
                }
            }
            return out;
        } catch (Throwable ignored) {
            return out;
        }
    }

    private static Offer fliggyToOffer(JSONObject f, JSONObject nameMap) {
        JSONObject cabin = f.optJSONObject("cabin");
        if (cabin == null) {
            cabin = new JSONObject();
        }
        double price = ParseUtil.num(cabin.opt("bestPrice"));
        if (price <= 0) {
            price = ParseUtil.num(cabin.opt("price"));
        }
        if (price < 100 || price > 50000) {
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
        if (o.cabin.isEmpty()) {
            o.cabin = "经济舱";
        }
        o.fillTripTypeIfEmpty();
        return o;
    }

    private static String urlEnc(String s) {
        try {
            return java.net.URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return s == null ? "" : s;
        }
    }

    /**
     * 携程国内低价日历（HTTP POST，无需 WebView）。
     * 票面价取 price；无航班号明细，适合 WebView 失败时兜底。
     */
    public static Offer fromCtripCalendar(Config.Leg leg) {
        if (leg == null || leg.fromCode == null || leg.toCode == null || leg.date == null) {
            return null;
        }
        try {
            String body = httpPostJson(CTRIP_CAL, buildCtripCalBody(leg),
                    "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 "
                            + "(KHTML, like Gecko) Version/4.0 Chrome/112.0.5615.136 Mobile Safari/537.36 "
                            + "MicroMessenger/8.0.49 NetType/WIFI Language/zh_CN "
                            + "miniProgram/wx0e6ed4f51db9d078",
                    "https://servicewechat.com/wx0e6ed4f51db9d078/1022/page-frame.html");
            if (body == null || body.length() < 20) {
                return null;
            }
            JSONObject root = ParseUtil.loadObject(body);
            if (root == null) {
                return null;
            }
            JSONArray list = root.optJSONArray("priceList");
            if (list == null || list.length() == 0) {
                return null;
            }
            for (int i = 0; i < list.length(); i++) {
                JSONObject row = list.optJSONObject(i);
                if (row == null) {
                    continue;
                }
                String day = parseDotNetDate(ParseUtil.str(row.opt("departDate")));
                if (!leg.date.equals(day)) {
                    continue;
                }
                double price = ParseUtil.num(row.opt("price"));
                if (price < 100 || price > 50000) {
                    price = ParseUtil.num(row.opt("totalPrice"));
                }
                if (price < 100 || price > 50000) {
                    continue;
                }
                Offer o = new Offer(price);
                o.cabin = "经济舱";
                o.tripType = "直飞";
                return o;
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String buildCtripCalBody(Config.Leg leg) throws Exception {
        JSONObject root = new JSONObject();
        root.put("searchType", 1);
        root.put("departNewCityCode", leg.fromCode);
        root.put("arriveNewCityCode", leg.toCode);
        root.put("startDate", leg.date);
        JSONArray passengers = new JSONArray();
        JSONObject adult = new JSONObject();
        adult.put("passengerType", "Adult");
        adult.put("passengerCount", 1);
        passengers.put(adult);
        root.put("passengerList", passengers);
        root.put("grade", 1);
        JSONArray sels = new JSONArray();
        JSONObject sel = new JSONObject();
        sel.put("selectionType", 8);
        JSONArray content = new JSONArray();
        content.put("1");
        sel.put("selectionContent", content);
        sels.put(sel);
        root.put("calendarSelections", sels);
        root.put("flag", 0);
        root.put("channelName", "MobileH5");
        root.put("lowPriceExtendInfo", new JSONArray());
        return root.toString();
    }

    /** /Date(1795363200000+0800)/ → yyyy-MM-dd（按东八区日历日）。 */
    private static String parseDotNetDate(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        if (raw.matches("\\d{4}-\\d{2}-\\d{2}")) {
            return raw;
        }
        Matcher m = DATE_MS.matcher(raw);
        if (!m.find()) {
            return "";
        }
        try {
            long ms = Long.parseLong(m.group(1));
            SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
            fmt.setTimeZone(TimeZone.getTimeZone("GMT+8"));
            return fmt.format(new Date(ms));
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 南航公开最低价（JSONP）。
     */
    public static Offer fromCsair(Config.Leg leg) {
        try {
            String body = loadCsairBody();
            if (body == null || body.isEmpty()) {
                return null;
            }
            JSONObject root = ParseUtil.loadObject(stripJsonp(body));
            if (root == null) {
                return null;
            }
            JSONArray fromList = root.optJSONArray("FROMOFLIGHTS");
            if (fromList == null) {
                return null;
            }
            String[] deps = CityMap.airportCodes(leg.fromCode);
            String[] arrs = CityMap.airportCodes(leg.toCode);
            Offer best = null;
            for (int i = 0; i < fromList.length(); i++) {
                JSONObject row = fromList.optJSONObject(i);
                if (row == null) {
                    continue;
                }
                String dep = ParseUtil.str(row.opt("DEPCITY")).toUpperCase(Locale.US);
                if (!containsCode(deps, dep)) {
                    continue;
                }
                JSONArray flights = row.optJSONArray("FLIGHT");
                if (flights == null) {
                    continue;
                }
                for (int j = 0; j < flights.length(); j++) {
                    JSONObject f = flights.optJSONObject(j);
                    if (f == null) {
                        continue;
                    }
                    String arr = ParseUtil.str(f.opt("ARRCITY")).toUpperCase(Locale.US);
                    if (!containsCode(arrs, arr)) {
                        continue;
                    }
                    String date = ParseUtil.str(f.opt("DEPDATE"));
                    if (!leg.date.equals(date)) {
                        continue;
                    }
                    double price = ParseUtil.num(f.opt("MINPRICE"));
                    if (price < 100 || price > 50000) {
                        continue;
                    }
                    Offer o = new Offer(price);
                    o.airline = "南方航空";
                    o.flightNo = "";
                    o.cabin = "经济舱";
                    o.tripType = "直飞";
                    if (best == null || o.price < best.price) {
                        best = o;
                    }
                }
            }
            return best;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean containsCode(String[] codes, String code) {
        if (codes == null || code == null || code.isEmpty()) {
            return false;
        }
        for (String c : codes) {
            if (code.equalsIgnoreCase(c)) {
                return true;
            }
        }
        return false;
    }

    private static String stripJsonp(String body) {
        String s = body == null ? "" : body.trim();
        int l = s.indexOf('(');
        int r = s.lastIndexOf(')');
        if (l >= 0 && r > l) {
            return s.substring(l + 1, r);
        }
        return s;
    }

    private static String loadCsairBody() throws Exception {
        long now = System.currentTimeMillis();
        String cached = CSAIR_CACHE.get();
        if (cached != null && now - CSAIR_CACHE_AT.get() < CACHE_TTL_MS) {
            return cached;
        }
        String fresh = httpGet(CSAIR_MIN,
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                        + "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
                "https://b2c.csair.com/");
        if (fresh != null && fresh.length() > 100) {
            CSAIR_CACHE.set(fresh);
            CSAIR_CACHE_AT.set(now);
        }
        return fresh;
    }

    private static String httpGet(String url, String ua, String referer) throws Exception {
        return httpGetCookies(url, ua, referer, null);
    }

    /** GET 并可选读写 Cookie（飞猪 JSONP 需先暖页）。 */
    private static String httpGetCookies(String url, String ua, String referer,
                                        java.util.Map<String, String> cookies) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(18000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent", ua);
        conn.setRequestProperty("Accept", "application/json,text/javascript,*/*;q=0.8");
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
        if (referer != null && !referer.isEmpty()) {
            conn.setRequestProperty("Referer", referer);
        }
        if (cookies != null && !cookies.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (java.util.Map.Entry<String, String> e : cookies.entrySet()) {
                if (sb.length() > 0) {
                    sb.append("; ");
                }
                sb.append(e.getKey()).append('=').append(e.getValue());
            }
            conn.setRequestProperty("Cookie", sb.toString());
        }
        // 先触发响应再存 Cookie，避免 readBody 里 disconnect 后丢头
        conn.getResponseCode();
        if (cookies != null) {
            storeCookies(conn, cookies);
        }
        return readBody(conn);
    }

    private static void storeCookies(HttpURLConnection conn, java.util.Map<String, String> cookies) {
        try {
            java.util.Map<String, java.util.List<String>> headers = conn.getHeaderFields();
            if (headers == null) {
                return;
            }
            for (java.util.Map.Entry<String, java.util.List<String>> e : headers.entrySet()) {
                String name = e.getKey();
                if (name == null || !name.equalsIgnoreCase("Set-Cookie")) {
                    continue;
                }
                for (String raw : e.getValue()) {
                    if (raw == null || raw.isEmpty()) {
                        continue;
                    }
                    int semi = raw.indexOf(';');
                    String pair = semi > 0 ? raw.substring(0, semi) : raw;
                    int eq = pair.indexOf('=');
                    if (eq <= 0) {
                        continue;
                    }
                    String k = pair.substring(0, eq).trim();
                    String v = pair.substring(eq + 1).trim();
                    if (!k.isEmpty()) {
                        cookies.put(k, v);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static String httpPostJson(String url, String json, String ua, String referer)
            throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(18000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("User-Agent", ua);
        conn.setRequestProperty("Content-Type", "application/json;charset=utf-8");
        conn.setRequestProperty("Accept", "*/*");
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
        conn.setRequestProperty("x-ctx-currency", "CNY");
        conn.setRequestProperty("x-ctx-locale", "zh-CN");
        conn.setRequestProperty("x-ctx-region", "CN");
        conn.setRequestProperty("x-ctx-group", "ctrip");
        if (referer != null && !referer.isEmpty()) {
            conn.setRequestProperty("Referer", referer);
        }
        byte[] bytes = json.getBytes(Charset.forName("UTF-8"));
        OutputStream os = conn.getOutputStream();
        try {
            os.write(bytes);
            os.flush();
        } finally {
            try {
                os.close();
            } catch (Exception ignored) {
            }
        }
        return readBody(conn);
    }

    private static String readBody(HttpURLConnection conn) throws Exception {
        int code = conn.getResponseCode();
        InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        if (in == null) {
            return "";
        }
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > 2_000_000) {
                    break;
                }
            }
            return new String(bos.toByteArray(), Charset.forName("UTF-8"));
        } finally {
            try {
                in.close();
            } catch (Exception ignored) {
            }
            conn.disconnect();
        }
    }
}
