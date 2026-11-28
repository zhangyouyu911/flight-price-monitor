package com.flightpricemonitor.app.ui;

import android.app.Activity;
import android.app.DatePickerDialog;
import android.os.Bundle;
import android.widget.DatePicker;
import android.widget.TextView;
import android.widget.Toast;

import com.flightpricemonitor.app.R;
import com.flightpricemonitor.app.data.Config;
import com.flightpricemonitor.app.data.ConfigStore;
import com.flightpricemonitor.app.data.FlightPrice;
import com.flightpricemonitor.app.data.PriceRepo;
import com.flightpricemonitor.app.util.FeeUtil;
import com.flightpricemonitor.app.view.PriceChartView;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * 航线历史价格变化曲线：取各时刻/每日最低价，单条折线；点选后上方显示具体价格。
 */
public class TrendActivity extends Activity {

    private final SimpleDateFormat dayFormat =
            new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA);
    private final SimpleDateFormat timeFormat =
            new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA);
    private final SimpleDateFormat focusFormat =
            new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);

    private final Calendar startCal = Calendar.getInstance();
    private final Calendar endCal = Calendar.getInstance();

    private PriceRepo repo;
    private Config config;
    private PriceChartView chart;
    private TextView tvSub;
    private TextView tvStart;
    private TextView tvEnd;
    private TextView tvStats;
    private TextView tvFocus;
    private TextView tvFocusPrice;
    private TextView chipToday;
    private TextView chip7d;
    private TextView chip30d;
    private TextView chipAll;

    private String from;
    private String to;
    private String date;
    /** 当前快捷选项：today / 7d / 30d / all / custom */
    private String activeRange = "30d";
    private long dataEarliest = -1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_trend);
        setTitle("价格曲线");

        from = getIntent().getStringExtra("from");
        to = getIntent().getStringExtra("to");
        date = getIntent().getStringExtra("date");
        String label = getIntent().getStringExtra("label");

        repo = new PriceRepo(this);
        config = new ConfigStore(this).load();
        chart = findViewById(R.id.chart_trend);
        tvSub = findViewById(R.id.tv_trend_sub);
        tvStart = findViewById(R.id.tv_trend_start);
        tvEnd = findViewById(R.id.tv_trend_end);
        tvStats = findViewById(R.id.tv_trend_stats);
        tvFocus = findViewById(R.id.tv_trend_focus);
        tvFocusPrice = findViewById(R.id.tv_trend_focus_price);
        chipToday = findViewById(R.id.chip_today);
        chip7d = findViewById(R.id.chip_7d);
        chip30d = findViewById(R.id.chip_30d);
        chipAll = findViewById(R.id.chip_all);

        ((TextView) findViewById(R.id.tv_trend_route))
                .setText(label == null ? "价格曲线" : label);

        chipToday.setOnClickListener(v -> applyPreset("today"));
        chip7d.setOnClickListener(v -> applyPreset("7d"));
        chip30d.setOnClickListener(v -> applyPreset("30d"));
        chipAll.setOnClickListener(v -> applyPreset("all"));

        tvStart.setOnClickListener(v -> pickDate(true));
        tvEnd.setOnClickListener(v -> pickDate(false));

        findViewById(R.id.btn_zoom_in).setOnClickListener(v -> chart.zoomIn());
        findViewById(R.id.btn_zoom_out).setOnClickListener(v -> chart.zoomOut());
        findViewById(R.id.btn_zoom_reset).setOnClickListener(v -> {
            chart.resetZoom();
            refreshStats();
        });

        chart.setListener(new PriceChartView.Listener() {
            @Override
            public void onFocusChanged(String series, long timeMillis, float price,
                                       java.util.List<PriceChartView.FocusHit> hits) {
                renderFocus(series, timeMillis, price, hits);
            }

            @Override
            public void onVisibilityChanged() {
                refreshStats();
            }
        });

        probeEarliest();
        applyPreset("30d");
    }

    /** 探测该航线最早一条记录，供「全部」使用。 */
    private void probeEarliest() {
        dataEarliest = -1;
        List<FlightPrice> all = repo.range(from, to, date,
                "2000-01-01 00:00:00", "2099-12-31 23:59:59");
        for (FlightPrice p : all) {
            long t = parseTime(p.fetchedAt);
            if (t > 0 && (dataEarliest < 0 || t < dataEarliest)) {
                dataEarliest = t;
            }
        }
    }

    private void applyPreset(String key) {
        activeRange = key;
        Calendar now = Calendar.getInstance();
        clearTime(now);
        endCal.setTimeInMillis(now.getTimeInMillis());

        if ("today".equals(key)) {
            startCal.setTimeInMillis(now.getTimeInMillis());
        } else if ("7d".equals(key)) {
            startCal.setTimeInMillis(now.getTimeInMillis());
            startCal.add(Calendar.DAY_OF_MONTH, -6);
        } else if ("30d".equals(key)) {
            startCal.setTimeInMillis(now.getTimeInMillis());
            startCal.add(Calendar.DAY_OF_MONTH, -29);
        } else if ("all".equals(key)) {
            if (dataEarliest > 0) {
                startCal.setTimeInMillis(dataEarliest);
                clearTime(startCal);
            } else {
                startCal.setTimeInMillis(now.getTimeInMillis());
                startCal.add(Calendar.DAY_OF_MONTH, -29);
            }
        }
        highlightChips();
        renderDates();
        reload();
    }

    private void highlightChips() {
        styleChip(chipToday, "today".equals(activeRange));
        styleChip(chip7d, "7d".equals(activeRange));
        styleChip(chip30d, "30d".equals(activeRange));
        styleChip(chipAll, "all".equals(activeRange));
    }

    private void styleChip(TextView chip, boolean on) {
        chip.setBackgroundResource(on ? R.drawable.bg_chip_active : R.drawable.bg_chip);
        chip.setTextColor(getColor(on ? R.color.white : R.color.brand));
    }

    private static void clearTime(Calendar c) {
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
    }

    private void renderDates() {
        tvStart.setText(dayFormat.format(startCal.getTime()));
        tvEnd.setText(dayFormat.format(endCal.getTime()));
    }

    private void pickDate(boolean isStart) {
        final Calendar init = isStart ? startCal : endCal;
        DatePickerDialog dialog = new DatePickerDialog(this, (view, year, month, day) -> {
            Calendar picked = Calendar.getInstance();
            picked.set(year, month, day, 0, 0, 0);
            picked.set(Calendar.MILLISECOND, 0);
            if (isStart) {
                if (picked.after(endCal)) {
                    Toast.makeText(this, "开始日期不能晚于结束日期", Toast.LENGTH_SHORT).show();
                    return;
                }
                startCal.setTimeInMillis(picked.getTimeInMillis());
            } else {
                if (picked.before(startCal)) {
                    Toast.makeText(this, "结束日期不能早于开始日期", Toast.LENGTH_SHORT).show();
                    return;
                }
                endCal.setTimeInMillis(picked.getTimeInMillis());
            }
            activeRange = "custom";
            highlightChips();
            renderDates();
            reload();
        }, init.get(Calendar.YEAR), init.get(Calendar.MONTH), init.get(Calendar.DAY_OF_MONTH));

        DatePicker picker = dialog.getDatePicker();
        Calendar today = Calendar.getInstance();
        today.set(Calendar.HOUR_OF_DAY, 23);
        today.set(Calendar.MINUTE, 59);
        today.set(Calendar.SECOND, 59);
        picker.setMaxDate(today.getTimeInMillis());
        if (!isStart) {
            picker.setMinDate(startCal.getTimeInMillis());
        }
        dialog.show();
    }

    private void reload() {
        String startDay = dayFormat.format(startCal.getTime());
        String endDay = dayFormat.format(endCal.getTime());
        boolean singleDay = startDay.equals(endDay);

        List<FlightPrice> rows = repo.range(from, to, date,
                startDay + " 00:00:00", endDay + " 23:59:59");

        List<PriceChartView.Series> data = new ArrayList<>();
        int pointCount = 0;
        if (singleDay) {
            tvSub.setText("今日价格变化 · " + startDay + " · " + feeModeLabel());
            buildSingleDay(rows, data);
            chart.setEmptyText("今天还没有抓取到价格");
            chart.setAxisRange(startCal.getTimeInMillis(),
                    startCal.getTimeInMillis() + 24L * 3600L * 1000L);
        } else {
            tvSub.setText("每日最低价 · " + startDay + " 至 " + endDay
                    + " · " + feeModeLabel());
            buildDaily(rows, data);
            chart.setEmptyText("所选日期内还没有历史价格");
            chart.setAxisRange(startCal.getTimeInMillis(),
                    endCal.getTimeInMillis() + 24L * 3600L * 1000L - 1000L);
        }
        for (PriceChartView.Series s : data) {
            pointCount += s.points.size();
        }
        chart.setData(data, singleDay);
        if (pointCount == 0) {
            tvStats.setText("暂无数据。先在主页点「立即抓取」，积累几天后再看曲线更有意义。");
            tvFocusPrice.setText("—");
            tvFocus.setText("按住曲线左右滑动，可看清每个点的价格");
        } else {
            refreshStats();
        }
    }

    private void renderFocus(String series, long timeMillis, float price,
                             java.util.List<PriceChartView.FocusHit> hits) {
        if (series == null || price <= 0) {
            tvFocusPrice.setText("—");
            tvFocus.setText("点选或滑动曲线上的点，上方显示该点价格与平台");
            return;
        }
        String plat = "";
        if (hits != null && !hits.isEmpty()) {
            PriceChartView.FocusHit h = hits.get(0);
            if (h.note != null && !h.note.isEmpty()) {
                plat = h.note;
            } else if (h.series != null && !"最低价".equals(h.series)) {
                plat = h.series;
            }
        }
        if (!plat.isEmpty()) {
            tvFocusPrice.setText(String.format(Locale.CHINA, "¥%.0f · %s", price, plat));
        } else {
            tvFocusPrice.setText(String.format(Locale.CHINA, "¥%.0f", price));
        }
        tvFocus.setText(focusFormat.format(new Date(timeMillis))
                + (plat.isEmpty() ? "" : (" · " + plat + "最低"))
                + " · " + feeModeLabel());
    }

    /** 与监控页「含机建燃油」开关一致。 */
    private String feeModeLabel() {
        return FeeUtil.enabled(config) ? "含机建燃油" : "未含机建燃油";
    }

    /** 曲线用展示价：跟随设置是否加机建燃油。 */
    private double displayPrice(FlightPrice p) {
        if (p == null) {
            return 0;
        }
        return FeeUtil.totalOf(config, p);
    }

    private void refreshStats() {
        float[] st = chart.visibleStats();
        if (st == null) {
            tvStats.setText("当前范围暂无数据");
            return;
        }
        float min = st[0];
        float max = st[1];
        float avg = st[2];
        float latest = st[3];
        int count = st.length > 4 ? Math.round(st[4]) : 0;
        String minPlat = chart.visibleMinNote();
        String latestPlat = chart.visibleLatestNote();
        String minPart = minPlat.isEmpty()
                ? String.format(Locale.CHINA, "最低 ¥%.0f", min)
                : String.format(Locale.CHINA, "最低 ¥%.0f（%s）", min, minPlat);
        String latestPart = latestPlat.isEmpty()
                ? String.format(Locale.CHINA, "最新 ¥%.0f", latest)
                : String.format(Locale.CHINA, "最新 ¥%.0f（%s）", latest, latestPlat);
        tvStats.setText(String.format(Locale.CHINA,
                "%s · 最高 ¥%.0f · 均价 ¥%.0f · %s · %d 个点",
                minPart, max, avg, latestPart, count));
    }

    /** 多天：每天取各平台中的最低展示价，并记下该价来自哪个平台。 */
    private void buildDaily(List<FlightPrice> rows, List<PriceChartView.Series> data) {
        TreeMap<String, Double> byDay = new TreeMap<>();
        Map<String, String> platByDay = new HashMap<>();
        for (FlightPrice p : rows) {
            if (p == null || p.fetchedAt == null || p.fetchedAt.length() < 10 || p.price < 100) {
                continue;
            }
            String day = p.fetchedAt.substring(0, 10);
            double show = displayPrice(p);
            Double old = byDay.get(day);
            if (old == null || show < old) {
                byDay.put(day, show);
                platByDay.put(day, Config.platformLabel(p.platform));
            }
        }
        if (byDay.isEmpty()) {
            return;
        }
        PriceChartView.Series series = new PriceChartView.Series("最低价", 0xFF2F6BFF);
        for (Map.Entry<String, Double> e : byDay.entrySet()) {
            String plat = platByDay.get(e.getKey());
            series.add(parseDay(e.getKey()), e.getValue(), plat == null ? "" : plat);
        }
        data.add(series);
    }

    /** 单天：按时间取当时最低展示价，并记下平台；价格未变则合并点。 */
    private void buildSingleDay(List<FlightPrice> rows, List<PriceChartView.Series> data) {
        TreeMap<Long, Double> byTime = new TreeMap<>();
        Map<Long, String> platByTime = new HashMap<>();
        for (FlightPrice p : rows) {
            if (p == null || p.price < 100) {
                continue;
            }
            long time = parseTime(p.fetchedAt);
            if (time <= 0) {
                continue;
            }
            long bucket = time / 60000L * 60000L;
            double show = displayPrice(p);
            Double old = byTime.get(bucket);
            if (old == null || show < old) {
                byTime.put(bucket, show);
                platByTime.put(bucket, Config.platformLabel(p.platform));
            }
        }
        if (byTime.isEmpty()) {
            return;
        }
        PriceChartView.Series series = new PriceChartView.Series("最低价", 0xFF2F6BFF);
        double last = Double.NaN;
        for (Map.Entry<Long, Double> e : byTime.entrySet()) {
            double price = e.getValue();
            if (!Double.isNaN(last) && Math.abs(price - last) < 0.5) {
                continue;
            }
            String plat = platByTime.get(e.getKey());
            series.add(e.getKey(), price, plat == null ? "" : plat);
            last = price;
        }
        if (!series.points.isEmpty()) {
            data.add(series);
        }
    }

    private long parseDay(String day) {
        try {
            Date d = dayFormat.parse(day);
            return d == null ? 0 : d.getTime() + 12L * 3600L * 1000L;
        } catch (ParseException e) {
            return 0;
        }
    }

    private long parseTime(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        try {
            Date d = timeFormat.parse(text);
            return d == null ? 0 : d.getTime();
        } catch (ParseException e) {
            // 也可能只有日期
            try {
                Date d = dayFormat.parse(text.substring(0, Math.min(10, text.length())));
                return d == null ? 0 : d.getTime();
            } catch (Exception ignored) {
                return 0;
            }
        }
    }
}
