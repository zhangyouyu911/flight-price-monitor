package com.flightpricemonitor.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.flightpricemonitor.app.R;
import com.flightpricemonitor.app.data.Config;
import com.flightpricemonitor.app.data.ConfigStore;
import com.flightpricemonitor.app.data.Route;
import com.flightpricemonitor.app.notify.ServerChanNotifier;
import com.flightpricemonitor.app.util.AirlineFilter;
import com.flightpricemonitor.app.util.CabinClass;
import com.flightpricemonitor.app.util.FeeUtil;
import com.flightpricemonitor.app.util.FormatUtil;
import com.flightpricemonitor.app.util.TripType;

import java.util.ArrayList;
import java.util.List;

/** 底部「航班设置」页：改完即保存，无需单独点保存。 */
public class FlightSettingsTab {

    public static final int REQ_EDIT_ROUTE = 11;

    private final Activity activity;
    private final ConfigStore store;
    private Config config;

    private final CheckBox[] platformBoxes = new CheckBox[Config.PLATFORM_KEYS.length];
    private Spinner spinnerCabin;
    private RadioGroup rgFlightType;
    private RadioButton rbDirect;
    private RadioButton rbTransfer;
    private Spinner spinnerAirlineMode;
    private LinearLayout airlineContainer;
    private final List<CheckBox> airlineBoxes = new ArrayList<>();
    private CheckBox cbIncludeFees;
    private EditText etInterval;
    private EditText etJitter;
    private EditText etDrop;
    private EditText etRise;
    private EditText etServerKey;
    private CheckBox cbServer;
    private LinearLayout routeContainer;
    private Runnable onChanged;
    private boolean binding;
    private boolean autoSaveEnabled;

    public FlightSettingsTab(Activity activity, View root, ConfigStore store) {
        this.activity = activity;
        this.store = store;
        this.config = store.load();

        buildPlatformBoxes(root);

        spinnerCabin = root.findViewById(R.id.spinner_cabin);
        ArrayAdapter<String> cabinAdapter = new ArrayAdapter<>(
                activity, android.R.layout.simple_spinner_dropdown_item, CabinClass.LABELS);
        spinnerCabin.setAdapter(cabinAdapter);

        rgFlightType = root.findViewById(R.id.rg_flight_type);
        rbDirect = root.findViewById(R.id.rb_direct);
        rbTransfer = root.findViewById(R.id.rb_transfer);

        spinnerAirlineMode = root.findViewById(R.id.spinner_airline_mode);
        airlineContainer = root.findViewById(R.id.airline_container);
        ArrayAdapter<String> airlineModeAdapter = new ArrayAdapter<>(
                activity, android.R.layout.simple_spinner_dropdown_item, AirlineFilter.MODE_LABELS);
        spinnerAirlineMode.setAdapter(airlineModeAdapter);
        buildAirlineBoxes();

        cbIncludeFees = root.findViewById(R.id.cb_include_fees);

        etInterval = root.findViewById(R.id.et_interval);
        etJitter = root.findViewById(R.id.et_jitter);
        etDrop = root.findViewById(R.id.et_drop);
        etRise = root.findViewById(R.id.et_rise);
        etServerKey = root.findViewById(R.id.et_serverkey);
        cbServer = root.findViewById(R.id.cb_serverchan);
        routeContainer = root.findViewById(R.id.route_container);

        Button add = root.findViewById(R.id.btn_add_route);
        add.setOnClickListener(v -> openRouteEditor(-1));

        spinnerCabin.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (!binding && autoSaveEnabled) {
                    persistQuietly(false);
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        rgFlightType.setOnCheckedChangeListener((group, checkedId) -> {
            if (!binding && autoSaveEnabled) {
                persistQuietly(false);
            }
        });

        spinnerAirlineMode.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                updateAirlineListVisibility();
                if (!binding && autoSaveEnabled) {
                    persistQuietly(false);
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        cbIncludeFees.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (!binding && autoSaveEnabled) {
                // 勾选/取消立即落盘；监控页下次展示会自动加减机建燃油，无需重查
                persistQuietly(false);
            }
        });

        cbServer.setOnCheckedChangeListener((buttonView, isChecked) -> {
            etServerKey.setVisibility(isChecked ? View.VISIBLE : View.GONE);
            if (!binding && autoSaveEnabled) {
                persistQuietly(false);
            }
        });

        bindAutoSaveField(etInterval);
        bindAutoSaveField(etJitter);
        bindAutoSaveField(etDrop);
        bindAutoSaveField(etRise);
        bindAutoSaveField(etServerKey);

        fillViews();
        buildRouteRows();
        autoSaveEnabled = true;
    }

    public void setOnChanged(Runnable onChanged) {
        this.onChanged = onChanged;
    }

    public void reload() {
        config = store.load();
        fillViews();
        buildRouteRows();
    }

    /** 离开本页时再落盘一次，防止输入框未失焦。 */
    public boolean saveNow() {
        return persistQuietly(false);
    }

    public void onRouteEdited() {
        config = store.load();
        fillViews();
        buildRouteRows();
        notifyChanged();
    }

    private void bindAutoSaveField(EditText field) {
        field.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus && autoSaveEnabled && !binding) {
                persistQuietly(false);
            }
        });
        field.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                // 勾选类即时；输入框以失焦/离页为准，避免打字中途反复写盘
            }
        });
    }

    private void buildPlatformBoxes(View root) {
        LinearLayout container = root.findViewById(R.id.platform_container);
        CompoundButton.OnCheckedChangeListener listener = (buttonView, isChecked) -> {
            if (!binding && autoSaveEnabled) {
                persistQuietly(true);
            }
        };
        for (int i = 0; i < Config.PLATFORM_KEYS.length; i++) {
            CheckBox box = new CheckBox(activity);
            box.setText(Config.PLATFORM_LABELS[i]);
            box.setTag(Config.PLATFORM_KEYS[i]);
            box.setMinHeight(dp(44));
            box.setPadding(dp(4), 0, 0, 0);
            box.setTextColor(activity.getColor(R.color.text_primary));
            box.setTextSize(16);
            box.setOnCheckedChangeListener(listener);
            if (container != null) {
                container.addView(box);
            }
            platformBoxes[i] = box;
        }
    }

    private void buildAirlineBoxes() {
        airlineBoxes.clear();
        if (airlineContainer == null) {
            return;
        }
        airlineContainer.removeAllViews();
        CompoundButton.OnCheckedChangeListener listener = (buttonView, isChecked) -> {
            if (!binding && autoSaveEnabled) {
                persistQuietly(false);
            }
        };
        for (String name : AirlineFilter.commonNames()) {
            CheckBox box = new CheckBox(activity);
            box.setText(name);
            box.setTag(name);
            box.setMinHeight(dp(44));
            box.setPadding(dp(4), 0, 0, 0);
            box.setTextColor(activity.getColor(R.color.text_primary));
            box.setTextSize(15);
            box.setOnCheckedChangeListener(listener);
            airlineContainer.addView(box);
            airlineBoxes.add(box);
        }
    }

    private void updateAirlineListVisibility() {
        if (airlineContainer == null || spinnerAirlineMode == null) {
            return;
        }
        int idx = spinnerAirlineMode.getSelectedItemPosition();
        String mode = idx >= 0 && idx < AirlineFilter.MODE_KEYS.length
                ? AirlineFilter.MODE_KEYS[idx] : AirlineFilter.MODE_ALL;
        airlineContainer.setVisibility(AirlineFilter.MODE_ALL.equals(mode) ? View.GONE : View.VISIBLE);
    }

    private void fillViews() {
        binding = true;
        for (int i = 0; i < platformBoxes.length; i++) {
            if (platformBoxes[i] != null) {
                platformBoxes[i].setChecked(config.platforms.contains(Config.PLATFORM_KEYS[i]));
            }
        }
        if (spinnerCabin != null) {
            spinnerCabin.setSelection(CabinClass.indexOf(config.cabinClass));
        }
        if (rgFlightType != null) {
            rgFlightType.check(TripType.TRANSFER.equals(TripType.normalize(config.flightType))
                    ? R.id.rb_transfer : R.id.rb_direct);
        }
        if (spinnerAirlineMode != null) {
            spinnerAirlineMode.setSelection(AirlineFilter.modeIndex(config.airlineMode));
        }
        for (CheckBox box : airlineBoxes) {
            Object tag = box.getTag();
            String name = tag == null ? "" : String.valueOf(tag);
            box.setChecked(config.airlines.contains(name));
        }
        updateAirlineListVisibility();
        if (cbIncludeFees != null) {
            cbIncludeFees.setChecked(config.includeAirportFuel);
        }
        etInterval.setText(String.valueOf(config.intervalMinutes));
        etJitter.setText(String.valueOf(config.jitterMinutes));
        etDrop.setText(FormatUtil.money(config.pushDropMin));
        etRise.setText(FormatUtil.money(config.pushRiseMin));
        cbServer.setChecked(config.serverChanEnabled);
        etServerKey.setText(config.serverChanKey);
        etServerKey.setVisibility(config.serverChanEnabled ? View.VISIBLE : View.GONE);
        binding = false;
    }

    private boolean collect(boolean requirePlatform) {
        List<String> platforms = new ArrayList<>();
        for (int i = 0; i < platformBoxes.length; i++) {
            if (platformBoxes[i] != null && platformBoxes[i].isChecked()) {
                platforms.add(Config.PLATFORM_KEYS[i]);
            }
        }
        if (platforms.isEmpty()) {
            if (requirePlatform) {
                toast("至少保留一个比价平台");
                // 恢复上一次有效勾选，避免全部取消
                binding = true;
                for (int i = 0; i < platformBoxes.length; i++) {
                    if (platformBoxes[i] != null) {
                        platformBoxes[i].setChecked(config.platforms.contains(Config.PLATFORM_KEYS[i]));
                    }
                }
                binding = false;
            }
            return false;
        }
        config.platforms = platforms;
        if (spinnerCabin != null) {
            int idx = spinnerCabin.getSelectedItemPosition();
            if (idx < 0 || idx >= CabinClass.LABELS.length) {
                idx = 0;
            }
            config.cabinClass = CabinClass.LABELS[idx];
        } else {
            config.cabinClass = CabinClass.orDefault(config.cabinClass);
        }
        if (rbTransfer != null && rbTransfer.isChecked()) {
            config.flightType = TripType.TRANSFER;
        } else {
            config.flightType = TripType.DIRECT;
        }
        if (spinnerAirlineMode != null) {
            int idx = spinnerAirlineMode.getSelectedItemPosition();
            if (idx < 0 || idx >= AirlineFilter.MODE_KEYS.length) {
                idx = 0;
            }
            config.airlineMode = AirlineFilter.MODE_KEYS[idx];
        } else {
            config.airlineMode = AirlineFilter.normalizeMode(config.airlineMode);
        }
        List<String> selectedAirlines = new ArrayList<>();
        for (CheckBox box : airlineBoxes) {
            if (box.isChecked()) {
                Object tag = box.getTag();
                if (tag != null) {
                    selectedAirlines.add(String.valueOf(tag));
                }
            }
        }
        if (AirlineFilter.MODE_ALL.equals(config.airlineMode)) {
            config.airlines = new ArrayList<>();
        } else {
            // 未勾选时等同不限，避免刚切模式就拦保存
            config.airlines = selectedAirlines;
        }
        config.includeAirportFuel = cbIncludeFees != null && cbIncludeFees.isChecked();
        // 机建/燃油用成人国内标准，不开放自填
        config.airportFee = FeeUtil.DEFAULT_AIRPORT;
        config.fuelFee = FeeUtil.DEFAULT_FUEL;
        int rawInterval = intValue(etInterval, 90);
        int interval = clamp(rawInterval, 30, 1440);
        if (rawInterval > 0 && rawInterval < 30) {
            toast("监控间隔不能低于 30 分钟，以免访问过于频繁");
            etInterval.setText(String.valueOf(interval));
        }
        config.intervalMinutes = interval;
        // 抖动不超过间隔一半，避免实际间隔过短
        int maxJitter = Math.max(0, interval / 2);
        int rawJitter = intValue(etJitter, 10);
        int jitter = clamp(rawJitter, 0, Math.min(1440, maxJitter));
        if (rawJitter > maxJitter) {
            etJitter.setText(String.valueOf(jitter));
        }
        config.jitterMinutes = jitter;
        double rawDrop = doubleValue(etDrop, 30);
        double rawRise = doubleValue(etRise, 50);
        config.pushDropMin = Math.max(0, rawDrop);
        config.pushRiseMin = Math.max(0, rawRise);
        if (rawDrop < 0) {
            etDrop.setText(FormatUtil.money(config.pushDropMin));
        }
        if (rawRise < 0) {
            etRise.setText(FormatUtil.money(config.pushRiseMin));
        }
        if (ServerChanNotifier.ENABLED) {
            config.serverChanEnabled = cbServer.isChecked();
            config.serverChanKey = etServerKey.getText().toString().trim();
        } else {
            // 微信推送暂屏蔽：落盘时强制关闭，避免旧配置继续触发
            config.serverChanEnabled = false;
        }
        return true;
    }

    private boolean persistQuietly(boolean requirePlatform) {
        if (!collect(requirePlatform)) {
            return false;
        }
        store.save(config);
        notifyChanged();
        return true;
    }

    private void notifyChanged() {
        if (onChanged != null) {
            onChanged.run();
        }
    }

    private void buildRouteRows() {
        routeContainer.removeAllViews();
        if (config.routes.isEmpty()) {
            TextView empty = new TextView(activity);
            empty.setText("还没有监控航线\n点下方「添加航线」开始设置");
            empty.setTextColor(activity.getColor(R.color.text_hint));
            empty.setTextSize(14);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(8), dp(20), dp(8), dp(20));
            empty.setLineSpacing(0, 1.25f);
            routeContainer.addView(empty);
            return;
        }
        for (int i = 0; i < config.routes.size(); i++) {
            final int index = i;
            Route route = config.routes.get(i);

            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackgroundResource(R.drawable.bg_route_card);
            card.setPadding(dp(14), dp(14), dp(14), dp(14));
            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cardLp.bottomMargin = dp(10);
            card.setLayoutParams(cardLp);

            TextView title = new TextView(activity);
            String origin = route.fromDisplay();
            title.setText(route.hasCompare()
                    ? origin + " → " + route.toName + " / " + route.compareToName
                    : origin + " → " + route.toName);
            title.setTextSize(17);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextColor(activity.getColor(R.color.text_primary));
            card.addView(title);

            TextView meta = new TextView(activity);
            meta.setText(routeMeta(route));
            meta.setTextSize(13);
            meta.setTextColor(activity.getColor(R.color.text_secondary));
            meta.setPadding(0, dp(4), 0, 0);
            card.addView(meta);

            LinearLayout actions = new LinearLayout(activity);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setWeightSum(2f);
            LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            actionsLp.topMargin = dp(12);
            actions.setLayoutParams(actionsLp);

            TextView edit = actionButton("修改航线", true);
            LinearLayout.LayoutParams editLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            editLp.rightMargin = dp(6);
            edit.setLayoutParams(editLp);
            edit.setOnClickListener(v -> openRouteEditor(index));
            actions.addView(edit);

            TextView del = actionButton("删除", false);
            LinearLayout.LayoutParams delLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            delLp.leftMargin = dp(6);
            del.setLayoutParams(delLp);
            del.setOnClickListener(v -> confirmDelete(index));
            actions.addView(del);

            card.addView(actions);
            // 整卡也可点进编辑，降低发现成本
            card.setOnClickListener(v -> openRouteEditor(index));
            routeContainer.addView(card);
        }
    }

    private TextView actionButton(String text, boolean primary) {
        TextView btn = new TextView(activity);
        btn.setText(text);
        btn.setTextSize(15);
        btn.setGravity(Gravity.CENTER);
        btn.setMinHeight(dp(44));
        btn.setPadding(dp(8), dp(10), dp(8), dp(10));
        if (primary) {
            btn.setTextColor(activity.getColor(R.color.brand));
            btn.setBackgroundResource(R.drawable.bg_btn_soft);
            btn.setTypeface(Typeface.DEFAULT_BOLD);
        } else {
            btn.setTextColor(activity.getColor(R.color.danger));
            btn.setBackgroundResource(R.drawable.bg_btn_danger_soft);
        }
        btn.setClickable(true);
        btn.setFocusable(true);
        return btn;
    }

    private String routeMeta(Route route) {
        StringBuilder sb = new StringBuilder();
        if (route.dates == null || route.dates.isEmpty()) {
            sb.append("未设置出发日");
        } else if (route.dates.size() == 1) {
            sb.append("出发 ").append(route.dates.get(0));
        } else {
            sb.append("出发 ").append(route.dates.size()).append(" 天");
        }
        if (route.returnDates != null && !route.returnDates.isEmpty()) {
            sb.append(" · 返程 ").append(route.returnDates.size()).append(" 天");
            if (route.hasReturnFromOther()) {
                sb.append("（").append(route.returnFromCity()).append("出发）");
            }
        } else {
            sb.append(" · 单程");
        }
        if (route.hasCompare()) {
            sb.append(" · 双目的地对比");
        }
        if (route.hasExtraFroms()) {
            sb.append(" · 出发 ").append(route.departureCities().size()).append(" 城");
        }
        if (route.alertThreshold > 0) {
            sb.append(" · 提醒 ≤¥").append(FormatUtil.money(route.alertThreshold));
        }
        return sb.toString();
    }

    private void openRouteEditor(int index) {
        persistQuietly(false);
        Intent intent = new Intent(activity, RouteEditActivity.class);
        intent.putExtra("index", index);
        activity.startActivityForResult(intent, REQ_EDIT_ROUTE);
    }

    private void confirmDelete(final int index) {
        if (index < 0 || index >= config.routes.size()) {
            return;
        }
        Route route = config.routes.get(index);
        String name = route.fromName + " → " + route.toName;
        new AlertDialog.Builder(activity)
                .setTitle("删除航线")
                .setMessage("确定删除「" + name + "」吗？删除后不可恢复。")
                .setPositiveButton("删除", (dialog, which) -> {
                    if (index >= 0 && index < config.routes.size()) {
                        config.routes.remove(index);
                        store.save(config);
                        buildRouteRows();
                        notifyChanged();
                        toast("已删除航线");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static int intValue(EditText et, int def) {
        try {
            return Integer.parseInt(et.getText().toString().trim());
        } catch (Exception e) {
            return def;
        }
    }

    private static double doubleValue(EditText et, double def) {
        if (et == null) {
            return def;
        }
        try {
            return Double.parseDouble(et.getText().toString().trim());
        } catch (Exception e) {
            return def;
        }
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private int dp(int value) {
        return Math.round(activity.getResources().getDisplayMetrics().density * value);
    }

    private void toast(String text) {
        Toast.makeText(activity, text, Toast.LENGTH_SHORT).show();
    }
}
