package com.flightpricemonitor.app.crawl;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import com.flightpricemonitor.app.crawl.adapter.CtripAdapter;
import com.flightpricemonitor.app.crawl.adapter.FliggyAdapter;
import com.flightpricemonitor.app.crawl.adapter.QunarAdapter;
import com.flightpricemonitor.app.crawl.adapter.TongchengAdapter;
import com.flightpricemonitor.app.crawl.adapter.ZhixingAdapter;
import com.flightpricemonitor.app.data.Config;
import com.flightpricemonitor.app.data.FlightPrice;
import com.flightpricemonitor.app.data.PriceRepo;
import com.flightpricemonitor.app.data.QueryCsvLogger;
import com.flightpricemonitor.app.notify.AlertEngine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** 同航段多平台并行抓取、入库、写 CSV、触发提醒。 */
public class CrawlEngine {

    /** 展示顺序：稳定快的在前；实际查询并行，不再串行等待。 */
    private static final String[] FAST_ORDER = {
            "tongcheng", "fliggy", "ctrip", "zhixing", "qunar"
    };

    /** 同时打开的 WebView 数量上限（每平台一个）；过大易占内存/触发访问限制。 */
    private static final int MAX_PARALLEL = 3;

    public interface Listener {
        void onLog(String line);

        /** 进度：当前步 / 总步数（平台×航段）。 */
        void onProgress(int done, int total);

        /** 有新报价入库，界面可立即刷新。 */
        void onPriceUpdated();
    }

    public static class Result {
        public int total;
        public int success;
        public int legTotal;
        public int legCovered;
        public long elapsedMs;
        /** 分项耗时：webview / alt / pause / other */
        public long webviewMs;
        public long altMs;
        public long pauseMs;
        public final List<String> failures = new ArrayList<>();
        public final List<FlightPrice> prices = new ArrayList<>();
        public final List<String> timingLines = new ArrayList<>();

        public String timingSummary() {
            long sec = Math.max(1, elapsedMs / 1000);
            // webviewMs 为各平台累加，并行时会大于墙钟；摘要以总用时为准
            return String.format(Locale.CHINA,
                    "航段覆盖 %d/%d · 平台命中 %d/%d · 用时 %d 秒（多平台并行）",
                    legCovered, legTotal, success, total, sec);
        }
    }

    private static final Map<String, PlatformAdapter> ADAPTERS = new LinkedHashMap<>();

    static {
        register(new TongchengAdapter());
        register(new FliggyAdapter());
        register(new CtripAdapter());
        register(new ZhixingAdapter());
        register(new QunarAdapter());
    }

    private static void register(PlatformAdapter a) {
        ADAPTERS.put(a.key(), a);
    }

    private final Context app;
    private final PriceRepo repo;
    private final QueryCsvLogger csv;
    private final AlertEngine alerter;
    private final Random random = new Random();

    public CrawlEngine(Context context) {
        this.app = context.getApplicationContext();
        this.repo = new PriceRepo(app);
        this.csv = new QueryCsvLogger(app);
        this.alerter = new AlertEngine(app, repo);
    }

    public Result runOnce(Config config, Listener listener) {
        Result result = new Result();
        long runStart = System.currentTimeMillis();
        if (config.routes.isEmpty()) {
            String msg = "还没有监控航线。请到「航班设置」添加航线后再查询";
            log(listener, msg);
            result.failures.add(msg);
            return result;
        }
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(app)) {
            String msg = "缺少悬浮窗权限。请到「我 → 授权悬浮窗」开启「显示在其他应用上层」，然后返回再查询";
            log(listener, msg);
            result.failures.add(msg);
            return result;
        }
        List<Config.Leg> legs = config.legs();
        List<PlatformAdapter> adapters = orderedAdapters(config.platforms);
        if (adapters.isEmpty()) {
            String msg = "未勾选任何比价平台。请到「航班设置 → 比价平台」至少勾选一个";
            log(listener, msg);
            result.failures.add(msg);
            return result;
        }

        result.legTotal = legs.size();
        int totalSteps = Math.max(1, legs.size() * adapters.size());
        progress(listener, 0, totalSteps);
        int poolSize = Math.max(1, Math.min(MAX_PARALLEL, adapters.size()));
        log(listener, "开始查询 · " + legs.size() + " 航段 × " + adapters.size()
                + " 平台 · 并行" + poolSize + "路 · " + joinLabels(adapters));

        final AtomicInteger stepDone = new AtomicInteger(0);
        // 本轮已失败的平台：后续航段跳过
        final Set<String> skipKeys = ConcurrentHashMap.newKeySet();
        int covered = 0;
        ExecutorService pool = Executors.newFixedThreadPool(poolSize, r -> {
            Thread t = new Thread(r, "crawl-platform");
            t.setPriority(Thread.NORM_PRIORITY - 1);
            return t;
        });
        try {
            for (int legIndex = 0; legIndex < legs.size(); legIndex++) {
                Config.Leg leg = legs.get(legIndex);
                List<FlightPrice> legPrices = Collections.synchronizedList(new ArrayList<FlightPrice>());
                long legStart = System.currentTimeMillis();

                List<PlatformAdapter> todo = new ArrayList<>();
                for (PlatformAdapter adapter : adapters) {
                    if (skipKeys.contains(adapter.key())) {
                        int step = stepDone.incrementAndGet();
                        progress(listener, step, totalSteps);
                        log(listener, String.format(Locale.CHINA,
                                "(%d/%d) 跳过 %s（本轮已失败）",
                                step, totalSteps, adapter.label()));
                    } else {
                        todo.add(adapter);
                    }
                }

                List<Future<PlatformOutcome>> futures = new ArrayList<>();
                for (final PlatformAdapter adapter : todo) {
                    futures.add(pool.submit(() -> crawlOnePlatform(
                            adapter, leg, listener, result, stepDone, totalSteps)));
                }

                for (int fi = 0; fi < futures.size(); fi++) {
                    PlatformAdapter adapter = todo.get(fi);
                    String key = adapter.key();
                    PlatformOutcome out;
                    try {
                        out = futures.get(fi).get();
                    } catch (Throwable t) {
                        out = PlatformOutcome.failed(adapter,
                                "查询异常：" + (t.getMessage() == null ? "未知错误" : t.getMessage()),
                                0);
                    }
                    synchronized (result) {
                        result.total++;
                        result.webviewMs += out.webviewMs;
                        result.altMs += out.altMs;
                        result.pauseMs += out.pauseMs;
                    }
                    if (out.price != null) {
                        legPrices.add(out.price);
                        synchronized (result) {
                            result.timingLines.add(out.line);
                        }
                        log(listener, out.line);
                    } else {
                        String error = out.error == null ? "未找到符合条件的航班价格" : out.error;
                        if (shouldSkipRestOfCrawl(error, adapter)) {
                            skipKeys.add(key);
                            log(listener, adapter.label() + " 本轮不再重试");
                        }
                        synchronized (result) {
                            result.failures.add(adapter.label() + " " + leg.date + "：" + error);
                            result.timingLines.add(out.line);
                        }
                        FlightPrice miss = new FlightPrice(key, leg.fromCode, leg.toCode, leg.date, 0);
                        miss.extra = truncateError(error);
                        repo.insert(miss);
                        csv.log(miss, out.costMs, error);
                        if (listener != null) {
                            listener.onPriceUpdated();
                        }
                        log(listener, out.line);
                    }
                }

                // 全平台都未命中 → 航段级 HTTP 兜底一次
                if (legPrices.isEmpty()) {
                    try {
                        log(listener, String.format(Locale.CHINA,
                                "[航段%d] 兜底：公开最低价…", legIndex + 1));
                        long a0 = System.currentTimeMillis();
                        List<Offer> fill = AltQuery.runFast(leg, line -> log(listener, line));
                        synchronized (result) {
                            result.altMs += System.currentTimeMillis() - a0;
                        }
                        Offer fillBest = pick(fill, leg);
                        if (fillBest == null && fill != null && !fill.isEmpty()) {
                            // 兜底源缺舱位/时段明细，只按航班类型取舍，避免给出相反的直飞/中转
                            List<Offer> typed = new ArrayList<>();
                            for (Offer o : fill) {
                                if (o == null || !o.valid()) {
                                    continue;
                                }
                                com.flightpricemonitor.app.util.TripDuration.normalizeTransfer(o);
                                if (com.flightpricemonitor.app.util.TripType.matches(
                                        leg.flightType, o.tripType)) {
                                    typed.add(o);
                                }
                            }
                            fillBest = ParseUtil.lowest(typed);
                        }
                        if (fillBest != null) {
                            String fillKey = adapters.get(0).key();
                            FlightPrice p = storePrice(fillKey, leg, fillBest, true,
                                    System.currentTimeMillis() - a0, listener, result);
                            if (p.extra == null || p.extra.isEmpty()
                                    || "参考报价".equals(p.extra) || "备用查询".equals(p.extra)) {
                                p.extra = "参考报价";
                            }
                            legPrices.add(p);
                            log(listener, String.format(Locale.CHINA,
                                    "[航段%d] 兜底成功 · ¥%.0f",
                                    legIndex + 1, fillBest.price));
                        } else {
                            synchronized (result) {
                                result.failures.add(leg.label() + "：各平台与备用源均无报价");
                            }
                        }
                    } catch (Throwable t) {
                        synchronized (result) {
                            result.failures.add(leg.label() + "：兜底失败 " + t.getMessage());
                        }
                    }
                }

                if (!legPrices.isEmpty()) {
                    covered++;
                }

                long legCost = System.currentTimeMillis() - legStart;
                log(listener, String.format(Locale.CHINA,
                        "航段 %d/%d 完成 · %d 个平台有价 · %d 秒（并行）",
                        legIndex + 1, legs.size(), legPrices.size(),
                        Math.max(1, legCost / 1000)));

                if (!legPrices.isEmpty()) {
                    try {
                        alerter.check(config, leg, new ArrayList<>(legPrices));
                    } catch (Throwable t) {
                        log(listener, "提醒异常: " + t.getMessage());
                    }
                }

                if (legIndex < legs.size() - 1) {
                    int gap = 120 + random.nextInt(180);
                    synchronized (result) {
                        result.pauseMs += gap;
                    }
                    sleep(gap);
                }
            }
        } finally {
            pool.shutdownNow();
            try {
                pool.awaitTermination(3, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }

        result.legCovered = covered;
        result.elapsedMs = System.currentTimeMillis() - runStart;
        String summary = result.timingSummary();
        log(listener, summary);
        Log.i("FlightPriceMonitor", "TIMING " + summary);
        for (String tl : result.timingLines) {
            Log.i("FlightPriceMonitor", "STEP " + tl);
        }

        try {
            int pruned = repo.pruneOlderThanDays(90);
            if (pruned > 0) {
                log(listener, "已清理 " + pruned + " 条超过 90 天的历史报价");
            }
        } catch (Throwable ignored) {
        }
        return result;
    }

    /** 单平台查询结果（工作线程产出，主调度线程汇总）。 */
    private static final class PlatformOutcome {
        final PlatformAdapter adapter;
        final FlightPrice price;
        final String error;
        final String line;
        final long costMs;
        final long webviewMs;
        final long altMs;
        final long pauseMs;

        private PlatformOutcome(PlatformAdapter adapter, FlightPrice price, String error,
                                String line, long costMs, long webviewMs, long altMs, long pauseMs) {
            this.adapter = adapter;
            this.price = price;
            this.error = error;
            this.line = line;
            this.costMs = costMs;
            this.webviewMs = webviewMs;
            this.altMs = altMs;
            this.pauseMs = pauseMs;
        }

        static PlatformOutcome failed(PlatformAdapter adapter, String error, long costMs) {
            String line = String.format(Locale.CHINA, "%s 失败 · %dms · %s",
                    adapter.label(), costMs, error == null ? "" : error);
            return new PlatformOutcome(adapter, null, error, line, costMs, 0, 0, 0);
        }
    }

    /**
     * 单平台抓取：独立 WebView，可与其它平台并行。
     * HTTP 优先的平台不占 WebView。
     */
    private PlatformOutcome crawlOnePlatform(PlatformAdapter adapter, Config.Leg leg,
                                             Listener listener, Result result,
                                             AtomicInteger stepDone, int totalSteps) {
        String key = adapter.key();
        long started = System.currentTimeMillis();
        int step = stepDone.incrementAndGet();
        progress(listener, step, totalSteps);
        log(listener, String.format(Locale.CHINA, "(%d/%d) %s · %s",
                step, totalSteps, adapter.label(), leg.label()));

        String error = "";
        List<Offer> offers = new ArrayList<>();
        long wvCost = 0;
        long altCost = 0;
        long pauseCost = 0;
        WebViewFetcher fetcher = null;

        try {
            long t0 = System.currentTimeMillis();
            if (adapter.prefersHttp()) {
                offers = adapter.fetchHttp(leg);
                altCost = System.currentTimeMillis() - t0;
                if (offers == null) {
                    offers = new ArrayList<>();
                }
                if (offers.isEmpty() && "fliggy".equals(key)) {
                    log(listener, "飞猪 HTTP 无价，改走页面…");
                    fetcher = new WebViewFetcher(app);
                    long t1 = System.currentTimeMillis();
                    FetchBundle fb = fetchWithAlt(fetcher, adapter, leg, listener);
                    long d = System.currentTimeMillis() - t1;
                    wvCost += d;
                    offers = fb.offers;
                    error = fb.error;
                    logFailDiag(adapter, fb);
                } else if (offers.isEmpty()) {
                    error = "该航司此日暂无公开最低价（日历无此航线/日期）";
                } else if ("fliggy".equals(key)) {
                    log(listener, String.format(Locale.CHINA,
                            "飞猪 HTTP 命中 · %d 班", offers.size()));
                }
            } else {
                if ("qunar".equals(key)) {
                    int cool = 800 + random.nextInt(700);
                    pauseCost += cool;
                    sleep(cool);
                }
                fetcher = new WebViewFetcher(app);
                FetchBundle fb = fetchWithAlt(fetcher, adapter, leg, listener);
                wvCost += System.currentTimeMillis() - t0;
                offers = fb.offers;
                error = fb.error;
                logFailDiag(adapter, fb);

                if ((offers == null || offers.isEmpty()) && isStableOta(key)) {
                    sleep(350 + random.nextInt(250));
                    pauseCost += 350;
                    log(listener, adapter.label() + " 稳定通道重试…");
                    long t1 = System.currentTimeMillis();
                    FetchBundle fb2 = fetchWithAlt(fetcher, adapter, leg, listener);
                    long retryCost = System.currentTimeMillis() - t1;
                    wvCost += retryCost;
                    if (fb2.offers != null && !fb2.offers.isEmpty()) {
                        offers = fb2.offers;
                        error = "";
                        logFailDiag(adapter, fb2);
                    }
                }
                if ((offers == null || offers.isEmpty()) && "qunar".equals(key)
                        && (error == null || (!error.contains("过于频繁")
                        && !error.contains("访问受限")))) {
                    sleep(900 + random.nextInt(500));
                    pauseCost += 900;
                    log(listener, "去哪儿 空结果重试…");
                    long t1 = System.currentTimeMillis();
                    FetchBundle fb2 = fetchWithAlt(fetcher, adapter, leg, listener);
                    long retryCost = System.currentTimeMillis() - t1;
                    wvCost += retryCost;
                    if (fb2.offers != null && !fb2.offers.isEmpty()) {
                        offers = fb2.offers;
                        error = "";
                        logFailDiag(adapter, fb2);
                    } else if (fb2.error != null && !fb2.error.isEmpty()) {
                        error = fb2.error;
                    }
                }
                if ((offers == null || offers.isEmpty()) && "ctrip".equals(key)) {
                    log(listener, "携程 改走日历 HTTP…");
                    long a0 = System.currentTimeMillis();
                    Offer cal = HttpAltQuery.fromCtripCalendar(leg);
                    altCost += System.currentTimeMillis() - a0;
                    if (cal != null) {
                        offers = new ArrayList<>();
                        offers.add(cal);
                        error = "";
                        log(listener, String.format(Locale.CHINA,
                                "携程日历 HTTP 命中 · ¥%.0f", cal.price));
                    }
                }
            }
        } catch (Throwable t) {
            error = "查询异常：" + (t.getMessage() == null ? "未知错误" : t.getMessage());
        } finally {
            if (fetcher != null) {
                try {
                    fetcher.close();
                } catch (Throwable ignored) {
                }
            }
        }

        Offer best = pick(offers, leg);
        long cost = System.currentTimeMillis() - started;
        if (best == null) {
            if (error == null || error.isEmpty()) {
                if (offers != null && !offers.isEmpty()) {
                    error = "有报价但不匹配当前舱位/时段/航班类型筛选";
                } else {
                    error = "未找到符合条件的航班价格";
                }
            }
            String line = String.format(Locale.CHINA,
                    "(%d/%d) %s 失败 · %dms · %s",
                    step, totalSteps, adapter.label(), cost, error);
            return new PlatformOutcome(adapter, null, error, line, cost, wvCost, altCost, pauseCost);
        }

        String note = null;
        if ("ctrip".equals(key) && (best.flightNo == null || best.flightNo.isEmpty())) {
            note = "仅最低价，暂无航班明细";
        }
        FlightPrice p = storePrice(key, leg, best, note != null, cost, listener, result, note);
        String line = String.format(Locale.CHINA,
                "(%d/%d) %s 成功 · %dms · ¥%.0f",
                step, totalSteps, adapter.label(), cost, best.price);
        return new PlatformOutcome(adapter, p, "", line, cost, wvCost, altCost, pauseCost);
    }

    private FlightPrice storePrice(String key, Config.Leg leg, Offer best, boolean usedAlt,
                                   long cost, Listener listener, Result result) {
        return storePrice(key, leg, best, usedAlt, cost, listener, result, null);
    }

    private FlightPrice storePrice(String key, Config.Leg leg, Offer best, boolean usedAlt,
                                   long cost, Listener listener, Result result, String extraNote) {
        FlightPrice p = new FlightPrice(key, leg.fromCode, leg.toCode, leg.date, best.price);
        p.airline = best.airline;
        p.flightNo = best.flightNo;
        p.departTime = best.departTime;
        p.arriveTime = best.arriveTime;
        p.cabin = best.cabin;
        best.fillTripTypeIfEmpty();
        p.tripType = best.tripType == null ? "" : best.tripType;
        p.transferAirports = best.transferAirports == null ? "" : best.transferAirports;
        p.durationMin = best.durationMin;
        p.layoverMin = best.layoverMin;
        p.legDurations = best.legDurations == null ? "" : best.legDurations;
        com.flightpricemonitor.app.util.TripDuration.fillDurationIfEmpty(p);
        com.flightpricemonitor.app.util.TripDuration.normalizeTransfer(p);
        // 票价与机建/燃油分列入库；展示是否计入由「含机建燃油」开关决定
        com.flightpricemonitor.app.util.FeeUtil.fillStoredFees(p);
        if (extraNote != null && !extraNote.isEmpty()) {
            p.extra = sanitizeRemark(extraNote);
        } else if (usedAlt && (p.extra == null || p.extra.isEmpty())) {
            p.extra = "参考报价";
        }
        repo.insert(p);
        csv.log(p, cost, p.extra == null ? "" : p.extra);
        synchronized (result) {
            result.prices.add(p);
            result.success++;
        }
        if (listener != null) {
            listener.onPriceUpdated();
        }
        return p;
    }

    private static List<PlatformAdapter> orderedAdapters(List<String> keys) {
        List<PlatformAdapter> out = new ArrayList<>();
        if (keys == null) {
            return out;
        }
        for (String k : keys) {
            PlatformAdapter a = ADAPTERS.get(k);
            if (a != null) {
                out.add(a);
            }
        }
        Collections.sort(out, new Comparator<PlatformAdapter>() {
            @Override
            public int compare(PlatformAdapter a, PlatformAdapter b) {
                return Integer.compare(orderIndex(a.key()), orderIndex(b.key()));
            }
        });
        return out;
    }

    private static int orderIndex(String key) {
        for (int i = 0; i < FAST_ORDER.length; i++) {
            if (FAST_ORDER[i].equals(key)) {
                return i;
            }
        }
        return 99;
    }

    private static String joinLabels(List<PlatformAdapter> adapters) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < adapters.size(); i++) {
            if (i > 0) {
                sb.append('→');
            }
            sb.append(adapters.get(i).label());
        }
        return sb.toString();
    }

    /** 限流/空页：继续查后续航段几乎白耗，本轮跳过该平台。 */
    private static boolean shouldSkipRestOfCrawl(String error, PlatformAdapter adapter) {
        if (error == null) {
            return false;
        }
        if (error.contains("访问过于频繁") || error.contains("访问受限")
                || error.contains("暂时限制") || error.contains("whaleguard")) {
            return true;
        }
        return error.contains("未拿到报价") || error.contains("页面未返回");
    }

    /** 真机长期稳定的主通道：失败时允许短重试。 */
    private static boolean isStableOta(String key) {
        return "tongcheng".equals(key) || "fliggy".equals(key) || "ctrip".equals(key);
    }

    private static String truncateError(String error) {
        if (error == null || error.isEmpty()) {
            return "本轮未拿到报价";
        }
        String t = sanitizeRemark(error.trim());
        if (t.isEmpty()) {
            return "本轮未拿到报价";
        }
        return t.length() > 72 ? t.substring(0, 72) + "…" : t;
    }

    /**
     * 卡片备注 / 失败原因对外文案：去掉协议、通道等敏感技术词。
     */
    public static String sanitizeRemark(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return "";
        }
        if (s.contains("日历") && (s.contains("HTTP") || s.contains("http") || s.contains("Http"))) {
            return "仅最低价，暂无航班明细";
        }
        if ("备用查询".equals(s) || "航段兜底".equals(s) || "OTA航班参考".equals(s)) {
            return "参考报价";
        }
        s = s.replaceAll("(?i)日历\\s*HTTP", "仅最低价");
        s = s.replaceAll("(?i)\\bHTTPS?\\b", "");
        s = s.replaceAll("(?i)WebView", "页面");
        s = s.replaceAll("(?i)\\bXHR\\b|\\bJSONP\\b|\\bMTOP\\b|whaleguard", "");
        s = s.replaceAll("[（(]\\s*[）)]", "");
        s = s.replaceAll("\\s{2,}", " ").trim();
        if (s.startsWith("·") || s.startsWith("，") || s.startsWith(",") || s.startsWith("：")
                || s.startsWith(":")) {
            s = s.substring(1).trim();
        }
        return s.isEmpty() ? "本轮未拿到报价" : s;
    }

    private static Offer pick(List<Offer> offers, Config.Leg leg) {
        String wantCabin = leg == null ? "经济舱" : leg.cabinClass;
        com.flightpricemonitor.app.util.AirlineFilter.Pref airPref = leg == null
                ? com.flightpricemonitor.app.util.AirlineFilter.Pref.all()
                : leg.airlinePref();
        List<Offer> filtered = new ArrayList<>();
        for (Offer o : offers) {
            if (!o.valid()) {
                continue;
            }
            // 与展示口径一致：长航程/多段航班先按中转规范化，再做直飞/中转筛选
            com.flightpricemonitor.app.util.TripDuration.normalizeTransfer(o);
            if (!ParseUtil.inWindow(o.departTime, leg.depFrom, leg.depTo)) {
                continue;
            }
            if (!com.flightpricemonitor.app.util.CabinClass.matches(o.cabin, wantCabin)) {
                continue;
            }
            if (!com.flightpricemonitor.app.util.TripType.matches(leg.flightType, o.tripType)) {
                continue;
            }
            if (!com.flightpricemonitor.app.util.AirlineFilter.accepts(airPref, o.airline, o.flightNo)) {
                continue;
            }
            filtered.add(o);
        }
        Offer best = ParseUtil.lowest(filtered);
        if (best != null) {
            return best;
        }
        // 目标舱位/航司暂无报价时，不退回其它选项，避免错配
        return null;
    }

    private static void logCtripCapture(WebViewFetcher.Result fr, List<Offer> offers) {
        int listHits = 0;
        int calHits = 0;
        int blocked = 0;
        boolean hasFlgno = false;
        for (XhrBridge.Item it : fr.captured) {
            String u = it.url == null ? "" : it.url;
            String b = it.body == null ? "" : it.body;
            if (u.contains("flightListSearchForH5")) {
                listHits++;
                if (b.toLowerCase().contains("whaleguard")) {
                    blocked++;
                }
                if (b.contains("flgno") || b.contains("fltitem")) {
                    hasFlgno = true;
                }
            }
            if (u.contains("FlightIntlAndInlandLowestPriceSearch")) {
                calHits++;
            }
        }
        Offer best = ParseUtil.lowest(offers);
        int withNo = 0;
        for (Offer o : offers) {
            if (o != null && o.flightNo != null && !o.flightNo.isEmpty()) {
                withNo++;
            }
        }
        boolean slim = false;
        for (XhrBridge.Item it : fr.captured) {
            if (it.body != null && it.body.contains("fltitem_slim")) {
                slim = true;
                break;
            }
        }
        Log.i("FlightPriceMonitor", "xhr=" + fr.captured.size()
                + " list=" + listHits + " blocked=" + blocked
                + " calendar=" + calHits + " hasFlgno=" + hasFlgno
                + " slim=" + slim
                + " offers=" + offers.size() + " withNo=" + withNo
                + " best=" + (best == null ? "-" : (best.flightNo + "/" + best.departTime + "/" + best.price))
                + " domLen=" + (fr.domText == null ? 0 : fr.domText.length()));
    }

    /** 主入口失败时再试 buildAltUrl（此前从未启用，导致智行/去哪儿等白白失败）。 */
    private static final class FetchBundle {
        List<Offer> offers = new ArrayList<>();
        String error = "";
        int xhrCount;
        int bodyLen;
        int domLen;
        boolean usedAlt;
    }

    private FetchBundle fetchWithAlt(WebViewFetcher fetcher, PlatformAdapter adapter,
                                     Config.Leg leg, Listener listener) {
        FetchBundle fb = new FetchBundle();
        WebViewFetcher.Result fr = fetcher.fetch(
                adapter.buildUrl(leg),
                adapter.xhrKeys(),
                adapter.preferredXhrKeys(),
                adapter.userAgent(),
                adapter.waitMs());
        fillBundle(fb, adapter, fr, false, leg);
        if (!fb.offers.isEmpty()) {
            return fb;
        }
        if (!adapter.tryAltOnFail()) {
            return fb;
        }
        String alt = adapter.buildAltUrl(leg);
        String primary = adapter.buildUrl(leg);
        if (alt == null || alt.isEmpty() || alt.equals(primary)) {
            return fb;
        }
        log(listener, adapter.label() + " 主入口无价，改试备用页…");
        String altUa = adapter.altUserAgent();
        if (altUa == null || altUa.isEmpty()) {
            altUa = adapter.userAgent();
        }
        WebViewFetcher.Result fr2 = fetcher.fetch(
                alt,
                adapter.xhrKeys(),
                adapter.preferredXhrKeys(),
                altUa,
                adapter.waitMs());
        FetchBundle altFb = new FetchBundle();
        fillBundle(altFb, adapter, fr2, true, leg);
        if (!altFb.offers.isEmpty()) {
            return altFb;
        }
        if (fb.error.isEmpty()) {
            fb.error = altFb.error;
        }
        fb.usedAlt = true;
        return fb;
    }

    private static void fillBundle(FetchBundle fb, PlatformAdapter adapter,
                                   WebViewFetcher.Result fr, boolean usedAlt, Config.Leg leg) {
        fb.usedAlt = usedAlt;
        fb.xhrCount = fr.captured == null ? 0 : fr.captured.size();
        fb.domLen = fr.domText == null ? 0 : fr.domText.length();
        int body = 0;
        if (fr.captured != null) {
            for (XhrBridge.Item it : fr.captured) {
                if (it != null && it.body != null) {
                    body += it.body.length();
                }
            }
        }
        fb.bodyLen = body;
        if (!fr.error.isEmpty() && fb.xhrCount == 0) {
            fb.error = fr.error;
        }
        List<Offer> parsed = adapter.parse(fr.captured, fr.domText, leg);
        fb.offers = parsed == null ? new ArrayList<Offer>() : parsed;
        if (fb.offers.isEmpty() && fb.error.isEmpty()) {
            fb.error = diagnose(fr.captured, fr.domText, adapter.key());
        }
    }

    private void logFailDiag(PlatformAdapter adapter, FetchBundle fb) {
        if (fb == null || adapter == null) {
            return;
        }
        Log.i("FlightPriceMonitor", "DIAG " + adapter.label()
                + " xhr=" + fb.xhrCount
                + " body=" + fb.bodyLen
                + " dom=" + fb.domLen
                + " offers=" + (fb.offers == null ? 0 : fb.offers.size())
                + " alt=" + fb.usedAlt
                + " err=" + (fb.error == null ? "" : fb.error));
    }

    private static String diagnose(List<XhrBridge.Item> captured) {
        return diagnose(captured, "", "");
    }

    private static String diagnose(List<XhrBridge.Item> captured, String domText, String key) {
        StringBuilder all = new StringBuilder();
        for (XhrBridge.Item it : captured) {
            all.append(it.body);
            if (all.length() > 400000) {
                break;
            }
        }
        String text = all.toString();
        String dom = domText == null ? "" : domText;
        if (text.isEmpty() && dom.length() < 40) {
            return "未拿到报价数据（页面空/需登录/入口失效）";
        }
        if (text.isEmpty()) {
            return "未拿到报价接口（可到「我 → 登录平台」登录后重试）";
        }
        if (text.contains("\"code\":1999") || text.contains("\"code\": 1999")
                || text.contains("\"status\":1999") || text.contains("\"status\": 1999")) {
            if (text.contains("没有查询到") || text.contains("无符合条件") || text.contains("暂无航班")) {
                return "去哪儿未查到符合条件的航班（可能该日无班次，或触发限流）";
            }
            return "去哪儿访问受限/过于频繁，请间隔≥5分钟再查或先取消勾选去哪儿";
        }
        if ("qunar".equals(key) && text.contains("bstatus") && text.contains("1999")) {
            return "去哪儿访问受限/过于频繁，请间隔≥5分钟再查或先取消勾选去哪儿";
        }
        if (text.contains("whaleguard") || text.contains("432")) {
            return "携程暂时限制访问，请稍后再试或先取消勾选携程";
        }
        return "未找到符合条件的航班价格（可换日期、登录平台或稍后再试）";
    }

    private static void log(Listener listener, String line) {
        if (listener != null) {
            listener.onLog(line);
        }
    }

    private static void progress(Listener listener, int done, int total) {
        if (listener != null) {
            listener.onProgress(done, total);
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}
