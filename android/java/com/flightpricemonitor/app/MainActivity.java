package com.flightpricemonitor.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.graphics.Bitmap;
import android.graphics.Outline;
import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.inputmethod.InputMethodManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.flightpricemonitor.app.data.CityMap;
import com.flightpricemonitor.app.data.Config;
import com.flightpricemonitor.app.data.ConfigStore;
import com.flightpricemonitor.app.data.DealRecommender;
import com.flightpricemonitor.app.data.DestComparer;
import com.flightpricemonitor.app.data.FlightPrice;
import com.flightpricemonitor.app.data.PriceRepo;
import com.flightpricemonitor.app.data.Route;
import com.flightpricemonitor.app.crawl.CrawlEngine;
import com.flightpricemonitor.app.notify.NotificationHelper;
import com.flightpricemonitor.app.notify.ServerChanNotifier;
import com.flightpricemonitor.app.service.MonitorService;
import com.flightpricemonitor.app.service.RunState;
import com.flightpricemonitor.app.ui.FlightSettingsTab;
import com.flightpricemonitor.app.ui.TrendActivity;
import com.flightpricemonitor.app.util.AvatarHelper;
import com.flightpricemonitor.app.util.FeeUtil;
import com.flightpricemonitor.app.util.FormatUtil;
import com.flightpricemonitor.app.util.HelpGuide;
import com.flightpricemonitor.app.util.LegacyAppCleanup;
import com.flightpricemonitor.app.util.TripDuration;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 底部三栏：监控 / 航班设置 / 我。 */
public class MainActivity extends Activity {

    private static final int REQ_NOTIFY = 101;
    private static final int REQ_PICK_AVATAR = 102;
    private static final int TAB_MONITOR = 0;
    private static final int TAB_FLIGHT = 1;
    private static final int TAB_ME = 2;

    private ConfigStore store;
    private Config config;
    private PriceRepo repo;
    private FlightSettingsTab flightTab;

    private View pageMonitor;
    private View pageFlight;
    private View pageMe;
    private ImageView tabMonitorIcon;
    private TextView tabMonitorLabel;
    private ImageView tabFlightIcon;
    private TextView tabFlightLabel;
    private ImageView tabMeIcon;
    private TextView tabMeLabel;
    private TextView tvMeName;
    private TextView tvMeProfile;
    private TextView tvMeRoutes;
    private TextView tvMePlatforms;
    private ImageView ivMeAvatar;
    private ImageView ivMeAvatarPlaceholder;

    private Spinner spinnerRoute;
    private LinearLayout listPrices;
    private TextView tvStatus;
    private TextView tvRouteInfo;
    private TextView tvRouteMeta;
    private TextView tvQueryTime;
    private TextView tvEmpty;
    private Switch switchMonitor;
    private Switch switchOverlay;
    private Switch switchBattery;
    private Switch switchMeWechat;
    private EditText etMeServerKey;
    private TextView tvMeWechatStatus;
    private TextView tvOverlayHint;
    private TextView tvBatteryHint;
    private Button btnRun;
    private View cardRecommend;
    private ViewGroup llRecommendList;
    /** 推荐/对比卡片展开状态。 */
    private final Set<String> expandedRecommend = new HashSet<>();
    /** 对比卡当前选中的目的地：1=主目的地，2=对比目的地（可选手贵的一侧）。 */
    private final Map<String, Integer> selectedCompareSide = new LinkedHashMap<>();
    /** 每条航线当前查看的推荐方案序号（多方案用「换一个」切换）。 */
    private final Map<String, Integer> dealSelection = new LinkedHashMap<>();
    /** 点击方案按钮时保留当前选择；其余刷新一律回到最便宜方案。 */
    private boolean keepDealSelection = false;
    private TextView tvRecommendHint;
    private View llPriceSectionBody;
    private TextView btnTogglePrices;
    private boolean pricesSectionExpanded = true;

    private final List<Config.Leg> legs = new ArrayList<>();
    private final PriceAdapter priceAdapter = new PriceAdapter();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private String lastFinish = "";
    private int lastPriceTick = -1;
    private boolean bindingSwitch = false;
    private boolean bindingOverlay = false;
    private boolean bindingBattery = false;
    private boolean bindingMeWechat = false;
    private int currentTab = TAB_MONITOR;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        store = new ConfigStore(this);
        repo = new PriceRepo(this);
        NotificationHelper.ensureChannels(this);
        // 换包名后旧版可能仍在桌面：迁移可读数据并引导卸载，避免两个图标
        handler.post(() -> {
            LegacyAppCleanup.exportBackup(this, store, repo);
            LegacyAppCleanup.checkOnLaunch(this, store, repo);
        });

        pageMonitor = findViewById(R.id.page_monitor);
        pageFlight = findViewById(R.id.page_flight);
        pageMe = findViewById(R.id.page_me);
        tabMonitorIcon = findViewById(R.id.tab_monitor_icon);
        tabMonitorLabel = findViewById(R.id.tab_monitor_label);
        tabFlightIcon = findViewById(R.id.tab_flight_icon);
        tabFlightLabel = findViewById(R.id.tab_flight_label);
        tabMeIcon = findViewById(R.id.tab_me_icon);
        tabMeLabel = findViewById(R.id.tab_me_label);

        findViewById(R.id.tab_monitor).setOnClickListener(v -> selectTab(TAB_MONITOR));
        findViewById(R.id.tab_flight).setOnClickListener(v -> selectTab(TAB_FLIGHT));
        findViewById(R.id.tab_me).setOnClickListener(v -> selectTab(TAB_ME));

        spinnerRoute = findViewById(R.id.spinner_route);
        listPrices = findViewById(R.id.ll_price_list);
        tvStatus = findViewById(R.id.tv_status);
        tvRouteInfo = findViewById(R.id.tv_route_info);
        tvRouteMeta = findViewById(R.id.tv_route_meta);
        tvQueryTime = findViewById(R.id.tv_query_time);
        tvEmpty = findViewById(R.id.tv_empty);
        switchMonitor = findViewById(R.id.switch_monitor);
        cardRecommend = findViewById(R.id.card_recommend);
        llRecommendList = findViewById(R.id.ll_recommend_list);
        tvRecommendHint = findViewById(R.id.tv_recommend_hint);
        llPriceSectionBody = findViewById(R.id.ll_price_section_body);
        btnTogglePrices = findViewById(R.id.btn_toggle_prices);
        pricesSectionExpanded = store.isPricesSectionExpanded();
        applyPricesSectionExpanded();
        if (btnTogglePrices != null) {
            btnTogglePrices.setOnClickListener(v -> {
                pricesSectionExpanded = !pricesSectionExpanded;
                store.setPricesSectionExpanded(pricesSectionExpanded);
                applyPricesSectionExpanded();
            });
            View row = findViewById(R.id.row_price_section);
            if (row != null) {
                row.setOnClickListener(v -> btnTogglePrices.performClick());
            }
        }

        priceAdapter.attach(listPrices);
        spinnerRoute.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                refreshPrices();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        btnRun = findViewById(R.id.btn_run);
        btnRun.setOnClickListener(v -> {
            if (RunState.running || MonitorService.isBusy()) {
                Toast.makeText(this, "正在查询中，请稍候", Toast.LENGTH_SHORT).show();
                return;
            }
            if (!ensureReadyForCrawl()) {
                return;
            }
            // 立刻给反馈；服务侧 beginCrawl 会接管，不重复清零计时
            RunState.markStarting(RunState.nowTime() + "  正在启动抓取…");
            updateRunButton();
            tvStatus.setText(statusLine());
            startServiceAction(MonitorService.ACTION_RUN_ONCE);
        });
        findViewById(R.id.btn_history).setOnClickListener(v -> openTrend());
        tvStatus.setOnClickListener(v -> showStatusDetail());
        updateRunButton();

        switchMonitor.setOnCheckedChangeListener((buttonView, checked) -> {
            if (bindingSwitch) {
                return;
            }
            if (config == null) {
                config = store.load();
            }
            if (checked && !ensureReadyForCrawl()) {
                bindingSwitch = true;
                switchMonitor.setChecked(false);
                bindingSwitch = false;
                return;
            }
            config.monitoring = checked;
            store.save(config);
            startServiceAction(checked ? MonitorService.ACTION_START : MonitorService.ACTION_STOP);
        });

        flightTab = new FlightSettingsTab(this, pageFlight, store);
        flightTab.setOnChanged(this::reloadConfig);

        bindMePage();
        applyDebugIntent(getIntent());
        int startTab = getIntent().getIntExtra("tab", TAB_MONITOR);
        selectTab(startTab);

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
        }
        maybePromptOverlayOnLaunch();
        maybeAutoRunFromIntent(getIntent());
    }

    /** 调试：adb --ez force_all_platforms true 勾选全部平台；--ez auto_run true 自动抓取。 */
    private void applyDebugIntent(Intent intent) {
        if (intent == null || !intent.getBooleanExtra("force_all_platforms", false)) {
            return;
        }
        if (config == null) {
            config = store.load();
        }
        config.platforms = new ArrayList<>(Arrays.asList(Config.PLATFORM_KEYS));
        store.save(config);
        if (flightTab != null) {
            flightTab.reload();
        }
    }

    private void maybeAutoRunFromIntent(Intent intent) {
        if (intent == null || !intent.getBooleanExtra("auto_run", false)) {
            return;
        }
        intent.removeExtra("auto_run");
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (btnRun != null && ensureReadyForCrawl()) {
                startServiceAction(MonitorService.ACTION_RUN_ONCE);
                updateRunButton();
            }
        }, 800);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        applyDebugIntent(intent);
        if (intent != null && intent.hasExtra("tab")) {
            selectTab(intent.getIntExtra("tab", TAB_MONITOR));
        }
        maybeAutoRunFromIntent(intent);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            hideKeyboardIfOutside(ev);
        }
        return super.dispatchTouchEvent(ev);
    }

    /** 点击编辑框以外区域时自动收起键盘，避免点「完成/确定」带来额外副作用。 */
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

    private void bindMePage() {
        tvMeName = findViewById(R.id.tv_me_name);
        tvMeProfile = findViewById(R.id.tv_me_profile);
        tvMeRoutes = findViewById(R.id.tv_me_routes);
        tvMePlatforms = findViewById(R.id.tv_me_platforms);
        ivMeAvatar = findViewById(R.id.iv_me_avatar);
        ivMeAvatarPlaceholder = findViewById(R.id.iv_me_avatar_placeholder);
        setupAvatarClip();

        TextView ver = findViewById(R.id.tv_me_version);
        try {
            String vn = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            ver.setText("v" + vn);
        } catch (Exception e) {
            ver.setText("v0.0.5");
        }

        View.OnClickListener editName = v -> showEditNicknameDialog();
        findViewById(R.id.btn_me_edit_name).setOnClickListener(v -> showProfileEditMenu());
        tvMeName.setOnClickListener(editName);
        tvMeProfile.setOnClickListener(editName);
        findViewById(R.id.btn_me_avatar).setOnClickListener(v -> showAvatarMenu());

        findViewById(R.id.row_me_routes).setOnClickListener(v -> showMeRoutesDetail());
        findViewById(R.id.row_me_platforms).setOnClickListener(v -> showMePlatformsDetail());
        findViewById(R.id.btn_me_login).setOnClickListener(v ->
                Toast.makeText(this, "当前版本暂不支持登录平台", Toast.LENGTH_SHORT).show());
        findViewById(R.id.btn_me_test_notify).setOnClickListener(v -> testNotify());

        switchOverlay = findViewById(R.id.switch_overlay);
        tvOverlayHint = findViewById(R.id.tv_overlay_hint);
        if (switchOverlay != null) {
            switchOverlay.setOnCheckedChangeListener((buttonView, checked) -> {
                if (bindingOverlay) {
                    return;
                }
                // 系统权限只能跳设置页开关；拨动后以系统结果为准
                openOverlaySettings();
                Toast.makeText(this,
                        checked ? "请在系统页开启「显示在其他应用的上层」" : "请在系统页关闭悬浮窗权限",
                        Toast.LENGTH_SHORT).show();
                // 先回退显示，从设置返回后再同步真实状态
                bindingOverlay = true;
                switchOverlay.setChecked(hasOverlayPermission());
                bindingOverlay = false;
            });
        }

        switchBattery = findViewById(R.id.switch_battery);
        tvBatteryHint = findViewById(R.id.tv_battery_hint);
        if (switchBattery != null) {
            switchBattery.setOnCheckedChangeListener((buttonView, checked) -> {
                if (bindingBattery) {
                    return;
                }
                if (checked) {
                    openBatteryOptimizationSettings(true);
                } else {
                    openBatteryOptimizationSettings(false);
                    Toast.makeText(this, "请在系统页恢复对本应用的电池优化（如需）",
                            Toast.LENGTH_SHORT).show();
                }
                bindingBattery = true;
                switchBattery.setChecked(isBatteryUnrestricted());
                bindingBattery = false;
            });
        }

        switchMeWechat = findViewById(R.id.switch_me_wechat);
        etMeServerKey = findViewById(R.id.et_me_serverkey);
        tvMeWechatStatus = findViewById(R.id.tv_me_wechat_status);
        fillMeWechat();
        if (switchMeWechat != null) {
            switchMeWechat.setOnCheckedChangeListener((buttonView, checked) -> {
                if (bindingMeWechat) {
                    return;
                }
                String key = etMeServerKey == null
                        ? "" : etMeServerKey.getText().toString().trim();
                if (checked && key.isEmpty()) {
                    Toast.makeText(this, "请先粘贴 Server酱 SendKey 再启用",
                            Toast.LENGTH_SHORT).show();
                    bindingMeWechat = true;
                    switchMeWechat.setChecked(false);
                    bindingMeWechat = false;
                    return;
                }
                config.serverChanEnabled = checked;
                if (!key.isEmpty()) {
                    config.serverChanKey = key;
                }
                store.save(config);
                refreshMeWechatUi();
            });
        }
        findViewById(R.id.btn_me_wechat_bind).setOnClickListener(v -> saveWechatBinding());
        findViewById(R.id.btn_me_wechat_test).setOnClickListener(v -> testWechatPush());

        findViewById(R.id.btn_me_privacy).setOnClickListener(v -> showPrivacyPolicy());
        refreshMeProfile();
        refreshPermissionSwitches();
    }

    private void fillMeWechat() {
        if (config == null) {
            config = store.load();
        }
        bindingMeWechat = true;
        if (switchMeWechat != null) {
            switchMeWechat.setChecked(config.serverChanEnabled);
        }
        if (etMeServerKey != null) {
            etMeServerKey.setText(config.serverChanKey == null ? "" : config.serverChanKey);
        }
        bindingMeWechat = false;
        refreshMeWechatUi();
    }

    private void refreshMeWechatUi() {
        if (tvMeWechatStatus == null) {
            return;
        }
        String key = config == null || config.serverChanKey == null
                ? "" : config.serverChanKey.trim();
        if (key.isEmpty()) {
            tvMeWechatStatus.setText("未绑定：微信关注「Server酱」获取 SendKey 后粘贴保存");
        } else {
            tvMeWechatStatus.setText((config.serverChanEnabled ? "已启用" : "已绑定，未启用")
                    + " · SendKey " + maskSendKey(key));
        }
    }

    private static String maskSendKey(String key) {
        String value = key == null ? "" : key.trim();
        if (value.length() <= 8) {
            return "已保存";
        }
        return "…" + value.substring(value.length() - 4);
    }

    private void saveWechatBinding() {
        String key = etMeServerKey == null ? "" : etMeServerKey.getText().toString().trim();
        if (key.isEmpty()) {
            Toast.makeText(this, "请先粘贴 Server酱 SendKey", Toast.LENGTH_SHORT).show();
            if (etMeServerKey != null) {
                etMeServerKey.requestFocus();
            }
            return;
        }
        config.serverChanKey = key;
        config.serverChanEnabled = true;
        store.save(config);
        bindingMeWechat = true;
        if (switchMeWechat != null) {
            switchMeWechat.setChecked(true);
        }
        bindingMeWechat = false;
        refreshMeWechatUi();
        Toast.makeText(this, "微信提醒已绑定", Toast.LENGTH_SHORT).show();
    }

    private void testWechatPush() {
        String key = etMeServerKey == null ? "" : etMeServerKey.getText().toString().trim();
        if (key.isEmpty()) {
            Toast.makeText(this, "请先粘贴 Server酱 SendKey", Toast.LENGTH_SHORT).show();
            return;
        }
        config.serverChanKey = key;
        config.serverChanEnabled = true;
        store.save(config);
        refreshMeWechatUi();
        Toast.makeText(this, "正在发送测试提醒…", Toast.LENGTH_SHORT).show();
        final String sendKey = key;
        new Thread(() -> {
            final boolean ok = ServerChanNotifier.send(sendKey,
                    "机票监控 测试提醒",
                    "微信提醒绑定成功。\n价格达到阈值或明显波动时，会在这里提醒你。");
            runOnUiThread(() -> Toast.makeText(MainActivity.this,
                    ok ? "已发送，请到微信查看"
                            : "发送失败：请检查 SendKey、额度或网络",
                    Toast.LENGTH_LONG).show());
        }, "me-serverchan-test").start();
    }

    private void showPrivacyPolicy() {
        new AlertDialog.Builder(this)
                .setTitle("隐私政策")
                .setMessage(getString(R.string.privacy_policy))
                .setPositiveButton("知道了", null)
                .show();
    }

    private boolean hasOverlayPermission() {
        return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this);
    }

    /** 查询前检查：航线 / 平台 / 悬浮窗，缺什么就引导怎么改。 */
    private boolean ensureReadyForCrawl() {
        if (config == null) {
            config = store.load();
        }
        if (config.routes == null || config.routes.isEmpty()) {
            RunState.end("还没有监控航线。请到「航班设置」添加航线后再查询");
            refreshStatusUi();
            showProblemDialog("还没有监控航线",
                    "还没有监控航线。请到「航班设置」添加航线后再查询",
                    "去添加航线", () -> selectTab(TAB_FLIGHT));
            return false;
        }
        if (config.platforms == null || config.platforms.isEmpty()) {
            RunState.end("未勾选任何比价平台。请到「航班设置 → 比价平台」至少勾选一个");
            refreshStatusUi();
            showProblemDialog("未勾选比价平台",
                    "未勾选任何比价平台。请到「航班设置 → 比价平台」至少勾选一个",
                    "去勾选平台", () -> selectTab(TAB_FLIGHT));
            return false;
        }
        if (!hasOverlayPermission()) {
            RunState.end("缺少悬浮窗权限，请先开启后再查询");
            refreshStatusUi();
            showOverlayHelpDialog();
            return false;
        }
        return true;
    }

    private void refreshStatusUi() {
        if (tvStatus != null) {
            tvStatus.setText(statusLine());
        }
        updateRunButton();
    }

    /** 出现「完成 0/0 / 缺少悬浮窗」时的解决指引。 */
    private void showOverlayHelpDialog() {
        showProblemDialog(
                "无法查询：请开启悬浮窗",
                "原因：未开启悬浮窗权限，无法获取报价。\n\n"
                        + "新安装后系统默认未授权，一点「立即抓取」常会显示「完成 0/0」。\n\n"
                        + "—— 如何解决 ——\n"
                        + HelpGuide.tipFor("悬浮窗")
                        + "\n\n说明：仅用于后台打开公开报价页做比价，不会挡住你的屏幕。",
                "去开启", this::openOverlaySettings);
    }

    private void showProblemDialog(String title, String blob, String actionLabel, Runnable action) {
        String tip = HelpGuide.tipFor(blob);
        String message = blob == null ? "" : blob.trim();
        if (!tip.isEmpty() && !message.contains(tip)) {
            message = message.isEmpty()
                    ? "—— 如何解决 ——\n" + tip
                    : message + "\n\n—— 如何解决 ——\n" + tip;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setNegativeButton("知道了", null);
        if (actionLabel != null && action != null) {
            b.setPositiveButton(actionLabel, (d, w) -> action.run());
        } else {
            b.setPositiveButton("关闭", null);
        }
        b.show();
    }

    private void openOverlaySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            Toast.makeText(this, "无法打开悬浮窗授权页面，请到系统设置里手动开启", Toast.LENGTH_LONG).show();
            selectTab(TAB_ME);
        }
    }

    private boolean isBatteryUnrestricted() {
        if (Build.VERSION.SDK_INT < 23) {
            return true;
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    /** @param requestExempt true=请求忽略电池优化；false=打开电池优化列表方便改回 */
    private void openBatteryOptimizationSettings(boolean requestExempt) {
        try {
            if (requestExempt && Build.VERSION.SDK_INT >= 23) {
                startActivity(new Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())));
            } else {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            }
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception e2) {
                Toast.makeText(this, "无法打开电池优化设置，请到系统设置里关闭本应用的电池优化",
                        Toast.LENGTH_LONG).show();
            }
        }
    }

    private void maybePromptOverlayOnLaunch() {
        if (hasOverlayPermission()) {
            return;
        }
        boolean asked = getPreferences(MODE_PRIVATE).getBoolean("overlay_prompted", false);
        if (asked) {
            return;
        }
        getPreferences(MODE_PRIVATE).edit().putBoolean("overlay_prompted", true).apply();
        tvStatus.post(this::showOverlayHelpDialog);
    }

    /** 同步悬浮窗 / 电池优化开关状态（与系统权限一致）。 */
    private void refreshPermissionSwitches() {
        if (switchOverlay != null) {
            boolean on = hasOverlayPermission();
            bindingOverlay = true;
            switchOverlay.setChecked(on);
            bindingOverlay = false;
            if (tvOverlayHint != null) {
                tvOverlayHint.setText(on
                        ? "已开启 · 后台查询可正常抓取报价"
                        : "未开启 · 无法查询，请打开右侧开关并在系统页授权");
                tvOverlayHint.setTextColor(getColor(on ? R.color.text_secondary : R.color.danger));
            }
        }
        if (switchBattery != null) {
            boolean on = isBatteryUnrestricted();
            bindingBattery = true;
            switchBattery.setChecked(on);
            bindingBattery = false;
            if (tvBatteryHint != null) {
                tvBatteryHint.setText(on
                        ? "已关闭电池优化 · 后台监控更稳定"
                        : "建议开启 · 避免系统杀掉后台监控");
                tvBatteryHint.setTextColor(getColor(on ? R.color.text_secondary : R.color.text_secondary));
            }
        }
        if (tvStatus != null && !RunState.running) {
            tvStatus.setText(statusLine());
        }
    }

    private void refreshMeProfile() {
        if (tvMeName == null) {
            return;
        }
        tvMeName.setText(store.getNickname());
        if (config == null) {
            config = store.load();
        }
        int routes = config.routes == null ? 0 : config.routes.size();
        int platforms = config.platforms == null ? 0 : config.platforms.size();
        tvMeRoutes.setText(String.valueOf(routes));
        tvMePlatforms.setText(String.valueOf(platforms));
        tvMeProfile.setText("本地比价助手 · 监控 " + routes + " 条航线");
        refreshAvatarView();
    }

    private void setupAvatarClip() {
        if (ivMeAvatar == null) {
            return;
        }
        ivMeAvatar.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                int w = view.getWidth();
                int h = view.getHeight();
                if (w <= 0 || h <= 0) {
                    outline.setEmpty();
                    return;
                }
                outline.setOval(0, 0, w, h);
            }
        });
        ivMeAvatar.setClipToOutline(true);
        ivMeAvatar.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                v.invalidateOutline());
    }

    private void refreshAvatarView() {
        if (ivMeAvatar == null) {
            return;
        }
        boolean custom = store.hasCustomAvatar() && AvatarHelper.exists(this);
        if (custom) {
            Bitmap bmp = AvatarHelper.load(this);
            if (bmp != null) {
                ivMeAvatar.setImageBitmap(bmp);
                ivMeAvatar.setBackground(null);
                if (ivMeAvatarPlaceholder != null) {
                    ivMeAvatarPlaceholder.setVisibility(View.GONE);
                }
                return;
            }
        }
        ivMeAvatar.setImageDrawable(null);
        ivMeAvatar.setBackgroundResource(R.drawable.bg_avatar);
        if (ivMeAvatarPlaceholder != null) {
            ivMeAvatarPlaceholder.setVisibility(View.VISIBLE);
        }
    }

    private void showProfileEditMenu() {
        new AlertDialog.Builder(this)
                .setTitle("编辑资料")
                .setItems(new CharSequence[]{"修改昵称", "更换头像", "恢复默认头像"}, (d, which) -> {
                    if (which == 0) {
                        showEditNicknameDialog();
                    } else if (which == 1) {
                        pickAvatarFromGallery();
                    } else {
                        clearAvatar();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showAvatarMenu() {
        CharSequence[] items = store.hasCustomAvatar() && AvatarHelper.exists(this)
                ? new CharSequence[]{"从相册选择", "恢复默认头像"}
                : new CharSequence[]{"从相册选择"};
        new AlertDialog.Builder(this)
                .setTitle("设置头像")
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        pickAvatarFromGallery();
                    } else {
                        clearAvatar();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void pickAvatarFromGallery() {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("image/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(Intent.createChooser(intent, "选择头像"), REQ_PICK_AVATAR);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开相册", Toast.LENGTH_SHORT).show();
        }
    }

    private void clearAvatar() {
        AvatarHelper.clear(this);
        store.setHasCustomAvatar(false);
        refreshAvatarView();
        Toast.makeText(this, "已恢复默认头像", Toast.LENGTH_SHORT).show();
    }

    private void showMeRoutesDetail() {
        if (config == null) {
            config = store.load();
        }
        StringBuilder sb = new StringBuilder();
        if (config.routes == null || config.routes.isEmpty()) {
            sb.append("还没有监控航线。\n请到「航班设置」添加。");
        } else {
            sb.append("共 ").append(config.routes.size()).append(" 条监控航线：\n");
            for (int i = 0; i < config.routes.size(); i++) {
                Route r = config.routes.get(i);
                sb.append("\n").append(i + 1).append(". ").append(r.label());
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("监控航线")
                .setMessage(sb.toString())
                .setPositiveButton("去设置", (d, w) -> selectTab(TAB_FLIGHT))
                .setNegativeButton("关闭", null)
                .show();
    }

    private void showMePlatformsDetail() {
        if (config == null) {
            config = store.load();
        }
        StringBuilder sb = new StringBuilder();
        if (config.platforms == null || config.platforms.isEmpty()) {
            sb.append("尚未选择比价平台。");
        } else {
            sb.append("当前启用 ").append(config.platforms.size()).append(" 个平台：\n");
            for (String key : config.platforms) {
                sb.append("\n· ").append(Config.platformLabel(key));
            }
            sb.append("\n\n可在「航班设置 → 比价平台」中调整。");
        }
        new AlertDialog.Builder(this)
                .setTitle("比价平台")
                .setMessage(sb.toString())
                .setPositiveButton("去设置", (d, w) -> selectTab(TAB_FLIGHT))
                .setNegativeButton("关闭", null)
                .show();
    }

    private void showEditNicknameDialog() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(16)});
        input.setText(store.getNickname());
        input.setSelection(input.getText().length());
        input.setHint("输入昵称（最多 16 字）");
        int pad = Math.round(getResources().getDisplayMetrics().density * 20);
        input.setPadding(pad, pad / 2, pad, pad / 2);
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("编辑昵称")
                .setView(input)
                .setPositiveButton("保存", (d, w) -> {
                    store.setNickname(input.getText().toString());
                    refreshMeProfile();
                })
                .setNegativeButton("取消", null)
                .create();
        dialog.setOnShowListener(d -> {
            Window window = dialog.getWindow();
            if (window == null) {
                return;
            }
            window.getDecorView().setOnTouchListener((v, event) -> {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    Rect rect = new Rect();
                    input.getGlobalVisibleRect(rect);
                    if (!rect.contains((int) event.getRawX(), (int) event.getRawY())) {
                        input.clearFocus();
                        InputMethodManager imm = (InputMethodManager)
                                getSystemService(INPUT_METHOD_SERVICE);
                        if (imm != null) {
                            imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
                        }
                    }
                }
                return false;
            });
        });
        dialog.show();
    }

    private void testNotify() {
        NotificationHelper.notifyTest(this);
        // 系统通知始终发送；已绑定微信提醒时同时推送
        if (!ServerChanNotifier.ENABLED) {
            Toast.makeText(this, "系统通知已发送", Toast.LENGTH_SHORT).show();
            return;
        }
        config = store.load();
        if (!config.serverChanEnabled || config.serverChanKey == null || config.serverChanKey.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("系统通知已发送")
                    .setMessage("本地通知已发出。\n\n若还需要微信提醒：\n"
                            + HelpGuide.tipFor("Server酱 SendKey"))
                    .setPositiveButton("去绑定", (d, w) -> selectTab(TAB_ME))
                    .setNegativeButton("关闭", null)
                    .show();
            return;
        }
        Toast.makeText(this, "系统通知已发送，正在推送微信…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final boolean ok = ServerChanNotifier.send(config.serverChanKey,
                    "机票监控 测试", "Server酱推送正常，价格变化时会在这里提醒你。");
            runOnUiThread(() -> {
                if (ok) {
                    Toast.makeText(this, "微信推送成功", Toast.LENGTH_SHORT).show();
                } else {
                    showProblemDialog("微信推送失败",
                            "微信推送失败，请检查 Server酱 SendKey 是否正确、网络是否可用。",
                            "去绑定", () -> selectTab(TAB_ME));
                }
            });
        }).start();
    }

    private void selectTab(int tab) {
        // 离开航班设置 / 进入监控前先落盘，保证机建燃油勾选等立即生效
        if (flightTab != null && (currentTab == TAB_FLIGHT || tab == TAB_MONITOR)) {
            flightTab.saveNow();
        }
        currentTab = tab;
        pageMonitor.setVisibility(tab == TAB_MONITOR ? View.VISIBLE : View.GONE);
        pageFlight.setVisibility(tab == TAB_FLIGHT ? View.VISIBLE : View.GONE);
        pageMe.setVisibility(tab == TAB_ME ? View.VISIBLE : View.GONE);
        tintTab(tabMonitorIcon, tabMonitorLabel, tab == TAB_MONITOR);
        tintTab(tabFlightIcon, tabFlightLabel, tab == TAB_FLIGHT);
        tintTab(tabMeIcon, tabMeLabel, tab == TAB_ME);
        if (tab == TAB_FLIGHT && flightTab != null) {
            flightTab.reload();
        }
        if (tab == TAB_MONITOR) {
            reloadConfig();
        }
        if (tab == TAB_ME) {
            refreshMeProfile();
        }
    }

    private void tintTab(ImageView icon, TextView label, boolean on) {
        int color = getColor(on ? R.color.brand : R.color.text_hint);
        icon.setColorFilter(color, PorterDuff.Mode.SRC_IN);
        label.setTextColor(color);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FlightSettingsTab.REQ_EDIT_ROUTE && flightTab != null) {
            flightTab.onRouteEdited();
            reloadConfig();
            return;
        }
        if (requestCode == LegacyAppCleanup.REQ_UNINSTALL) {
            if (LegacyAppCleanup.findInstalledLegacy(this).isEmpty()) {
                Toast.makeText(this, "旧版已清理，桌面应只剩一个新版图标",
                        Toast.LENGTH_SHORT).show();
                reloadConfig();
            }
            return;
        }
        if (requestCode == REQ_PICK_AVATAR && resultCode == RESULT_OK && data != null) {
            Uri uri = data.getData();
            if (uri != null && AvatarHelper.saveFromUri(this, uri)) {
                store.setHasCustomAvatar(true);
                refreshAvatarView();
                Toast.makeText(this, "头像已更新", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "头像保存失败，请换一张图试试", Toast.LENGTH_SHORT).show();
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        reloadConfig();
        refreshPermissionSwitches();
        // 从系统卸载页返回后，若旧包已消失则刷新提示
        if (LegacyAppCleanup.findInstalledLegacy(this).isEmpty()) {
            LegacyAppCleanup.exportBackup(this, store, repo);
        }
        if (config != null && config.monitoring) {
            if (hasOverlayPermission()) {
                startServiceAction(MonitorService.ACTION_START);
            } else {
                // 无权限时不后台空跑，状态栏提示用户去开启
                config.monitoring = false;
                store.save(config);
                bindingSwitch = true;
                if (switchMonitor != null) {
                    switchMonitor.setChecked(false);
                }
                bindingSwitch = false;
            }
        }
        handler.removeCallbacks(poll);
        handler.post(poll);
    }

    @Override
    protected void onPause() {
        // 回桌面 / 切应用：航班设置立刻落盘
        flushFlightSettings();
        handler.removeCallbacks(poll);
        super.onPause();
    }

    @Override
    protected void onStop() {
        flushFlightSettings();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        flushFlightSettings();
        handler.removeCallbacks(poll);
        super.onDestroy();
    }

    /** 退出、进后台、切页前把航班设置写入本地。 */
    private void flushFlightSettings() {
        if (flightTab != null) {
            flightTab.saveNow();
        }
    }

    private void reloadConfig() {
        config = store.load();
        refreshMeProfile();
        legs.clear();
        legs.addAll(config.legs());
        List<String> labels = new ArrayList<>();
        if (legs.isEmpty()) {
            labels.add("（未配置航线）");
        } else {
            labels.add("全部航线");
            for (Config.Leg leg : legs) {
                labels.add(leg.label());
            }
        }
        int keep = spinnerRoute.getSelectedItemPosition();
        String keepLabel = "";
        if (keep >= 0 && keep < spinnerRoute.getCount()) {
            keepLabel = String.valueOf(spinnerRoute.getItemAtPosition(keep));
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerRoute.setAdapter(adapter);
        int select = Math.max(0, labels.indexOf(keepLabel));
        spinnerRoute.setSelection(select);
        bindingSwitch = true;
        switchMonitor.setChecked(config.monitoring);
        bindingSwitch = false;
        refreshPrices();
    }

    private void applyPricesSectionExpanded() {
        if (llPriceSectionBody != null) {
            llPriceSectionBody.setVisibility(pricesSectionExpanded ? View.VISIBLE : View.GONE);
        }
        if (btnTogglePrices != null) {
            btnTogglePrices.setText(pricesSectionExpanded ? "收起" : "展开");
        }
    }

    private void refreshPrices() {
        if (config == null) {
            return;
        }
        int index = spinnerRoute.getSelectedItemPosition();
        if (legs.isEmpty()) {
            updateHeader("还没有航线", "请到「航班设置」添加后再查询", "");
            priceAdapter.setRows(new ArrayList<>());
            tvEmpty.setVisibility(View.VISIBLE);
            refreshRecommend(null);
            return;
        }
        if (index < 0 || index > legs.size()) {
            return;
        }
        List<PriceRow> rows = new ArrayList<>();
        if (index == 0) {
            for (Config.Leg leg : legs) {
                appendLegPrices(rows, leg);
            }
            updateHeader("全部航线",
                    legs.size() + " 个行程 · " + platformCountLabel(),
                    latestQueryTime(rows));
            priceAdapter.setRows(rows);
            tvEmpty.setVisibility(priceAdapter.hasPriceRows() ? View.GONE : View.VISIBLE);
            refreshRecommend(null);
            return;
        }
        final Config.Leg leg = legs.get(index - 1);
        String meta = shortDate(leg.date);
        if (!leg.depFrom.isEmpty() || !leg.depTo.isEmpty()) {
            meta += " · 起飞 "
                    + (leg.depFrom.isEmpty() ? "不限" : leg.depFrom)
                    + "-"
                    + (leg.depTo.isEmpty() ? "不限" : leg.depTo);
        }
        appendLegPrices(rows, leg);
        updateHeader(leg.label(), meta, latestQueryTime(rows));
        priceAdapter.setRows(rows);
        tvEmpty.setVisibility(priceAdapter.hasPriceRows() ? View.GONE : View.VISIBLE);
        refreshRecommend(leg.route);
    }

    private String platformCountLabel() {
        int n = config == null || config.platforms == null ? 0 : config.platforms.size();
        return n <= 0 ? "未选平台" : ("比价 " + n + " 个平台");
    }

    /** 顶部：航线标题 / 辅助信息 / 最近查询时间 分开显示。 */
    private void updateHeader(String title, String meta, String queryAt) {
        if (tvRouteInfo != null) {
            tvRouteInfo.setText(title == null || title.isEmpty() ? "价格监控" : title);
        }
        if (tvRouteMeta != null) {
            if (meta == null || meta.isEmpty()) {
                tvRouteMeta.setVisibility(View.GONE);
                tvRouteMeta.setText("");
            } else {
                tvRouteMeta.setVisibility(View.VISIBLE);
                tvRouteMeta.setText(meta);
            }
        }
        if (tvQueryTime != null) {
            String shortQ = formatQueryTimeShort(queryAt);
            tvQueryTime.setText(shortQ.isEmpty() ? "未查询" : shortQ);
        }
    }

    private static String latestQueryTime(List<PriceRow> rows) {
        if (rows == null) {
            return "";
        }
        String best = "";
        for (PriceRow r : rows) {
            if (r == null || r.price == null) {
                continue;
            }
            String at = r.price.fetchedAt;
            if (at == null || at.isEmpty()) {
                continue;
            }
            if (r.price.price < 100 && (r.price.extra != null
                    && r.price.extra.contains("尚未查询"))) {
                continue;
            }
            if (at.compareTo(best) > 0) {
                best = at;
            }
        }
        return best;
    }

    /** 顶部只显示「MM-dd HH:mm」，完整时间点开状态可看。 */
    private static String formatQueryTimeShort(String fetchedAt) {
        if (fetchedAt == null || fetchedAt.isEmpty()) {
            return "";
        }
        String s = fetchedAt.trim();
        // yyyy-MM-dd HH:mm:ss → MM-dd HH:mm
        if (s.length() >= 16 && s.charAt(4) == '-' && s.charAt(10) == ' ') {
            return s.substring(5, 16);
        }
        return s.length() > 16 ? s.substring(0, 16) : s;
    }

    /** 按「日期分组」追加：先插日期头，再跟该行程「已勾选」平台（含失败/暂无）。 */
    private void appendLegPrices(List<PriceRow> rows, Config.Leg leg) {
        if (config.platforms == null || config.platforms.isEmpty()) {
            return;
        }
        List<FlightPrice> raw = repo.latestForRoute(leg.fromCode, leg.toCode, leg.date);
        Map<String, FlightPrice> byPlatform = new LinkedHashMap<>();
        for (FlightPrice p : raw) {
            byPlatform.put(p.platform, p);
        }
        List<FlightPrice> prices = new ArrayList<>();
        for (String key : config.platforms) {
            FlightPrice p = byPlatform.get(key);
            if (p == null) {
                p = new FlightPrice(key, leg.fromCode, leg.toCode, leg.date, 0);
                p.extra = "尚未查询或本轮未拿到报价";
            }
            prices.add(p);
        }
        rows.add(PriceRow.header(leg));
        for (FlightPrice p : prices) {
            rows.add(PriceRow.price(p));
        }
    }

    /**
     * 刷新推荐卡片：无对比目的地 → 推荐卡；有对比 → 只显示双目的地对比（避免济南/大连重复）。
     * route == null 表示「全部航线」。
     */
    private void refreshRecommend(Route focus) {
        if (cardRecommend == null || llRecommendList == null || config == null) {
            return;
        }
        List<DealRecommender.Deal> deals = new ArrayList<>();
        List<DestComparer.Compare> compares = new ArrayList<>();
        if (focus != null) {
            compares.addAll(DestComparer.forRoute(
                    focus, config.platforms, repo, config.cabinClass, config.airlinePref()));
            // 有对比目的地时不重复塞主目的地推荐卡，否则看起来像「只有济南」
            if (!focus.hasCompare()) {
                deals.addAll(DealRecommender.recommendTop(
                        focus, config.platforms, repo, config.cabinClass, config.airlinePref()));
            }
            if (focus.hasCompare()) {
                tvRecommendHint.setText(focus.returnDates.isEmpty() ? "目的地对比" : "往返对比");
            } else {
                tvRecommendHint.setText(focus.returnDates.isEmpty()
                        ? "单程推荐 · 点选方案查看详情"
                        : "往返推荐 · 点选方案查看详情");
            }
        } else {
            deals.addAll(DealRecommender.recommendAll(config, repo));
            compares.addAll(DestComparer.forConfig(config, repo));
            tvRecommendHint.setText(compares.isEmpty()
                    ? "每条航线 · 点选方案查看详情"
                    : "含目的地对比");
        }

        llRecommendList.removeAllViews();
        // 每次重新读取后默认选中总价最低的方案；仅点选方案按钮时保留选择
        if (!keepDealSelection) {
            dealSelection.clear();
        }
        keepDealSelection = false;
        Map<String, List<DealRecommender.Deal>> groups = groupDealsByRoute(deals);
        if (groups.isEmpty() && compares.isEmpty()) {
            cardRecommend.setVisibility(View.GONE);
            return;
        }
        cardRecommend.setVisibility(View.VISIBLE);
        LayoutInflater inflater = LayoutInflater.from(this);
        int totalItems = groups.size() + compares.size();
        int index = 0;
        for (Map.Entry<String, List<DealRecommender.Deal>> entry : groups.entrySet()) {
            List<DealRecommender.Deal> group = entry.getValue();
            int selected = clampIndex(dealSelection.get(entry.getKey()), group.size());
            bindDealCard(inflater, group.get(selected), index < totalItems - 1,
                    entry.getKey(), group, selected);
            index++;
        }
        for (DestComparer.Compare cmp : compares) {
            bindCompareCard(inflater, cmp, index < totalItems - 1);
            index++;
        }
    }

    /** 同一条航线的多个方案归为一组，卡片上只展示其中一个。 */
    private static Map<String, List<DealRecommender.Deal>> groupDealsByRoute(
            List<DealRecommender.Deal> deals) {
        Map<String, List<DealRecommender.Deal>> groups = new LinkedHashMap<>();
        for (DealRecommender.Deal deal : deals) {
            if (deal == null || deal.route == null) {
                continue;
            }
            String key = routeDealGroupKey(deal.route);
            List<DealRecommender.Deal> list = groups.get(key);
            if (list == null) {
                list = new ArrayList<>();
                groups.put(key, list);
            }
            list.add(deal);
        }
        return groups;
    }

    private static String routeDealGroupKey(Route route) {
        if (route == null) {
            return "x";
        }
        return route.fromName + ">" + route.toName
                + (route.returnDates == null || route.returnDates.isEmpty() ? ":ow" : ":rt");
    }

    private static int clampIndex(Integer value, int size) {
        if (size <= 0) {
            return 0;
        }
        int index = value == null ? 0 : value;
        return index < 0 || index >= size ? 0 : index;
    }

    private void bindDealCard(LayoutInflater inflater, final DealRecommender.Deal deal,
                              boolean showDivider, final String groupKey,
                              final List<DealRecommender.Deal> group, final int selectedIndex) {
        View item = inflater.inflate(R.layout.item_recommend, llRecommendList, false);
        TextView title = item.findViewById(R.id.tv_deal_title);
        LinearLayout options = item.findViewById(R.id.ll_deal_options);
        View detailBox = item.findViewById(R.id.ll_deal_detail);
        TextView reason = item.findViewById(R.id.tv_deal_reason);
        TextView out = item.findViewById(R.id.tv_deal_out);
        TextView in = item.findViewById(R.id.tv_deal_in);
        View divider = item.findViewById(R.id.v_deal_divider);

        title.setText(deal.title());
        // 每个方案一个大按钮：显示城市与价格；点选后下方展示该方案详情
        options.removeAllViews();
        if (group != null) {
            for (int i = 0; i < group.size(); i++) {
                final int optionIndex = i;
                DealRecommender.Deal option = group.get(i);
                boolean selected = i == selectedIndex;
                TextView btn = new TextView(this);
                btn.setText(dealOptionText(option));
                btn.setTextSize(12);
                btn.setGravity(Gravity.CENTER);
                btn.setLineSpacing(dp(1), 1.1f);
                btn.setMinHeight(dp(74));
                btn.setPadding(dp(6), dp(8), dp(6), dp(8));
                btn.setBackgroundResource(selected
                        ? R.drawable.bg_compare_win : R.drawable.bg_input);
                btn.setTextColor(getColor(selected ? R.color.brand : R.color.text_primary));
                if (selected) {
                    btn.setTypeface(Typeface.DEFAULT_BOLD);
                }
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (i < group.size() - 1) {
                    lp.rightMargin = dp(6);
                }
                btn.setLayoutParams(lp);
                btn.setOnClickListener(v -> {
                    if (optionIndex != selectedIndex) {
                        dealSelection.put(groupKey, optionIndex);
                        keepDealSelection = true;
                        refreshPrices();
                    }
                });
                options.addView(btn);
            }
        }

        // 详情始终展示当前选中的方案
        detailBox.setVisibility(View.VISIBLE);
        reason.setText(deal.reason());
        out.setText((deal.roundTrip ? "去程  " : "")
                + DealRecommender.legLine(deal.outbound, deal.route.fromName, deal.route.toName, config));
        if (deal.roundTrip) {
            in.setVisibility(View.VISIBLE);
            in.setText(dealReturnLines(deal));
        } else {
            in.setVisibility(View.GONE);
        }

        divider.setVisibility(showDivider ? View.VISIBLE : View.GONE);
        llRecommendList.addView(item);
    }

    /** 方案大按钮文案：出发→到达、返程城市（如有）、总价。 */
    private String dealOptionText(DealRecommender.Deal deal) {
        if (deal == null || deal.route == null) {
            return "";
        }
        String from = dealOriginCity(deal);
        StringBuilder sb = new StringBuilder();
        sb.append(CityMap.cityLabel(from)).append("→").append(CityMap.cityLabel(deal.route.toName));
        if (deal.roundTrip) {
            String backCity = dealInboundCity(deal);
            if (backCity.isEmpty() && deal.route.hasReturnFromOther()) {
                backCity = CityMap.cityLabel(deal.route.returnFromCity());
            }
            if (!backCity.isEmpty()
                    && !backCity.equals(CityMap.cityLabel(deal.route.toName))) {
                sb.append("\n").append(backCity).append("返");
            }
        }
        sb.append("\n").append(FeeUtil.priceText(config, deal.total, dealSegments(deal)));
        return sb.toString();
    }

    /** 当前方案的实际去程出发城市（多出发城市时以报价为准）。 */
    private static String dealOriginCity(DealRecommender.Deal deal) {
        if (deal != null && deal.outbound != null && deal.outbound.fromCity != null
                && !deal.outbound.fromCity.isEmpty()) {
            return CityMap.cityLabel(CityMap.name(deal.outbound.fromCity));
        }
        return deal == null || deal.route == null ? "" : deal.route.fromName;
    }

    private static String dealInboundCity(DealRecommender.Deal deal) {
        if (deal == null || deal.inbound == null || deal.inbound.fromCity == null
                || deal.inbound.fromCity.isEmpty()) {
            return "";
        }
        return CityMap.cityLabel(CityMap.name(deal.inbound.fromCity));
    }

    /**
     * 返程详情：原目的地 → 出发城市，以及用户设置的其它返程城市 → 出发城市，
     * 每条都给出当前返程日期的最低价，便于直接对比。
     */
    private String dealReturnLines(DealRecommender.Deal deal) {
        if (deal == null || deal.route == null) {
            return "";
        }
        String originCity = dealOriginCity(deal);
        String originCode = CityMap.code(originCity);
        String date = deal.inbound != null && deal.inbound.departDate != null
                && !deal.inbound.departDate.isEmpty()
                ? deal.inbound.departDate
                : (deal.route.returnDates.isEmpty() ? "" : deal.route.returnDates.get(0));
        String shownCity = dealInboundCity(deal);

        List<String> cities = new ArrayList<>();
        if (deal.route.toName != null && !deal.route.toName.trim().isEmpty()) {
            cities.add(CityMap.cityLabel(deal.route.toName));
        }
        if (deal.route.hasReturnFromOther()) {
            String alt = CityMap.cityLabel(deal.route.returnFromCity());
            if (!cities.contains(alt)) {
                cities.add(alt);
            }
        }

        StringBuilder sb = new StringBuilder();
        for (String city : cities) {
            if (sb.length() > 0) {
                sb.append("\n");
            }
            sb.append("返程  ");
            if (deal.inbound != null && city.equals(shownCity)) {
                sb.append(DealRecommender.legLine(deal.inbound, city, originCity, config));
                continue;
            }
            String code = CityMap.code(city);
            FlightPrice alt = null;
            if (code != null && originCode != null && date != null && !date.isEmpty()) {
                alt = DealRecommender.pickBestOfDay(repo, code, originCode, date,
                        config.platforms, deal.route, true, true,
                        com.flightpricemonitor.app.util.CabinClass.orDefault(config.cabinClass),
                        config.airlinePref());
                if (alt == null) {
                    alt = DealRecommender.pickBestOfDay(repo, code, originCode, date,
                            config.platforms, deal.route, true, false,
                            com.flightpricemonitor.app.util.CabinClass.orDefault(config.cabinClass),
                            config.airlinePref());
                }
            }
            if (alt != null) {
                sb.append(DealRecommender.legLine(alt, city, originCity, config));
            } else {
                if (date != null && !date.isEmpty()) {
                    sb.append(shortDate(date)).append(" ");
                }
                sb.append(city).append("→").append(originCity).append("  暂无报价");
            }
        }
        return sb.toString();
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }

    private void bindCompareCard(LayoutInflater inflater, final DestComparer.Compare cmp,
                                 boolean showDivider) {
        View item = inflater.inflate(R.layout.item_dest_compare, llRecommendList, false);
        TextView title = item.findViewById(R.id.tv_cmp_title);
        TextView badge = item.findViewById(R.id.tv_cmp_badge);
        TextView summary = item.findViewById(R.id.tv_cmp_summary);
        TextView arrow = item.findViewById(R.id.tv_cmp_arrow);
        View colA = item.findViewById(R.id.col_primary);
        View colB = item.findViewById(R.id.col_secondary);
        TextView cityA = item.findViewById(R.id.tv_col_a_city);
        TextView priceA = item.findViewById(R.id.tv_col_a_price);
        TextView tagA = item.findViewById(R.id.tv_col_a_tag);
        TextView cityB = item.findViewById(R.id.tv_col_b_city);
        TextView priceB = item.findViewById(R.id.tv_col_b_price);
        TextView tagB = item.findViewById(R.id.tv_col_b_tag);
        TextView pickHint = item.findViewById(R.id.tv_cmp_pick_hint);
        View detailBox = item.findViewById(R.id.ll_cmp_detail);
        TextView detailFocus = item.findViewById(R.id.tv_cmp_detail_focus);
        TextView detailA = item.findViewById(R.id.tv_cmp_detail_a);
        TextView detailB = item.findViewById(R.id.tv_cmp_detail_b);
        View divider = item.findViewById(R.id.v_cmp_divider);

        final String key = "cmp:" + compareKey(cmp);
        int win = cmp.cheaperSide();
        Integer saved = selectedCompareSide.get(key);
        // 默认不强制选便宜侧：未选手动时先看主目的地，便于按目的地挑选
        final int selected = saved != null ? saved : 1;
        boolean open = expandedRecommend.contains(key);
        String nameA = CityMap.cityLabel(cmp.route.toName);
        String nameB = CityMap.cityLabel(cmp.route.compareToName);
        String selectedName = selected == 2 ? nameB : nameA;

        title.setText(cmp.title());
        badge.setText(cmp.badge());
        if (summary != null) {
            summary.setVisibility(View.GONE);
        }
        cityA.setText(nameA);
        priceA.setText(compareSidePrice(cmp, true));
        cityB.setText(nameB);
        priceB.setText(compareSidePrice(cmp, false));

        applyCompareSideStyle(colA, priceA, tagA, selected == 1, win == 1);
        applyCompareSideStyle(colB, priceB, tagB, selected == 2, win == 2);

        detailFocus.setText(selectedName);
        if (selected == 1) {
            detailA.setText(cmp.primaryDetail(config));
            detailB.setText(nameB + "\n" + cmp.secondaryDetail(config));
        } else {
            detailA.setText(cmp.secondaryDetail(config));
            detailB.setText(nameA + "\n" + cmp.primaryDetail(config));
        }

        detailBox.setVisibility(open ? View.VISIBLE : View.GONE);
        if (pickHint != null) {
            pickHint.setVisibility(View.GONE);
        }
        arrow.setText(open ? "∨" : "›");

        View.OnClickListener pickA = v -> {
            selectedCompareSide.put(key, 1);
            expandedRecommend.add(key);
            refreshPrices();
        };
        View.OnClickListener pickB = v -> {
            selectedCompareSide.put(key, 2);
            expandedRecommend.add(key);
            refreshPrices();
        };
        colA.setOnClickListener(pickA);
        colB.setOnClickListener(pickB);

        View.OnClickListener toggle = v -> {
            if (!expandedRecommend.remove(key)) {
                expandedRecommend.add(key);
            }
            refreshPrices();
        };
        arrow.setOnClickListener(toggle);
        title.setOnClickListener(toggle);
        summary.setOnClickListener(toggle);

        divider.setVisibility(showDivider ? View.VISIBLE : View.GONE);
        llRecommendList.addView(item);
    }

    /** 选中高亮；更便宜仍标「更便宜」，选中侧标「已选」。 */
    private void applyCompareSideStyle(View col, TextView price, TextView tag,
                                       boolean selected, boolean cheaper) {
        col.setBackgroundResource(selected ? R.drawable.bg_compare_win : R.drawable.bg_input);
        price.setTextColor(getColor(selected ? R.color.price : R.color.text_primary));
        if (cheaper) {
            tag.setText("更低");
            tag.setVisibility(View.VISIBLE);
        } else if (selected) {
            tag.setText("已选");
            tag.setVisibility(View.VISIBLE);
        } else {
            tag.setVisibility(View.GONE);
        }
    }

    private static String compareKey(DestComparer.Compare cmp) {
        if (cmp == null || cmp.route == null) {
            return "x";
        }
        return cmp.route.fromName + ">" + cmp.route.toName
                + "/" + cmp.route.compareToName
                + (cmp.roundTrip ? ":rt" : ":" + cmp.date);
    }

    private static int dealSegments(DealRecommender.Deal deal) {
        if (deal == null) {
            return 1;
        }
        int n = deal.outbound == null ? 0 : 1;
        if (deal.roundTrip && deal.inbound != null) {
            n++;
        }
        return Math.max(1, n);
    }

    private String compareSidePrice(DestComparer.Compare cmp, boolean primary) {
        FlightPrice out = primary ? cmp.primaryOut : cmp.secondaryOut;
        FlightPrice in = primary ? cmp.primaryIn : cmp.secondaryIn;
        if (out == null || out.price < 100) {
            return "暂无报价";
        }
        if (!cmp.roundTrip) {
            return FeeUtil.priceText(config, out);
        }
        if (in != null && in.price >= 100) {
            double sum = FeeUtil.totalOf(config, out) + FeeUtil.totalOf(config, in);
            return "¥" + FormatUtil.money(sum);
        }
        return "去程 " + FeeUtil.priceText(config, out.price, 1);
    }

    private void openTrend() {
        if (legs.isEmpty()) {
            Toast.makeText(this, "还没有航线，请先到『航班设置』添加", Toast.LENGTH_SHORT).show();
            return;
        }
        int index = spinnerRoute.getSelectedItemPosition();
        // 「全部航线」时用第一条打开曲线，但不改动下拉选中（保持默认全部航线）
        if (index <= 0) {
            index = 1;
        }
        if (index < 1 || index > legs.size()) {
            return;
        }
        Config.Leg leg = legs.get(index - 1);
        Intent intent = new Intent(this, TrendActivity.class);
        intent.putExtra("from", leg.fromCode);
        intent.putExtra("to", leg.toCode);
        intent.putExtra("date", leg.date);
        intent.putExtra("label", leg.label());
        startActivity(intent);
    }

    private void startServiceAction(String action) {
        Intent intent = new Intent(this, MonitorService.class);
        intent.setAction(action);
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(intent);
        } else {
            startService(intent);
        }
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            updateRunButton();
            tvStatus.setText(statusLine());
            // 抓取过程中有新报价就刷新，不用等整轮结束
            if (RunState.priceTick != lastPriceTick) {
                lastPriceTick = RunState.priceTick;
                refreshPrices();
            }
            if (!RunState.lastFinishedAt.equals(lastFinish)) {
                lastFinish = RunState.lastFinishedAt;
                refreshPrices();
            }
            handler.postDelayed(this, 500);
        }
    };

    private String statusLine() {
        if (!hasOverlayPermission() && !RunState.running) {
            return "需开启悬浮窗";
        }
        if (RunState.running) {
            StringBuilder sb = new StringBuilder("查询中");
            if (RunState.progressTotal > 0) {
                sb.append(' ').append(RunState.progressDone)
                        .append('/').append(RunState.progressTotal);
            }
            sb.append(" · ").append(RunState.elapsedSec()).append("s");
            return sb.toString();
        }
        if (isOverlayFailureStatus(RunState.status) || looksLikeFailure(RunState.status)) {
            return "失败 · 点此查看";
        }
        if (!RunState.lastFinishedAt.isEmpty()) {
            return "就绪";
        }
        return "就绪";
    }

    private static boolean looksLikeFailure(String status) {
        if (status == null || status.isEmpty()) {
            return false;
        }
        return status.contains("失败") || status.contains("异常") || status.contains("无法")
                || status.contains("未勾选") || status.contains("还没有监控");
    }

    private static boolean isOverlayFailureStatus(String status) {
        if (status == null) {
            return false;
        }
        return status.contains("悬浮窗") || status.contains("显示在其他应用上层");
    }

    /** 状态条只保留短摘要，完整失败明细点状态查看。 */
    private static String shortStatus(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        int nl = s.indexOf('\n');
        if (nl > 0 && nl < 80) {
            // 保留首行进度类信息
            String first = s.substring(0, nl).trim();
            String rest = s.substring(nl + 1).trim();
            if (rest.length() > 72) {
                rest = rest.substring(0, 72) + "…";
            }
            return first + "\n" + rest;
        }
        if (s.length() > 96) {
            return s.substring(0, 96) + "…";
        }
        return s;
    }

    private void showStatusDetail() {
        String status = RunState.status == null ? "" : RunState.status;
        List<String> logs = RunState.logs();
        StringBuilder blob = new StringBuilder(status);
        List<String> failureLines = new ArrayList<>();
        if (!logs.isEmpty()) {
            int from = Math.max(0, logs.size() - 40);
            for (int i = from; i < logs.size(); i++) {
                String line = logs.get(i);
                blob.append('\n').append(line);
                if (isFailureLogLine(line)) {
                    failureLines.add(cleanFailureLine(line));
                }
            }
        }
        String all = blob.toString();
        if (!hasOverlayPermission() || HelpGuide.needsOverlay(all)) {
            showOverlayHelpDialog();
            return;
        }
        if (HelpGuide.needsRoute(all)) {
            showProblemDialog("请先添加航线",
                    "原因：还没有监控航线，无法开始查询。",
                    "去添加航线", () -> selectTab(TAB_FLIGHT));
            return;
        }
        if (HelpGuide.needsPlatform(all) && failureLines.isEmpty()) {
            showProblemDialog("请勾选比价平台",
                    "原因：未勾选任何比价平台，无法开始查询。",
                    "去勾选平台", () -> selectTab(TAB_FLIGHT));
            return;
        }
        // 仅当失败原因全是登录类时，才跳登录引导；多平台混合失败时展示明细
        if (HelpGuide.needsLogin(all) && !failureLines.isEmpty()) {
            boolean allLogin = true;
            for (String f : failureLines) {
                if (!HelpGuide.needsLogin(f)) {
                    allLogin = false;
                    break;
                }
            }
            if (allLogin) {
                showProblemDialog("需要登录平台",
                        "原因：该平台需要先登录后才能查看报价。\n\n"
                                + "—— 失败原因 ——\n· " + failureLines.get(0)
                                + "\n\n当前版本暂不支持登录平台，可换同程/飞猪/携程等稳定平台重试。",
                        null, null);
                return;
            }
        } else if (HelpGuide.needsLogin(all) && failureLines.isEmpty()) {
            showProblemDialog("需要登录平台",
                    "原因：该平台需要先登录后才能查看报价。\n\n"
                            + "当前版本暂不支持登录平台，可换同程/飞猪/携程等稳定平台重试。",
                    null, null);
            return;
        }

        StringBuilder sb = new StringBuilder();
        if (RunState.running) {
            sb.append(status.isEmpty() ? "查询进行中…" : status);
            if (!logs.isEmpty()) {
                sb.append("\n\n—— 最近进度 ——");
                int from = Math.max(0, logs.size() - 12);
                for (int i = from; i < logs.size(); i++) {
                    sb.append('\n').append(logs.get(i));
                }
            }
            new AlertDialog.Builder(this)
                    .setTitle("查询进度")
                    .setMessage(sb.toString())
                    .setPositiveButton("关闭", null)
                    .show();
            return;
        }

        boolean failed = !failureLines.isEmpty()
                || all.contains("失败") || all.contains("异常")
                || all.contains("访问受限") || all.contains("访问过于频繁")
                || all.contains("未找到符合") || all.contains("未拿到报价")
                || all.contains("无有效") || all.contains("没有拿到");
        if (failed) {
            sb.append("查询未全部成功");
            if (!status.isEmpty()) {
                sb.append("\n\n结果：").append(status);
            }
            if (!failureLines.isEmpty()) {
                sb.append("\n\n—— 失败原因 ——");
                int shown = 0;
                for (String f : failureLines) {
                    if (shown >= 15) {
                        sb.append("\n…还有 ").append(failureLines.size() - shown).append(" 条");
                        break;
                    }
                    sb.append("\n· ").append(f);
                    shown++;
                }
            } else if (!status.isEmpty()) {
                sb.append("\n\n—— 失败原因 ——\n· ").append(status);
            }
            String tip = HelpGuide.tipFor(all);
            if (!tip.isEmpty()) {
                sb.append("\n\n—— 如何解决 ——\n").append(tip);
            }
            new AlertDialog.Builder(this)
                    .setTitle("查询失败详情")
                    .setMessage(sb.toString())
                    .setPositiveButton("关闭", null)
                    .show();
            return;
        }

        if (!status.isEmpty()) {
            sb.append(status);
        } else {
            sb.append("暂无状态");
        }
        if (!logs.isEmpty()) {
            sb.append("\n\n—— 最近记录 ——");
            int from = Math.max(0, logs.size() - 20);
            for (int i = from; i < logs.size(); i++) {
                sb.append('\n').append(logs.get(i));
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("查询详情")
                .setMessage(sb.toString())
                .setPositiveButton("关闭", null)
                .show();
    }

    private static boolean isFailureLogLine(String line) {
        if (line == null) {
            return false;
        }
        String s = line.trim();
        return s.startsWith("失败") || s.contains(" 失败 ·") || s.contains("失败 ·");
    }

    private static String cleanFailureLine(String line) {
        String s = line == null ? "" : line.trim();
        if (s.startsWith("失败 · ")) {
            return s.substring("失败 · ".length());
        }
        if (s.startsWith("失败·")) {
            return s.substring("失败·".length()).trim();
        }
        return s;
    }

    private void updateRunButton() {
        if (btnRun == null) {
            return;
        }
        boolean busy = RunState.running || MonitorService.isBusy();
        btnRun.setEnabled(!busy);
        btnRun.setText(busy ? "查询中" : "查询");
        btnRun.setAlpha(busy ? 0.55f : 1f);
    }

    private static String shortDate(String ymd) {
        if (ymd == null || ymd.length() < 10) {
            return ymd == null ? "" : ymd;
        }
        return ymd.substring(5);
    }

    /** 报价卡折叠：航班 + 时刻；中转只写飞/转时长，不写机场名。 */
    private static String briefFlightLine(FlightPrice p) {
        if (p == null) {
            return "";
        }
        TripDuration.fillDurationIfEmpty(p);
        TripDuration.normalizeTransfer(p);
        StringBuilder line1 = new StringBuilder();
        if (p.flightNo != null && !p.flightNo.isEmpty()) {
            line1.append(p.flightNo);
        }
        String clock = formatFlightClock(p);
        if (!clock.isEmpty()) {
            if (line1.length() > 0) {
                line1.append("  ");
            }
            line1.append(clock);
        }
        if (TripDuration.isTransfer(p)) {
            String legs = TripDuration.formatLegBreakdownShort(p);
            if (legs.isEmpty()) {
                int fly = Math.max(0, p.durationMin - Math.max(0, p.layoverMin));
                String flyText = TripDuration.formatMinutesShort(fly);
                String layText = TripDuration.formatMinutesShort(p.layoverMin);
                StringBuilder t = new StringBuilder("中转");
                if (!flyText.isEmpty()) {
                    t.append(" · 飞").append(flyText);
                }
                if (!layText.isEmpty()) {
                    t.append(" · 转").append(layText);
                }
                legs = t.toString();
            } else {
                legs = "中转 · " + legs;
            }
            if (line1.length() == 0) {
                return legs;
            }
            return line1 + "\n" + legs;
        }
        if (line1.length() == 0) {
            return "暂无时刻";
        }
        if ("直飞".equals(p.tripType)) {
            String dur = TripDuration.formatMinutesShort(p.durationMin);
            return dur.isEmpty() ? (line1 + "  直飞") : (line1 + "  直飞" + dur);
        }
        return line1.toString();
    }

    private static String formatFlightClock(FlightPrice p) {
        if (p == null) {
            return "";
        }
        String dep = p.departTime == null ? "" : p.departTime.trim();
        String arr = p.arriveTime == null ? "" : p.arriveTime.trim();
        if (dep.length() >= 5) {
            dep = dep.substring(0, 5);
        }
        if (arr.length() >= 5) {
            arr = arr.substring(0, 5);
        }
        if (dep.isEmpty() && arr.isEmpty()) {
            return "";
        }
        if (dep.isEmpty()) {
            return arr;
        }
        if (arr.isEmpty()) {
            return dep;
        }
        return dep + "-" + arr;
    }

    private static String formatFlightTime(FlightPrice p) {
        if (p == null) {
            return "";
        }
        String date = p.departDate == null ? "" : p.departDate.trim();
        String clock = formatFlightClock(p);
        if (!date.isEmpty() && !clock.isEmpty()) {
            return date + "  " + clock;
        }
        if (!date.isEmpty()) {
            return date;
        }
        return clock;
    }

    /** 报价列表行：日期分组头 或 平台报价。 */
    private static class PriceRow {
        static final int TYPE_HEADER = 0;
        static final int TYPE_PRICE = 1;

        final int type;
        final String dateChip;
        final String routeTitle;
        final String tag;
        final FlightPrice price;

        private PriceRow(int type, String dateChip, String routeTitle, String tag, FlightPrice price) {
            this.type = type;
            this.dateChip = dateChip;
            this.routeTitle = routeTitle;
            this.tag = tag;
            this.price = price;
        }

        static PriceRow header(Config.Leg leg) {
            String tag = leg.isReturn ? "返程" : "去程";
            return new PriceRow(TYPE_HEADER, shortDate(leg.date),
                    leg.fromName + " → " + leg.toName, tag, null);
        }

        static PriceRow price(FlightPrice p) {
            return new PriceRow(TYPE_PRICE, "", "", "", p);
        }
    }

    /** 整页 ScrollView 内的报价列表（不用 ListView，避免只在局部区域滚动）。 */
    private class PriceAdapter {

        private final List<PriceRow> items = new ArrayList<>();
        /** 已展开详情的平台，刷新数据后仍保持展开状态。 */
        private final Set<String> expanded = new HashSet<>();
        private LinearLayout container;

        void attach(LinearLayout host) {
            container = host;
        }

        /** 同一平台可能对应多个行程，展开状态按「平台 + 航线日期」区分。 */
        private String expandKey(FlightPrice p) {
            return p.platform + "|" + p.routeKey();
        }

        void setRows(List<PriceRow> list) {
            items.clear();
            if (list != null) {
                items.addAll(list);
            }
            render();
        }

        boolean hasPriceRows() {
            for (PriceRow r : items) {
                if (r.type == PriceRow.TYPE_PRICE) {
                    return true;
                }
            }
            return false;
        }

        private void render() {
            if (container == null) {
                return;
            }
            container.removeAllViews();
            LayoutInflater inflater = LayoutInflater.from(MainActivity.this);
            for (PriceRow row : items) {
                if (row.type == PriceRow.TYPE_HEADER) {
                    container.addView(bindHeader(row, inflater));
                } else if (row.price != null) {
                    container.addView(bindPrice(row.price, inflater));
                }
            }
        }

        private View bindHeader(PriceRow row, LayoutInflater inflater) {
            View view = inflater.inflate(R.layout.row_price_header, container, false);
            TextView chip = view.findViewById(R.id.tv_date_chip);
            TextView route = view.findViewById(R.id.tv_header_route);
            TextView tag = view.findViewById(R.id.tv_header_tag);
            chip.setText(row.dateChip);
            route.setText(row.routeTitle);
            tag.setText(row.tag);
            return view;
        }

        private View bindPrice(final FlightPrice p, LayoutInflater inflater) {
            View view = inflater.inflate(R.layout.row_price, container, false);
            TextView badge = view.findViewById(R.id.tv_badge);
            TextView primary = view.findViewById(R.id.tv_primary);
            TextView price = view.findViewById(R.id.tv_price);
            TextView secondary = view.findViewById(R.id.tv_secondary);
            TextView arrow = view.findViewById(R.id.tv_arrow);
            TextView detail = view.findViewById(R.id.tv_detail);
            View divider = view.findViewById(R.id.v_divider);
            String label = Config.platformLabel(p.platform);
            badge.setText(label.isEmpty() ? "?" : label.substring(0, 1));
            badge.setBackgroundTintList(
                    android.content.res.ColorStateList.valueOf(Config.platformColor(p.platform)));
            primary.setText(label);
            if (p.price < 100) {
                price.setText("暂无");
                String reason = p.extra == null || p.extra.isEmpty()
                        ? "本轮未拿到报价" : CrawlEngine.sanitizeRemark(p.extra);
                secondary.setText(reason);
            } else {
                // 勾选含机建燃油：显示总价；取消勾选：只显示票价（库中费用仍保留）
                price.setText(FeeUtil.priceText(config, p));
                // 列表只留航班摘要；机建说明放详情
                secondary.setText(briefFlightLine(p));
            }

            final String expandKey = expandKey(p);
            boolean open = expanded.contains(expandKey);
            arrow.setText(open ? "∨" : "›");
            detail.setText(open ? buildDetail(p) : "");
            detail.setVisibility(open ? View.VISIBLE : View.GONE);
            divider.setVisibility(open ? View.VISIBLE : View.GONE);
            view.setOnClickListener(v -> {
                if (!expanded.remove(expandKey)) {
                    expanded.add(expandKey);
                }
                render();
            });
            return view;
        }

        /** 航线一行整合两端城市+机场名（如 深圳宝安 → 济南遥墙）。 */
        private String formatRouteAirports(FlightPrice p) {
            if (p == null) {
                return "";
            }
            String fromCode = p.fromCity == null ? "" : p.fromCity.trim();
            String toCode = p.toCity == null ? "" : p.toCity.trim();
            if (fromCode.isEmpty() || toCode.isEmpty()) {
                return "";
            }
            String from = CityMap.placeLabel(fromCode);
            String to = CityMap.placeLabel(toCode);
            if (from.isEmpty()) {
                from = fromCode;
            }
            if (to.isEmpty()) {
                to = toCode;
            }
            return from + " → " + to;
        }

        /** 展开后的详细信息，字段为空时自动省略。 */
        private CharSequence buildDetail(FlightPrice p) {
            SpannableStringBuilder sb = new SpannableStringBuilder();
            TripDuration.fillDurationIfEmpty(p);
            TripDuration.normalizeTransfer(p);
            appendDetail(sb, "航班号", p.flightNo);
            appendDetail(sb, "航空公司", p.airline);
            appendDetail(sb, "航程", p.tripType);
            if (TripDuration.isTransfer(p)) {
                appendDetail(sb, "中转机场", p.transferAirports);
                String legs = TripDuration.formatLegBreakdown(p);
                if (!legs.isEmpty()) {
                    appendDetail(sb, "分段时长", legs);
                } else {
                    int fly = Math.max(0, p.durationMin - Math.max(0, p.layoverMin));
                    if (fly > 0) {
                        appendDetail(sb, "飞行合计", TripDuration.formatMinutes(fly));
                    }
                    appendDetail(sb, "中转等待", TripDuration.formatMinutes(p.layoverMin));
                }
                appendDetail(sb, "门到门", TripDuration.formatMinutes(p.durationMin));
            } else {
                String dur = TripDuration.formatMinutes(p.durationMin);
                if (!dur.isEmpty()) {
                    appendDetail(sb, "飞行时长", dur);
                }
            }
            String times = formatFlightTime(p);
            appendDetail(sb, "起降时间", times);
            appendDetail(sb, "舱位", p.cabin);
            String routeLine = formatRouteAirports(p);
            appendDetail(sb, "航线", routeLine);
            if (p.price < 100) {
                appendDetail(sb, "状态", "暂无有效报价");
            } else if (FeeUtil.enabled(config)) {
                appendDetail(sb, "总价", FeeUtil.priceText(config, p));
                appendDetail(sb, "票价", "¥" + FormatUtil.money(p.price));
                appendDetail(sb, "机建", "¥" + FormatUtil.money(FeeUtil.airportOf(p)));
                appendDetail(sb, "燃油", "¥" + FormatUtil.money(FeeUtil.fuelOf(p)));
            } else {
                appendDetail(sb, "价格", "¥" + FormatUtil.money(p.price) + "（未含机建燃油）");
            }
            if (p.extra != null && !p.extra.isEmpty()) {
                appendDetail(sb, "备注", CrawlEngine.sanitizeRemark(p.extra));
            }
            if (p.price >= 100 && times.isEmpty()
                    && (p.flightNo == null || p.flightNo.isEmpty())) {
                appendDetail(sb, "说明", "该平台仅返回最低价，暂无航班时刻");
            }
            return sb;
        }

        private void appendDetail(SpannableStringBuilder sb, String name, String value) {
            if (value == null || value.trim().isEmpty()) {
                return;
            }
            if (sb.length() > 0) {
                sb.append("\n");
            }
            int start = sb.length();
            sb.append(name).append("    ");
            sb.setSpan(new ForegroundColorSpan(getColor(R.color.text_hint)), start,
                    sb.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            int valueStart = sb.length();
            sb.append(value.trim());
            sb.setSpan(new ForegroundColorSpan(getColor(R.color.text_primary)), valueStart,
                    sb.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new StyleSpan(Typeface.BOLD), valueStart,
                    sb.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }
}
