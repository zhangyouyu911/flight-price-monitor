package com.flightpricemonitor.app.view;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 价格变化曲线：左侧价格刻度、单条折线、点选后上方读数。
 */
public class PriceChartView extends View {

    public interface Listener {
        /** 十字线选中变化；未选中时 series 为 null。hits 为当前时间轴上各平台读数。 */
        void onFocusChanged(String series, long timeMillis, float price, List<FocusHit> hits);

        void onVisibilityChanged();
    }

    /** 某平台在当前焦点时刻的最近报价。 */
    public static class FocusHit {
        public final String series;
        public final int color;
        public final long timeMillis;
        public final float price;
        /** 该点来源说明，如平台名；可空。 */
        public final String note;

        public FocusHit(String series, int color, long timeMillis, float price) {
            this(series, color, timeMillis, price, "");
        }

        public FocusHit(String series, int color, long timeMillis, float price, String note) {
            this.series = series;
            this.color = color;
            this.timeMillis = timeMillis;
            this.price = price;
            this.note = note == null ? "" : note;
        }
    }

    public static class Series {
        public final String name;
        public final int color;
        public final List<float[]> points = new ArrayList<>();
        /** 与 points 一一对应的备注（如最低价所属平台）。 */
        public final List<String> notes = new ArrayList<>();

        public Series(String name, int color) {
            this.name = name;
            this.color = color;
        }

        public void add(long timeMillis, double price) {
            add(timeMillis, price, "");
        }

        public void add(long timeMillis, double price, String note) {
            points.add(new float[]{timeMillis, (float) price});
            notes.add(note == null ? "" : note);
        }

        public String noteAt(int index) {
            if (index < 0 || index >= notes.size()) {
                return "";
            }
            String n = notes.get(index);
            return n == null ? "" : n;
        }
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<Series> seriesList = new ArrayList<>();
    private final Set<String> hidden = new HashSet<>();
    private final List<RectF> legendHit = new ArrayList<>();
    private final List<String> legendNames = new ArrayList<>();
    private final List<FocusHit> focusHits = new ArrayList<>();

    private boolean singleDay;
    private long dataXMin;
    private long dataXMax;
    private long viewXMin;
    private long viewXMax;
    private String emptyText = "暂无可展示的历史数据";
    private Listener listener;

    private RectF plot = new RectF();
    private float legendBottom;
    private boolean hasFocus;
    private float focusX;
    private String focusSeries = "";
    private long focusTime;
    private float focusPrice;
    private int focusColor = 0xFF2F6BFF;

    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestureDetector;
    private float lastPanX;
    private boolean panning;
    private boolean scrubbing;

    private final SimpleDateFormat dayFormat = new SimpleDateFormat("M月d日", Locale.CHINA);
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm", Locale.CHINA);
    private final SimpleDateFormat fullFormat =
            new SimpleDateFormat("M月d日 HH:mm", Locale.CHINA);

    public PriceChartView(Context context) {
        this(context, null);
    }

    public PriceChartView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setClickable(true);
        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                zoomAround(detector.getFocusX(), detector.getScaleFactor());
                return true;
            }
        });
        gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDoubleTap(MotionEvent e) {
                resetZoom();
                return true;
            }

            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                if (hitLegend(e.getX(), e.getY())) {
                    return true;
                }
                if (plot.contains(e.getX(), e.getY())) {
                    updateFocusByX(e.getX(), true);
                }
                return true;
            }
        });
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void setData(List<Series> series, boolean singleDay) {
        seriesList.clear();
        if (series != null) {
            for (Series s : series) {
                if (!s.points.isEmpty()) {
                    seriesList.add(s);
                }
            }
        }
        this.singleDay = singleDay;
        recomputeDataBounds();
        viewXMin = dataXMin;
        viewXMax = dataXMax;
        clearChartFocus();
        // 默认选中最新一点，进页就能看清价格
        selectLatestFocus();
        invalidate();
    }

    public void setAxisRange(long startMillis, long endMillis) {
        if (endMillis > startMillis) {
            dataXMin = startMillis;
            dataXMax = endMillis;
            viewXMin = startMillis;
            viewXMax = endMillis;
        }
        invalidate();
    }

    public void setEmptyText(String text) {
        emptyText = text;
        invalidate();
    }

    public void zoomIn() {
        zoomAround(plot.isEmpty() ? getWidth() / 2f : plot.centerX(), 1.25f);
    }

    public void zoomOut() {
        zoomAround(plot.isEmpty() ? getWidth() / 2f : plot.centerX(), 0.8f);
    }

    public void resetZoom() {
        viewXMin = dataXMin;
        viewXMax = dataXMax;
        selectLatestFocus();
        invalidate();
    }

    public boolean isSeriesVisible(String name) {
        return name != null && !hidden.contains(name);
    }

    public void setSeriesVisible(String name, boolean visible) {
        if (name == null) {
            return;
        }
        if (visible) {
            hidden.remove(name);
        } else {
            hidden.add(name);
        }
        if (hasFocus) {
            updateFocusByTime(focusTime, false);
        }
        invalidate();
        if (listener != null) {
            listener.onVisibilityChanged();
        }
    }

    public void toggleSeries(String name) {
        setSeriesVisible(name, !isSeriesVisible(name));
    }

    public float[] visibleStats() {
        List<Series> visible = visibleSeries();
        if (visible.isEmpty()) {
            return null;
        }
        float min = Float.MAX_VALUE;
        float max = -Float.MAX_VALUE;
        double sum = 0;
        int count = 0;
        float latest = Float.NaN;
        long latestT = Long.MIN_VALUE;
        for (Series s : visible) {
            for (float[] pt : s.points) {
                long t = (long) pt[0];
                if (t < viewXMin || t > viewXMax) {
                    continue;
                }
                float y = pt[1];
                min = Math.min(min, y);
                max = Math.max(max, y);
                sum += y;
                count++;
                if (t >= latestT) {
                    latestT = t;
                    latest = y;
                }
            }
        }
        if (count == 0) {
            return null;
        }
        return new float[]{min, max, (float) (sum / count), latest, count};
    }

    /** 当前视野内最低价点的备注（如平台名）；没有则空串。 */
    public String visibleMinNote() {
        List<Series> visible = visibleSeries();
        float min = Float.MAX_VALUE;
        String note = "";
        long minT = Long.MAX_VALUE;
        for (Series s : visible) {
            for (int i = 0; i < s.points.size(); i++) {
                float[] pt = s.points.get(i);
                long t = (long) pt[0];
                if (t < viewXMin || t > viewXMax) {
                    continue;
                }
                float y = pt[1];
                if (y < min || (Math.abs(y - min) < 0.01f && t <= minT)) {
                    min = y;
                    minT = t;
                    note = s.noteAt(i);
                }
            }
        }
        return note == null ? "" : note;
    }

    /** 当前视野内最新价点的备注。 */
    public String visibleLatestNote() {
        List<Series> visible = visibleSeries();
        long latestT = Long.MIN_VALUE;
        String note = "";
        for (Series s : visible) {
            for (int i = 0; i < s.points.size(); i++) {
                float[] pt = s.points.get(i);
                long t = (long) pt[0];
                if (t < viewXMin || t > viewXMax) {
                    continue;
                }
                if (t >= latestT) {
                    latestT = t;
                    note = s.noteAt(i);
                }
            }
        }
        return note == null ? "" : note;
    }

    public long getViewStart() {
        return viewXMin;
    }

    public long getViewEnd() {
        return viewXMax;
    }

    private void selectLatestFocus() {
        List<Series> visible = visibleSeries();
        long latest = Long.MIN_VALUE;
        for (Series s : visible) {
            for (float[] pt : s.points) {
                long t = (long) pt[0];
                if (t >= viewXMin && t <= viewXMax && t > latest) {
                    latest = t;
                }
            }
        }
        if (latest > Long.MIN_VALUE) {
            updateFocusByTime(latest, false);
        } else {
            clearChartFocus();
            notifyFocus();
        }
    }

    private void recomputeDataBounds() {
        long xMin = Long.MAX_VALUE;
        long xMax = Long.MIN_VALUE;
        for (Series s : seriesList) {
            for (float[] pt : s.points) {
                xMin = Math.min(xMin, (long) pt[0]);
                xMax = Math.max(xMax, (long) pt[0]);
            }
        }
        if (xMin == Long.MAX_VALUE) {
            long now = System.currentTimeMillis();
            xMin = now;
            xMax = now + 3600000L;
        }
        if (xMax <= xMin) {
            xMax = xMin + 3600000L;
        }
        if (dataXMax > dataXMin) {
            xMin = Math.min(xMin, dataXMin);
            xMax = Math.max(xMax, dataXMax);
        }
        dataXMin = xMin;
        dataXMax = xMax;
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private List<Series> visibleSeries() {
        List<Series> out = new ArrayList<>();
        for (Series s : seriesList) {
            if (!hidden.contains(s.name) && !s.points.isEmpty()) {
                out.add(s);
            }
        }
        return out;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        gestureDetector.onTouchEvent(event);

        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            lastPanX = event.getX();
            panning = false;
            scrubbing = plot.contains(event.getX(), event.getY());
            getParent().requestDisallowInterceptTouchEvent(true);
            if (scrubbing) {
                updateFocusByX(event.getX(), false);
            }
        } else if (action == MotionEvent.ACTION_MOVE && event.getPointerCount() == 1
                && !scaleDetector.isInProgress()) {
            float dx = event.getX() - lastPanX;
            if (scrubbing) {
                updateFocusByX(event.getX(), false);
                // 已放大时，靠边拖可平移视野
                long full = dataXMax - dataXMin;
                long span = viewXMax - viewXMin;
                if (span < full * 0.98f && Math.abs(dx) > dp(18)) {
                    panning = true;
                    panBy(-dx);
                    lastPanX = event.getX();
                } else {
                    lastPanX = event.getX();
                }
            } else if (Math.abs(dx) > dp(2) || panning) {
                panning = true;
                panBy(-dx);
                lastPanX = event.getX();
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            getParent().requestDisallowInterceptTouchEvent(false);
            panning = false;
            scrubbing = false;
        }
        return true;
    }

    private boolean hitLegend(float x, float y) {
        for (int i = 0; i < legendHit.size(); i++) {
            if (legendHit.get(i).contains(x, y)) {
                toggleSeries(legendNames.get(i));
                return true;
            }
        }
        return false;
    }

    private void zoomAround(float focusPx, float factor) {
        if (plot.width() <= 0 || dataXMax <= dataXMin) {
            return;
        }
        long span = viewXMax - viewXMin;
        if (span <= 0) {
            return;
        }
        double ratio = (focusPx - plot.left) / plot.width();
        ratio = Math.max(0, Math.min(1, ratio));
        long focusT = viewXMin + (long) (span * ratio);
        long newSpan = (long) (span / factor);
        long minSpan = singleDay ? 30L * 60L * 1000L : 12L * 3600L * 1000L;
        long maxSpan = Math.max(dataXMax - dataXMin, minSpan);
        newSpan = Math.max(minSpan, Math.min(maxSpan, newSpan));
        long newMin = focusT - (long) (newSpan * ratio);
        long newMax = newMin + newSpan;
        if (newMin < dataXMin) {
            newMin = dataXMin;
            newMax = newMin + newSpan;
        }
        if (newMax > dataXMax) {
            newMax = dataXMax;
            newMin = newMax - newSpan;
            if (newMin < dataXMin) {
                newMin = dataXMin;
            }
        }
        viewXMin = newMin;
        viewXMax = newMax;
        if (hasFocus) {
            updateFocusByTime(focusTime, false);
        }
        invalidate();
        if (listener != null) {
            listener.onVisibilityChanged();
        }
    }

    private void panBy(float distanceXPx) {
        if (plot.width() <= 0) {
            return;
        }
        long span = viewXMax - viewXMin;
        if (span <= 0 || span >= dataXMax - dataXMin) {
            return;
        }
        long delta = (long) (span * (distanceXPx / plot.width()));
        long newMin = viewXMin + delta;
        long newMax = viewXMax + delta;
        if (newMin < dataXMin) {
            newMin = dataXMin;
            newMax = newMin + span;
        }
        if (newMax > dataXMax) {
            newMax = dataXMax;
            newMin = newMax - span;
            if (newMin < dataXMin) {
                newMin = dataXMin;
            }
        }
        viewXMin = newMin;
        viewXMax = newMax;
        if (hasFocus) {
            updateFocusByTime(focusTime, false);
        }
        invalidate();
    }

    private void updateFocusByX(float x, boolean toggleOffOutside) {
        if (visibleSeries().isEmpty() || plot.width() <= 0) {
            clearChartFocus();
            notifyFocus();
            invalidate();
            return;
        }
        if (toggleOffOutside && !plot.contains(x, plot.centerY())) {
            // 点空白外：保留焦点，方便对照读数
            return;
        }
        long spanX = viewXMax - viewXMin;
        float clamped = Math.max(plot.left, Math.min(plot.right, x));
        long t = spanX <= 0 ? viewXMin
                : viewXMin + (long) (spanX * ((clamped - plot.left) / plot.width()));
        updateFocusByTime(t, false);
    }

    private void updateFocusByTime(long targetTime, boolean unused) {
        List<Series> visible = visibleSeries();
        if (visible.isEmpty()) {
            clearChartFocus();
            notifyFocus();
            invalidate();
            return;
        }
        focusHits.clear();
        long spanX = Math.max(1, viewXMax - viewXMin);
        FocusHit primary = null;
        long bestAbs = Long.MAX_VALUE;

        for (Series s : visible) {
            float[] nearest = null;
            int nearestIdx = -1;
            long nearestAbs = Long.MAX_VALUE;
            for (int i = 0; i < s.points.size(); i++) {
                float[] pt = s.points.get(i);
                long t = (long) pt[0];
                if (t < viewXMin - spanX || t > viewXMax + spanX) {
                    continue;
                }
                long abs = Math.abs(t - targetTime);
                if (abs < nearestAbs) {
                    nearestAbs = abs;
                    nearest = pt;
                    nearestIdx = i;
                }
            }
            if (nearest == null) {
                continue;
            }
            FocusHit hit = new FocusHit(s.name, s.color, (long) nearest[0], nearest[1],
                    s.noteAt(nearestIdx));
            focusHits.add(hit);
            if (nearestAbs < bestAbs) {
                bestAbs = nearestAbs;
                primary = hit;
            }
        }
        if (primary == null) {
            clearChartFocus();
            notifyFocus();
            invalidate();
            return;
        }
        hasFocus = true;
        focusSeries = primary.series;
        focusTime = primary.timeMillis;
        focusPrice = primary.price;
        focusColor = primary.color;
        focusX = plot.left + plot.width()
                * ((focusTime - viewXMin) / (float) Math.max(1, viewXMax - viewXMin));
        focusX = Math.max(plot.left, Math.min(plot.right, focusX));
        notifyFocus();
        invalidate();
    }

    private void clearChartFocus() {
        hasFocus = false;
        focusSeries = "";
        focusTime = 0;
        focusPrice = 0;
        focusHits.clear();
    }

    private void notifyFocus() {
        if (listener == null) {
            return;
        }
        if (!hasFocus) {
            listener.onFocusChanged(null, 0, 0, null);
        } else {
            listener.onFocusChanged(focusSeries, focusTime, focusPrice,
                    new ArrayList<>(focusHits));
        }
    }

    private double[] yRangeForView(List<Series> visible) {
        double yMin = Double.MAX_VALUE;
        double yMax = -Double.MAX_VALUE;
        for (Series s : visible) {
            for (float[] pt : s.points) {
                long t = (long) pt[0];
                if (t < viewXMin || t > viewXMax) {
                    continue;
                }
                yMin = Math.min(yMin, pt[1]);
                yMax = Math.max(yMax, pt[1]);
            }
        }
        if (yMin == Double.MAX_VALUE) {
            return new double[]{0, 1000};
        }
        if (yMax - yMin < 20) {
            double mid = (yMin + yMax) / 2;
            yMin = mid - 40;
            yMax = mid + 40;
        } else {
            double pad = Math.max(20, (yMax - yMin) * 0.08);
            yMin -= pad;
            yMax += pad;
        }
        if (yMin < 0) {
            yMin = 0;
        }
        return niceRange(yMin, yMax);
    }

    /** 把价格轴对齐到易读整数刻度。 */
    private static double[] niceRange(double min, double max) {
        if (max <= min) {
            max = min + 100;
        }
        double span = max - min;
        double rough = span / 4.0;
        double mag = Math.pow(10, Math.floor(Math.log10(Math.max(rough, 1))));
        double residual = rough / mag;
        double step;
        if (residual <= 1) {
            step = 1 * mag;
        } else if (residual <= 2) {
            step = 2 * mag;
        } else if (residual <= 5) {
            step = 5 * mag;
        } else {
            step = 10 * mag;
        }
        double niceMin = Math.floor(min / step) * step;
        double niceMax = Math.ceil(max / step) * step;
        if (niceMax <= niceMin) {
            niceMax = niceMin + step * 4;
        }
        return new double[]{niceMin, niceMax, step};
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        List<Series> allForLegend = new ArrayList<>();
        for (Series s : seriesList) {
            if (!s.points.isEmpty()) {
                allForLegend.add(s);
            }
        }
        if (allForLegend.isEmpty()) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF8B95A8);
            paint.setTextSize(dp(14));
            paint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(emptyText, getWidth() / 2f, getHeight() / 2f, paint);
            return;
        }

        legendBottom = drawLegend(canvas, allForLegend);

        float padLeft = dp(56);
        float padRight = dp(14);
        float padTop = legendBottom + dp(8);
        float padBottom = dp(30);
        plot = new RectF(padLeft, padTop, getWidth() - padRight, getHeight() - padBottom);
        if (plot.height() <= dp(40) || plot.width() <= dp(40)) {
            return;
        }

        // 焦点 X 随 plot 尺寸刷新
        if (hasFocus && viewXMax > viewXMin) {
            focusX = plot.left + plot.width()
                    * ((focusTime - viewXMin) / (float) (viewXMax - viewXMin));
            focusX = Math.max(plot.left, Math.min(plot.right, focusX));
        }

        List<Series> visible = visibleSeries();
        if (visible.isEmpty()) {
            paint.setColor(0xFF8B95A8);
            paint.setTextSize(dp(13));
            paint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText("暂无可见数据", getWidth() / 2f, plot.centerY(), paint);
            return;
        }

        long xMin = viewXMin;
        long xMax = viewXMax;
        if (xMax <= xMin) {
            xMax = xMin + 1;
        }
        double[] yr = yRangeForView(visible);
        double yMin = yr[0];
        double yMax = yr[1];
        double yStep = yr.length > 2 ? yr[2] : (yMax - yMin) / 4;

        drawPlotBg(canvas, plot);
        drawGrid(canvas, plot, yMin, yMax, yStep);
        drawXAxis(canvas, plot, xMin, xMax);

        canvas.save();
        canvas.clipRect(plot.left, plot.top - dp(2), plot.right, plot.bottom + dp(2));
        for (Series s : visible) {
            drawSeries(canvas, plot, s, xMin, xMax, yMin, yMax);
        }
        canvas.restore();

        if (hasFocus) {
            drawFocus(canvas, plot, yMin, yMax);
        }
    }

    private void drawPlotBg(Canvas canvas, RectF plot) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFFF8FAFD);
        canvas.drawRoundRect(plot, dp(10), dp(10), paint);
    }

    private float drawLegend(Canvas canvas, List<Series> all) {
        legendHit.clear();
        legendNames.clear();
        // 单条「最低价」曲线不占图例空间，把高度留给坐标轴与点
        if (all.size() <= 1) {
            return dp(4);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setTextSize(dp(12));
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setTextAlign(Paint.Align.LEFT);
        float x = dp(2);
        float y = dp(18);
        float rowHeight = dp(24);
        float dotRadius = dp(5);
        for (Series s : all) {
            boolean on = !hidden.contains(s.name);
            float textWidth = paint.measureText(s.name);
            float itemWidth = dotRadius * 2 + dp(6) + textWidth + dp(16);
            if (x > dp(2) && x + itemWidth > getWidth() - dp(4)) {
                x = dp(2);
                y += rowHeight;
            }
            paint.setColor(on ? s.color : 0xFFD0D5DE);
            canvas.drawCircle(x + dotRadius, y - dp(4), dotRadius, paint);
            if (on) {
                paint.setColor(0xFFFFFFFF);
                canvas.drawCircle(x + dotRadius, y - dp(4), dp(2), paint);
            }
            paint.setColor(on ? 0xFF1F2937 : 0xFFB0B6C2);
            canvas.drawText(s.name, x + dotRadius * 2 + dp(6), y, paint);
            legendHit.add(new RectF(x - dp(4), y - dp(16), x + itemWidth, y + dp(6)));
            legendNames.add(s.name);
            x += itemWidth;
        }
        paint.setTypeface(Typeface.DEFAULT);
        return y + dp(6);
    }

    private void drawGrid(Canvas canvas, RectF plot, double yMin, double yMax, double step) {
        paint.setPathEffect(null);
        paint.setTextAlign(Paint.Align.RIGHT);
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setTextSize(dp(11));

        if (step <= 0) {
            step = (yMax - yMin) / 4;
        }
        int guard = 0;
        for (double v = yMin; v <= yMax + step * 0.01 && guard < 12; v += step, guard++) {
            float y = yToPx(plot, v, yMin, yMax);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1));
            paint.setColor(Math.abs(v - yMin) < 0.01 ? 0xFFD8DEE8 : 0xFFE8ECF3);
            canvas.drawLine(plot.left, y, plot.right, y, paint);

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF4B5565);
            canvas.drawText(formatPrice(v), plot.left - dp(8), y + dp(4), paint);
        }
        paint.setTypeface(Typeface.DEFAULT);
        paint.setTextAlign(Paint.Align.LEFT);
    }

    private void drawXAxis(Canvas canvas, RectF plot, long xMin, long xMax) {
        paint.setStyle(Paint.Style.FILL);
        paint.setTextSize(dp(11));
        paint.setColor(0xFF4B5565);
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        int ticks = 4;
        long span = xMax - xMin;
        for (int i = 0; i <= ticks; i++) {
            float x = plot.left + plot.width() * i / ticks;
            long t = xMin + (span <= 0 ? 0 : span * i / ticks);
            String label;
            if (singleDay) {
                label = timeFormat.format(new Date(t));
            } else if (span <= 2L * 24 * 3600 * 1000) {
                label = fullFormat.format(new Date(t));
            } else {
                label = dayFormat.format(new Date(t));
            }
            paint.setTextAlign(i == 0 ? Paint.Align.LEFT
                    : (i == ticks ? Paint.Align.RIGHT : Paint.Align.CENTER));
            canvas.drawText(label, x, plot.bottom + dp(18), paint);
        }
        paint.setTypeface(Typeface.DEFAULT);
        paint.setTextAlign(Paint.Align.LEFT);
    }

    private float yToPx(RectF plot, double value, double yMin, double yMax) {
        float spanY = (float) Math.max(1e-3, yMax - yMin);
        return (float) (plot.bottom - plot.height() * (value - yMin) / spanY);
    }

    private void drawSeries(Canvas canvas, RectF plot, Series s,
                            long xMin, long xMax, double yMin, double yMax) {
        float spanX = Math.max(1, xMax - xMin);
        Path line = new Path();
        Path fill = new Path();
        boolean started = false;
        List<float[]> drawn = new ArrayList<>();
        float lastX = 0;

        for (float[] pt : s.points) {
            long t = (long) pt[0];
            if (t < xMin - (xMax - xMin) || t > xMax + (xMax - xMin)) {
                continue;
            }
            float x = plot.left + plot.width() * (t - xMin) / spanX;
            float y = yToPx(plot, pt[1], yMin, yMax);
            if (!started) {
                line.moveTo(x, y);
                fill.moveTo(x, plot.bottom);
                fill.lineTo(x, y);
                started = true;
            } else {
                line.lineTo(x, y);
                fill.lineTo(x, y);
            }
            lastX = x;
            if (t >= xMin && t <= xMax) {
                drawn.add(new float[]{x, y, pt[1]});
            }
        }
        if (!started) {
            return;
        }
        fill.lineTo(lastX, plot.bottom);
        fill.close();

        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setShader(new LinearGradient(
                0, plot.top, 0, plot.bottom,
                (s.color & 0x00FFFFFF) | 0x28000000,
                (s.color & 0x00FFFFFF) | 0x05000000,
                Shader.TileMode.CLAMP));
        canvas.drawPath(fill, fillPaint);
        fillPaint.setShader(null);

        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(dp(2.6f));
        linePaint.setStrokeJoin(Paint.Join.ROUND);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setColor(s.color);
        canvas.drawPath(line, linePaint);

        // 点上不贴价签，价格看左侧刻度；选中点由 drawFocus 高亮
        for (float[] d : drawn) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFFFFFFFF);
            canvas.drawCircle(d[0], d[1], dp(5f), paint);
            paint.setColor(s.color);
            canvas.drawCircle(d[0], d[1], dp(3.2f), paint);
        }
    }

    private void drawFocus(Canvas canvas, RectF plot, double yMin, double yMax) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1.2f));
        paint.setColor(0xFF9AA3B2);
        paint.setPathEffect(new DashPathEffect(new float[]{dp(5), dp(4)}, 0));
        canvas.drawLine(focusX, plot.top, focusX, plot.bottom, paint);
        paint.setPathEffect(null);

        // 水平参考线对齐左侧价格刻度
        float hy = yToPx(plot, focusPrice, yMin, yMax);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1f));
        paint.setColor(0x669AA3B2);
        paint.setPathEffect(new DashPathEffect(new float[]{dp(4), dp(4)}, 0));
        canvas.drawLine(plot.left, hy, plot.right, hy, paint);
        paint.setPathEffect(null);

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFFFFFFFF);
        canvas.drawCircle(focusX, hy, dp(8), paint);
        paint.setColor(focusColor);
        canvas.drawCircle(focusX, hy, dp(5), paint);

        // 左侧刻度旁标出当前点价格，对应 Y 轴
        String tag = "¥" + Math.round(focusPrice);
        paint.setTextSize(dp(11));
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setTextAlign(Paint.Align.RIGHT);
        paint.setColor(focusColor);
        canvas.drawText(tag, plot.left - dp(8), hy + dp(4), paint);
        paint.setTypeface(Typeface.DEFAULT);
        paint.setTextAlign(Paint.Align.LEFT);
    }

    private static String formatPrice(double v) {
        long n = Math.round(v);
        if (n >= 10000) {
            return "¥" + n;
        }
        return "¥" + n;
    }
}
