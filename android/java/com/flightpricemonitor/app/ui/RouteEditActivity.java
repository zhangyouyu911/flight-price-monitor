package com.flightpricemonitor.app.ui;

import android.app.Activity;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.graphics.Rect;
import android.os.Bundle;
import android.text.Editable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.Filter;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.flightpricemonitor.app.R;
import com.flightpricemonitor.app.data.CityMap;
import com.flightpricemonitor.app.data.Config;
import com.flightpricemonitor.app.data.ConfigStore;
import com.flightpricemonitor.app.data.FlightPrice;
import com.flightpricemonitor.app.data.PriceRepo;
import com.flightpricemonitor.app.data.Route;
import com.flightpricemonitor.app.util.FormatUtil;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 新增 / 编辑一条监控航线。 */
public class RouteEditActivity extends Activity {

    private static final Pattern TIME_PATTERN = Pattern.compile(
            "^\\s*(\\d{1,2})\\s*[:：.\\-]?\\s*(\\d{1,2})?\\s*$");

    private ConfigStore store;
    private int index = -1;

    private AutoCompleteTextView etFrom;
    private AutoCompleteTextView etTo;
    private AutoCompleteTextView etFromExtra;
    private AutoCompleteTextView etCompareTo;
    private TextView tvDepFrom;
    private TextView tvDepTo;
    private EditText etThreshold;
    private CheckBox cbThresholdUnlimited;
    private CheckBox cbCompare;
    private CheckBox cbReturn;
    private CheckBox cbReturnOther;
    private AutoCompleteTextView etReturnFrom;
    private View llCompare;
    private View llReturn;
    private View llReturnFrom;
    private LinearLayout containerDates;
    private LinearLayout containerReturnDates;
    private LinearLayout containerExtraFrom;
    private TextView tvThresholdHint;
    private TextView tvPricePreview;
    private PriceRepo priceRepo;
    private boolean bindingThreshold;

    private final List<String> outDates = new ArrayList<>();
    private final List<String> backDates = new ArrayList<>();
    /** 额外的出发城市（主出发城市之外）。 */
    private final List<String> extraFroms = new ArrayList<>();
    /** 全局只能选中一个日期（去程或返程），下方时刻/价格即改该方向。 */
    private String selectedDate;
    private boolean selectedIsReturn;
    private String outDepFrom = "";
    private String outDepTo = "";
    private String backDepFrom = "";
    private String backDepTo = "";
    /** ≤0 表示不限。 */
    private double outThreshold = 0;
    private double backThreshold = 0;
    private TextView tvPrefHint;
    private View sectionPref;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_route_edit);

        store = new ConfigStore(this);
        priceRepo = new PriceRepo(this);
        index = getIntent().getIntExtra("index", -1);

        etFrom = findViewById(R.id.et_from);
        etTo = findViewById(R.id.et_to);
        etCompareTo = findViewById(R.id.et_compare_to);
        etReturnFrom = findViewById(R.id.et_return_from);
        etFromExtra = findViewById(R.id.et_from_extra);
        bindCityPicker(etFrom, "出发城市");
        bindCityPicker(etTo, "到达城市");
        bindCityPicker(etCompareTo, "对比目的地");
        bindCityPicker(etReturnFrom, "返程出发城市");
        bindCityPicker(etFromExtra, "出发城市");
        containerExtraFrom = findViewById(R.id.container_extra_from);
        findViewById(R.id.btn_add_from_extra).setOnClickListener(v -> addExtraFrom());
        etFromExtra.setOnEditorActionListener((v, actionId, event) -> {
            addExtraFrom();
            return true;
        });
        tvDepFrom = findViewById(R.id.et_dep_from);
        tvDepTo = findViewById(R.id.et_dep_to);
        etThreshold = findViewById(R.id.et_threshold);
        cbThresholdUnlimited = findViewById(R.id.cb_threshold_unlimited);
        cbCompare = findViewById(R.id.cb_compare);
        cbReturn = findViewById(R.id.cb_return);
        cbReturnOther = findViewById(R.id.cb_return_other_city);
        llCompare = findViewById(R.id.ll_compare);
        llReturn = findViewById(R.id.ll_return);
        llReturnFrom = findViewById(R.id.ll_return_from);
        containerDates = findViewById(R.id.container_dates);
        containerReturnDates = findViewById(R.id.container_return_dates);
        findViewById(R.id.btn_add_out_date).setOnClickListener(v ->
                showAddDatePicker(containerDates, outDates, false));
        findViewById(R.id.btn_add_return_date).setOnClickListener(v ->
                showAddDatePicker(containerReturnDates, backDates, true));
        tvPrefHint = findViewById(R.id.tv_pref_hint);
        sectionPref = findViewById(R.id.section_pref);
        tvThresholdHint = findViewById(R.id.tv_threshold_hint);
        tvPricePreview = findViewById(R.id.tv_price_preview);

        cbThresholdUnlimited.setOnCheckedChangeListener((buttonView, checked) -> {
            if (bindingThreshold) {
                return;
            }
            etThreshold.setEnabled(!checked);
            etThreshold.setAlpha(checked ? 0.45f : 1f);
            if (checked) {
                etThreshold.setText("");
            }
            commitThresholdDraft();
            updateThresholdHint();
        });
        findViewById(R.id.btn_query_price).setOnClickListener(v -> queryCurrentPrices());
        findViewById(R.id.btn_apply_both).setOnClickListener(v -> applyThresholdToBoth());

        cbCompare.setOnCheckedChangeListener((buttonView, checked) ->
                llCompare.setVisibility(checked ? View.VISIBLE : View.GONE));

        cbReturnOther.setOnCheckedChangeListener((buttonView, checked) -> {
            llReturnFrom.setVisibility(checked ? View.VISIBLE : View.GONE);
            if (checked && etReturnFrom.getText().toString().trim().isEmpty()) {
                // 默认预填到达城市，用户再改成实际返程城市
                etReturnFrom.setText(etTo.getText().toString().trim());
            }
        });

        cbReturn.setOnCheckedChangeListener((buttonView, checked) -> {
            llReturn.setVisibility(checked ? View.VISIBLE : View.GONE);
            if (checked) {
                renderDateChips(containerReturnDates, backDates, true);
            } else {
                if (selectedIsReturn) {
                    commitTimeDraft();
                    selectedDate = outDates.isEmpty() ? null : outDates.get(0);
                    selectedIsReturn = false;
                    loadTimeDraftToFields();
                    renderDateChips(containerDates, outDates, false);
                }
                updatePrefHint();
            }
        });

        bindTimeField(tvDepFrom, 8, 0);
        bindTimeField(tvDepTo, 22, 0);

        if (index >= 0) {
            Config config = store.load();
            if (index < config.routes.size()) {
                Route route = config.routes.get(index);
                // 输入框只显示城市名，方便改选；机场名只在下拉里灰色展示
                etFrom.setText(route.fromName);
                etTo.setText(route.toName);
                extraFroms.clear();
                if (route.extraFromNames != null) {
                    extraFroms.addAll(route.extraFromNames);
                }
                boolean compareOn = route.hasCompare();
                cbCompare.setChecked(compareOn);
                llCompare.setVisibility(compareOn ? View.VISIBLE : View.GONE);
                if (compareOn) {
                    etCompareTo.setText(route.compareToName);
                }
                outDates.addAll(route.dates);
                backDates.addAll(route.returnDates);
                cbReturn.setChecked(!backDates.isEmpty());
                outDepFrom = normalizeTime(route.depFrom);
                outDepTo = normalizeTime(route.depTo);
                backDepFrom = normalizeTime(route.returnDepFrom);
                backDepTo = normalizeTime(route.returnDepTo);
                outThreshold = route.alertThreshold;
                backThreshold = route.returnAlertThreshold;
                boolean otherReturn = route.hasReturnFromOther();
                cbReturnOther.setChecked(otherReturn);
                llReturnFrom.setVisibility(otherReturn ? View.VISIBLE : View.GONE);
                if (otherReturn) {
                    etReturnFrom.setText(route.returnFromName);
                }
            }
        }

        if (!outDates.isEmpty()) {
            selectedDate = outDates.get(0);
            selectedIsReturn = false;
        } else if (!backDates.isEmpty()) {
            selectedDate = backDates.get(0);
            selectedIsReturn = true;
        }
        loadTimeDraftToFields();
        loadThresholdDraftToFields();

        renderDateChips(containerDates, outDates, false);
        renderDateChips(containerReturnDates, backDates, true);
        renderExtraFromChips();
        updatePrefHint();
        updateThresholdHint();

        findViewById(R.id.btn_save).setOnClickListener(v -> save());
        findViewById(R.id.btn_cancel).setOnClickListener(v -> finish());
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            hideKeyboardIfOutside(ev);
        }
        return super.dispatchTouchEvent(ev);
    }

    /** 点击编辑框以外区域时自动收起键盘，不必依赖输入法的「确定」键。 */
    private void hideKeyboardIfOutside(MotionEvent ev) {
        View focus = getCurrentFocus();
        if (!(focus instanceof EditText)) {
            return;
        }
        Rect rect = new Rect();
        focus.getGlobalVisibleRect(rect);
        if (rect.contains((int) ev.getRawX(), (int) ev.getRawY())) {
            return;
        }
        focus.clearFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
        }
    }

    private void bindTimeField(final TextView field, final int defaultHour, final int defaultMinute) {
        field.setOnClickListener(v -> showTimePicker(field, defaultHour, defaultMinute));
        field.setOnLongClickListener(v -> {
            setTimeText(field, "");
            commitTimeDraft();
            updatePrefHint();
            toast("已清除起飞时间限制");
            return true;
        });
    }

    private void showTimePicker(final TextView field, int defaultHour, int defaultMinute) {
        int hour = defaultHour;
        int minute = defaultMinute;
        String current = normalizeTime(field.getText() == null ? "" : field.getText().toString());
        if (!current.isEmpty()) {
            String[] parts = current.split(":");
            if (parts.length == 2) {
                try {
                    hour = Integer.parseInt(parts[0]);
                    minute = Integer.parseInt(parts[1]);
                } catch (Exception ignored) {
                }
            }
        }
        TimePickerDialog dialog = new TimePickerDialog(this, (view, h, m) -> {
            setTimeText(field, String.format(Locale.CHINA, "%02d:%02d", h, m));
            commitTimeDraft();
            updatePrefHint();
        }, hour, minute, true);
        String which = selectedDate == null ? ""
                : ((selectedIsReturn ? "返程 " : "去程 ") + selectedDate + " · ");
        dialog.setTitle(which + (field.getId() == R.id.et_dep_from ? "最早起飞" : "最晚起飞"));
        dialog.show();
    }

    private void setTimeText(TextView field, String value) {
        if (value == null || value.isEmpty()) {
            field.setText("");
        } else {
            field.setText(value);
        }
    }

    /** 把输入框里的时刻写回当前选中方向的草稿。 */
    private void commitTimeDraft() {
        String from = normalizeTime(tvDepFrom.getText() == null ? "" : tvDepFrom.getText().toString());
        String to = normalizeTime(tvDepTo.getText() == null ? "" : tvDepTo.getText().toString());
        if (selectedIsReturn) {
            backDepFrom = from;
            backDepTo = to;
        } else {
            outDepFrom = from;
            outDepTo = to;
        }
    }

    private void loadTimeDraftToFields() {
        if (selectedIsReturn) {
            setTimeText(tvDepFrom, backDepFrom);
            setTimeText(tvDepTo, backDepTo);
        } else {
            setTimeText(tvDepFrom, outDepFrom);
            setTimeText(tvDepTo, outDepTo);
        }
    }

    private void commitThresholdDraft() {
        double value;
        if (cbThresholdUnlimited.isChecked()) {
            value = 0;
        } else {
            try {
                value = Double.parseDouble(etThreshold.getText().toString().trim());
                if (value < 0) {
                    value = 0;
                }
            } catch (Exception e) {
                value = 0;
            }
        }
        if (selectedIsReturn) {
            backThreshold = value;
        } else {
            outThreshold = value;
        }
    }

    private void loadThresholdDraftToFields() {
        double value = selectedIsReturn ? backThreshold : outThreshold;
        bindingThreshold = true;
        boolean unlimited = value <= 0;
        cbThresholdUnlimited.setChecked(unlimited);
        etThreshold.setEnabled(!unlimited);
        etThreshold.setAlpha(unlimited ? 0.45f : 1f);
        if (unlimited) {
            etThreshold.setText("");
        } else if (value == Math.rint(value)) {
            etThreshold.setText(String.valueOf((long) value));
        } else {
            etThreshold.setText(String.valueOf(value));
        }
        bindingThreshold = false;
        updateThresholdHint();
    }

    private void updateThresholdHint() {
        if (tvThresholdHint == null) {
            return;
        }
        String dir = selectedIsReturn ? "返程" : "去程";
        String date = selectedDate == null ? "（请先选日期）" : selectedDate;
        double value = selectedIsReturn ? backThreshold : outThreshold;
        String cur = value <= 0 ? "不限" : ("¥" + (value == Math.rint(value)
                ? String.valueOf((long) value) : String.valueOf(value)));
        tvThresholdHint.setText("当前编辑「" + dir + " " + date + "」上限：" + cur
                + " · 去程/返程可分别设置，点同步可两边共用");
    }

    private void applyThresholdToBoth() {
        commitThresholdDraft();
        double value = selectedIsReturn ? backThreshold : outThreshold;
        outThreshold = value;
        backThreshold = value;
        loadThresholdDraftToFields();
        toast(value <= 0 ? "去程与返程均已设为不限" : ("去程与返程上限均设为 ¥"
                + (value == Math.rint(value) ? String.valueOf((long) value) : value)));
    }

    private void queryCurrentPrices() {
        String fromName = CityMap.canonicalName(etFrom.getText().toString());
        String toName = CityMap.canonicalName(etTo.getText().toString());
        if (fromName == null || toName == null) {
            toast("请先从列表选择出发/到达城市");
            return;
        }
        String from = CityMap.code(fromName);
        String to = CityMap.code(toName);
        if (from == null || to == null) {
            toast("请先填写有效的出发/到达城市");
            return;
        }
        boolean isReturn = selectedIsReturn;
        List<String> dates = isReturn ? backDates : outDates;
        if (dates.isEmpty()) {
            toast(isReturn ? "请先添加返程日期" : "请先添加去程日期");
            return;
        }
        String backFromName = toName;
        if (isReturn && cbReturnOther.isChecked()) {
            String canonical = CityMap.canonicalName(etReturnFrom.getText().toString());
            if (canonical == null) {
                toast("请先选择返程出发城市");
                return;
            }
            backFromName = canonical;
        }
        String backFromCode = CityMap.code(backFromName);
        if (isReturn && backFromCode == null) {
            toast("返程出发城市无效");
            return;
        }
        String fromCode = isReturn ? backFromCode : from;
        String toCode = isReturn ? from : to;
        String fromLabel = isReturn ? backFromName : fromName;
        String toLabel = isReturn ? fromName : toName;

        StringBuilder sb = new StringBuilder();
        sb.append(isReturn ? "返程" : "去程").append(" ").append(fromLabel).append("→").append(toLabel);
        sb.append("\n");
        int hit = 0;
        Double bestAll = null;
        for (String date : dates) {
            List<FlightPrice> list = priceRepo.latestForRoute(fromCode, toCode, date);
            if (list.isEmpty()) {
                sb.append(shortDate(date)).append("  暂无本地报价\n");
                continue;
            }
            FlightPrice best = null;
            for (FlightPrice p : list) {
                if (p == null || p.price < 100) {
                    continue;
                }
                if (best == null || p.price < best.price) {
                    best = p;
                }
            }
            if (best == null) {
                sb.append(shortDate(date)).append("  暂无有效报价\n");
                continue;
            }
            hit++;
            if (bestAll == null || best.price < bestAll) {
                bestAll = best.price;
            }
            sb.append(shortDate(date)).append("  最低 ¥").append(FormatUtil.money(best.price));
            sb.append(" · ").append(Config.platformLabel(best.platform));
            if (best.departTime != null && !best.departTime.isEmpty()) {
                sb.append("  ").append(best.departTime);
            }
            if (best.flightNo != null && !best.flightNo.isEmpty()) {
                sb.append("  ").append(best.flightNo);
            }
            sb.append("\n");
            // 各平台一行摘要
            Collections.sort(list, (a, b) -> Double.compare(a.price, b.price));
            int shown = 0;
            for (FlightPrice p : list) {
                if (p == null || p.price < 100) {
                    continue;
                }
                if (shown >= 4) {
                    break;
                }
                sb.append("   · ").append(Config.platformLabel(p.platform))
                        .append(" ¥").append(FormatUtil.money(p.price)).append("\n");
                shown++;
            }
        }
        if (hit == 0) {
            sb.append("\n本地还没有报价，请先到「机票监控」点立即抓取。");
        } else if (bestAll != null) {
            sb.append("\n建议上限可参考最低价附近，例如 ¥")
                    .append(FormatUtil.money(Math.ceil(bestAll / 10.0) * 10));
        }
        tvPricePreview.setText(sb.toString().trim());
    }

    private static String shortDate(String ymd) {
        if (ymd == null || ymd.length() < 10) {
            return ymd == null ? "" : ymd;
        }
        return ymd.substring(5);
    }

    private boolean validateTimePair(String from, String to, String label) {
        if (!from.isEmpty() && !validTime(from)) {
            toast(label + "最早起飞时间无效，请重新点选");
            return false;
        }
        if (!to.isEmpty() && !validTime(to)) {
            toast(label + "最晚起飞时间无效，请重新点选");
            return false;
        }
        if (!from.isEmpty() && !to.isEmpty() && from.compareTo(to) > 0) {
            toast(label + "最早起飞不能晚于最晚起飞");
            return false;
        }
        return true;
    }

    private void selectDate(String date, boolean isReturn) {
        if (date == null) {
            return;
        }
        if (date.equals(selectedDate) && isReturn == selectedIsReturn) {
            updatePrefHint();
            return;
        }
        commitTimeDraft();
        commitThresholdDraft();
        selectedDate = date;
        selectedIsReturn = isReturn;
        loadTimeDraftToFields();
        loadThresholdDraftToFields();
        renderDateChips(containerDates, outDates, false);
        if (cbReturn.isChecked()) {
            renderDateChips(containerReturnDates, backDates, true);
        }
        updatePrefHint();
        tvPricePreview.setText("点「查询当前价格」查看已抓取报价，便于设置上限");
        if (sectionPref != null) {
            sectionPref.post(() -> sectionPref.requestFocus());
        }
    }

    /**
     * 城市输入：框内只保留城市名；下拉为「城市·机场」（机场名灰色）。
     * 一城多场拆成多条可选；点选后写入城市名，再改时全选覆盖，不用手动删。
     */
    private void bindCityPicker(final AutoCompleteTextView field, final String label) {
        field.setAdapter(newCityAdapter());
        field.setThreshold(0);
        field.setOnClickListener(v -> {
            field.selectAll();
            if (field.getWindowToken() != null) {
                field.showDropDown();
            }
        });
        field.setOnItemClickListener((parent, view, position, id) -> {
            Object item = parent.getItemAtPosition(position);
            if (item != null) {
                String city = CityMap.canonicalName(item.toString());
                field.setText(city == null ? item.toString() : city);
                field.setSelection(field.getText().length());
                field.setError(null);
            }
        });
        field.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                field.post(() -> {
                    field.selectAll();
                    if (field.getWindowToken() != null) {
                        field.showDropDown();
                    }
                });
                return;
            }
            String canonical = CityMap.canonicalName(field.getText().toString());
            if (canonical == null) {
                if (field.getText().length() > 0) {
                    field.setError("请从列表中选择" + label);
                    toast("请从列表中选择" + label + "（可搜城市或机场）");
                }
            } else {
                field.setText(canonical);
                field.setError(null);
            }
        });
        field.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                field.setError(null);
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
    }

    private ArrayAdapter<String> newCityAdapter() {
        final List<String> all = CityMap.suggest("");
        final int gray = getColor(R.color.text_hint);
        return new ArrayAdapter<String>(this, android.R.layout.simple_dropdown_item_1line, new ArrayList<>(all)) {
            private final Filter cityFilter = new Filter() {
                @Override
                protected FilterResults performFiltering(CharSequence constraint) {
                    List<String> matched = CityMap.suggest(constraint == null ? "" : constraint.toString());
                    FilterResults results = new FilterResults();
                    results.values = matched;
                    results.count = matched.size();
                    return results;
                }

                @Override
                @SuppressWarnings("unchecked")
                protected void publishResults(CharSequence constraint, FilterResults results) {
                    clear();
                    if (results != null && results.values != null) {
                        addAll((List<String>) results.values);
                    }
                    notifyDataSetChanged();
                }
            };

            @Override
            public Filter getFilter() {
                return cityFilter;
            }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                return bindStyledRow(super.getView(position, convertView, parent), position);
            }

            @Override
            public View getDropDownView(int position, View convertView, ViewGroup parent) {
                return bindStyledRow(super.getDropDownView(position, convertView, parent), position);
            }

            private View bindStyledRow(View view, int position) {
                if (view instanceof TextView) {
                    String raw = getItem(position);
                    ((TextView) view).setText(styleCityAirport(raw == null ? "" : raw, gray));
                }
                return view;
            }
        };
    }

    /** 下拉：城市主色，·机场名灰色。 */
    private static CharSequence styleCityAirport(String label, int grayColor) {
        SpannableString ss = new SpannableString(label);
        int dot = label.indexOf('·');
        if (dot >= 0 && dot < label.length() - 1) {
            ss.setSpan(new ForegroundColorSpan(grayColor),
                    dot, label.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return ss;
    }

    private String requireSelectedCity(AutoCompleteTextView field, String label) {
        String canonical = CityMap.canonicalName(field.getText().toString());
        if (canonical == null) {
            field.setError("请从列表中选择" + label);
            field.requestFocus();
            toast("请从列表中选择" + label + "（可搜城市或机场）");
            return null;
        }
        field.setText(canonical);
        field.setError(null);
        return canonical;
    }

    private void save() {
        String from = requireSelectedCity(etFrom, "出发城市");
        if (from == null) {
            return;
        }
        String to = requireSelectedCity(etTo, "到达城市");
        if (to == null) {
            return;
        }
        if (from.equals(to)) {
            toast("出发与到达不能是同一城市");
            return;
        }
        // 额外出发城市：输入框里未点添加的也一并收进
        String pendingFrom = etFromExtra.getText().toString().trim();
        if (!pendingFrom.isEmpty()) {
            String canonical = CityMap.canonicalName(pendingFrom);
            if (canonical == null) {
                toast("请先添加或清空未选择的出发城市");
                etFromExtra.requestFocus();
                return;
            }
            if (!canonical.equals(from) && !canonical.equals(to)
                    && !extraFroms.contains(canonical)) {
                extraFroms.add(canonical);
            }
        }
        List<String> extras = new ArrayList<>();
        for (String name : extraFroms) {
            String canonical = CityMap.canonicalName(name);
            if (canonical == null || canonical.equals(from) || canonical.equals(to)) {
                continue;
            }
            if (!extras.contains(canonical)) {
                extras.add(canonical);
            }
        }
        String compareTo = "";
        if (cbCompare.isChecked()) {
            compareTo = requireSelectedCity(etCompareTo, "对比目的地");
            if (compareTo == null) {
                return;
            }
            if (compareTo.equals(to)) {
                toast("对比目的地不能与到达城市相同");
                return;
            }
            if (compareTo.equals(from)) {
                toast("对比目的地不能与出发城市相同");
                return;
            }
        }
        String returnFrom = "";
        if (cbReturn.isChecked() && cbReturnOther.isChecked()) {
            returnFrom = requireSelectedCity(etReturnFrom, "返程出发城市");
            if (returnFrom == null) {
                return;
            }
            if (returnFrom.equals(from)) {
                toast("返程出发城市不能与去程出发城市相同");
                return;
            }
        }
        List<String> dates = new ArrayList<>(outDates);
        if (dates.isEmpty()) {
            toast("请至少添加一个去程日期");
            return;
        }
        List<String> returnDates = new ArrayList<>();
        if (cbReturn.isChecked()) {
            returnDates.addAll(backDates);
            if (returnDates.isEmpty()) {
                toast("已勾选往返，请添加返程日期");
                return;
            }
        }
        commitTimeDraft();
        commitThresholdDraft();
        if (!validateTimePair(outDepFrom, outDepTo, "去程")) {
            return;
        }
        if (cbReturn.isChecked() && !validateTimePair(backDepFrom, backDepTo, "返程")) {
            return;
        }
        if (!cbThresholdUnlimited.isChecked()) {
            String raw = etThreshold.getText().toString().trim();
            if (raw.isEmpty()) {
                toast("请填写提醒价格，或不限请勾选「不限」");
                return;
            }
            try {
                if (Double.parseDouble(raw) <= 0) {
                    toast("提醒价格需大于 0，或不限请勾选「不限」");
                    return;
                }
            } catch (Exception e) {
                toast("提醒价格格式不正确");
                return;
            }
        }

        Config config = store.load();
        Route route;
        if (index >= 0 && index < config.routes.size()) {
            route = config.routes.get(index);
        } else {
            route = new Route();
            config.routes.add(route);
        }
        route.fromName = from;
        route.toName = to;
        route.extraFromNames = extras;
        route.compareToName = compareTo;
        route.dates = dates;
        route.returnDates = returnDates;
        route.returnFromName = returnFrom;
        route.depFrom = outDepFrom;
        route.depTo = outDepTo;
        route.returnDepFrom = cbReturn.isChecked() ? backDepFrom : "";
        route.returnDepTo = cbReturn.isChecked() ? backDepTo : "";
        route.alertThreshold = outThreshold;
        route.returnAlertThreshold = cbReturn.isChecked() ? backThreshold : 0;
        store.save(config);
        setResult(RESULT_OK);
        finish();
    }

    /** 把输入框里的城市加入额外出发城市列表。 */
    private void addExtraFrom() {
        String raw = etFromExtra.getText().toString();
        if (raw.trim().isEmpty()) {
            return;
        }
        String canonical = CityMap.canonicalName(raw);
        if (canonical == null) {
            toast("请从列表中选择出发城市");
            if (etFromExtra.getWindowToken() != null) {
                etFromExtra.showDropDown();
            }
            return;
        }
        String primary = CityMap.canonicalName(etFrom.getText().toString());
        String to = CityMap.canonicalName(etTo.getText().toString());
        if (canonical.equals(primary)) {
            toast("该城市已是主出发城市");
            return;
        }
        if (canonical.equals(to)) {
            toast("出发城市不能与到达城市相同");
            return;
        }
        if (extraFroms.contains(canonical)) {
            toast("已添加该出发城市");
            return;
        }
        extraFroms.add(canonical);
        etFromExtra.setText("");
        etFromExtra.clearFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(etFromExtra.getWindowToken(), 0);
        }
        renderExtraFromChips();
    }

    private void renderExtraFromChips() {
        if (containerExtraFrom == null) {
            return;
        }
        containerExtraFrom.removeAllViews();
        if (extraFroms.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("暂无，可点「＋ 添加」增加更多出发城市");
            empty.setTextSize(13);
            empty.setTextColor(getColor(R.color.text_hint));
            empty.setPadding(dp(4), dp(8), dp(4), dp(8));
            containerExtraFrom.addView(empty);
            return;
        }
        for (final String city : new ArrayList<>(extraFroms)) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(44));
            row.setPadding(dp(4), dp(6), dp(0), dp(6));

            TextView label = new TextView(this);
            label.setText(city);
            label.setTextSize(15);
            label.setTextColor(getColor(R.color.text_primary));
            label.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView del = new TextView(this);
            del.setText("✕");
            del.setTextSize(16);
            del.setTextColor(getColor(R.color.text_secondary));
            del.setGravity(Gravity.CENTER);
            del.setMinWidth(dp(40));
            del.setMinHeight(dp(40));
            del.setOnClickListener(v -> {
                extraFroms.remove(city);
                renderExtraFromChips();
            });

            row.addView(label);
            row.addView(del);
            containerExtraFrom.addView(row);
        }
    }

    /** 日期列：每行一个日期，点选中；右侧 ✕ 删除。添加用标题栏右侧 ＋。 */
    private void renderDateChips(final LinearLayout container, final List<String> dates,
                                 final boolean isReturn) {
        container.removeAllViews();
        if (dates.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("暂无日期，点右侧 ＋ 添加；添加后点日期行选中即可设置时段");
            empty.setTextSize(13);
            empty.setTextColor(getColor(R.color.text_secondary));
            empty.setPadding(dp(4), dp(10), dp(4), dp(10));
            container.addView(empty);
            return;
        }
        for (final String date : new ArrayList<>(dates)) {
            container.addView(makeDateRow(container, dates, date, isReturn));
        }
    }

    private View makeDateRow(final LinearLayout container, final List<String> dates,
                             final String date, final boolean isReturn) {
        final boolean selected = date.equals(selectedDate) && isReturn == selectedIsReturn;

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(44));
        row.setPadding(dp(4), dp(6), dp(0), dp(6));
        if (selected) {
            row.setBackgroundColor(0x142F6BFF);
        }

        TextView label = new TextView(this);
        label.setText(date);
        label.setTextSize(15);
        label.setTextColor(getColor(selected ? R.color.brand : R.color.text_primary));
        if (selected) {
            label.setTypeface(label.getTypeface(), android.graphics.Typeface.BOLD);
        }
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        label.setLayoutParams(labelLp);

        TextView del = new TextView(this);
        del.setText("✕");
        del.setTextSize(16);
        del.setTextColor(getColor(R.color.text_secondary));
        del.setGravity(Gravity.CENTER);
        del.setMinWidth(dp(40));
        del.setMinHeight(dp(40));
        del.setOnClickListener(v -> {
            dates.remove(date);
            if (date.equals(selectedDate) && isReturn == selectedIsReturn) {
                commitTimeDraft();
                if (!dates.isEmpty()) {
                    selectDate(dates.get(0), isReturn);
                } else if (!isReturn && !backDates.isEmpty() && cbReturn.isChecked()) {
                    selectDate(backDates.get(0), true);
                } else if (isReturn && !outDates.isEmpty()) {
                    selectDate(outDates.get(0), false);
                } else {
                    selectedDate = null;
                    loadTimeDraftToFields();
                    renderDateChips(containerDates, outDates, false);
                    if (cbReturn.isChecked()) {
                        renderDateChips(containerReturnDates, backDates, true);
                    }
                    updatePrefHint();
                }
                return;
            }
            renderDateChips(container, dates, isReturn);
            updatePrefHint();
        });

        View.OnClickListener select = v -> selectDate(date, isReturn);
        label.setOnClickListener(select);
        row.setOnClickListener(select);

        row.addView(label);
        if (selected) {
            TextView badge = new TextView(this);
            badge.setText("已选中");
            badge.setTextSize(10);
            badge.setTextColor(getColor(R.color.brand));
            badge.setBackgroundResource(R.drawable.bg_chip);
            badge.setPadding(dp(6), dp(2), dp(6), dp(2));
            LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            badgeLp.rightMargin = dp(4);
            badge.setLayoutParams(badgeLp);
            row.addView(badge);
        }
        row.addView(del);
        return row;
    }

    private void showAddDatePicker(final LinearLayout container, final List<String> dates,
                                   final boolean isReturn) {
        Calendar calendar = Calendar.getInstance();
        if (!dates.isEmpty()) {
            String[] parts = dates.get(dates.size() - 1).split("-");
            if (parts.length == 3) {
                try {
                    calendar.set(Integer.parseInt(parts[0]),
                            Integer.parseInt(parts[1]) - 1, Integer.parseInt(parts[2]));
                } catch (Exception ignored) {
                }
            }
        }
        DatePickerDialog dialog = new DatePickerDialog(this, (view, year, month, day) -> {
            String date = String.format(Locale.CHINA, "%04d-%02d-%02d", year, month + 1, day);
            if (!dates.contains(date)) {
                dates.add(date);
                Collections.sort(dates);
            }
            renderDateChips(container, dates, isReturn);
            selectDate(date, isReturn);
        }, calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH),
                calendar.get(Calendar.DAY_OF_MONTH));
        dialog.setTitle(isReturn ? "添加返程日期" : "添加去程日期");
        dialog.getDatePicker().setMinDate(System.currentTimeMillis() - 24L * 60 * 60 * 1000);
        dialog.show();
    }

    private void updatePrefHint() {
        if (tvPrefHint == null) {
            return;
        }
        if (selectedDate == null) {
            tvPrefHint.setText("请先在上方点选一个去程或返程日期（点日期行即可选中），再在这里设置起飞时段和提醒价格。");
            return;
        }
        String dir = selectedIsReturn ? "返程" : "去程";
        String from = selectedIsReturn ? backDepFrom : outDepFrom;
        String to = selectedIsReturn ? backDepTo : outDepTo;
        String win = (from.isEmpty() && to.isEmpty())
                ? "不限"
                : ((from.isEmpty() ? "不限" : from) + " – " + (to.isEmpty() ? "不限" : to));
        tvPrefHint.setText("正在设置「" + dir + " " + selectedDate + "」起飞时段（当前 "
                + win + "）。同方向各日期共用此时段；留空表示不限。");
    }

    /** 把 8:00 / 8：00 / 800 / 08.00 等统一成 HH:mm；空串表示不限。 */
    static String normalizeTime(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim()
                .replace('：', ':')
                .replace('．', '.')
                .replace('。', ':');
        if (s.isEmpty() || "不限".equals(s)) {
            return "";
        }
        Matcher m = TIME_PATTERN.matcher(s);
        if (!m.matches()) {
            // 纯数字：800 / 0800 / 8
            if (s.matches("\\d{1,4}")) {
                int n = Integer.parseInt(s);
                int h;
                int min;
                if (s.length() <= 2) {
                    h = n;
                    min = 0;
                } else if (s.length() == 3) {
                    h = n / 100;
                    min = n % 100;
                } else {
                    h = n / 100;
                    min = n % 100;
                }
                if (h >= 0 && h <= 23 && min >= 0 && min <= 59) {
                    return String.format(Locale.CHINA, "%02d:%02d", h, min);
                }
            }
            return s;
        }
        int h = Integer.parseInt(m.group(1));
        int min = m.group(2) == null || m.group(2).isEmpty() ? 0 : Integer.parseInt(m.group(2));
        if (h < 0 || h > 23 || min < 0 || min > 59) {
            return s;
        }
        return String.format(Locale.CHINA, "%02d:%02d", h, min);
    }

    private static boolean validTime(String s) {
        return s.matches("([01]\\d|2[0-3]):[0-5]\\d");
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }
}
