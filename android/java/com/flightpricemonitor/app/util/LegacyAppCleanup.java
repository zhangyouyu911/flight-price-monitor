package com.flightpricemonitor.app.util;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.util.Log;
import android.widget.Toast;

import com.flightpricemonitor.app.data.Config;
import com.flightpricemonitor.app.data.ConfigStore;
import com.flightpricemonitor.app.data.PriceRepo;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/**
 * 处理历史上换过包名导致桌面出现两个图标的问题。
 * <p>
 * 旧包：{@code com.jipiao.monitor} / {@code com.travelmonitor.app}
 * → 新包：{@code com.flightpricemonitor.app}<br>
 * 应用内无法静默卸载其它包，会：尽量迁移可读数据 → 弹出系统卸载确认。
 */
public final class LegacyAppCleanup {

    public static final String[] LEGACY_PACKAGES = {
            "com.travelmonitor.app",
            "com.jipiao.monitor"
    };

    public static final int REQ_UNINSTALL = 301;

    private static final String TAG = "LegacyCleanup";
    private static final String PREFS = "legacy_cleanup";
    private static final String KEY_SKIP_SESSION = "skip_until";
    private static final String ACTION_UNINSTALL_RESULT =
            "com.flightpricemonitor.app.action.UNINSTALL_LEGACY_RESULT";

    private LegacyAppCleanup() {
    }

    /** 仍安装在本机的旧包名列表。 */
    public static List<String> findInstalledLegacy(Context context) {
        List<String> out = new ArrayList<>();
        PackageManager pm = context.getPackageManager();
        for (String pkg : LEGACY_PACKAGES) {
            if (pkg.equals(context.getPackageName())) {
                continue;
            }
            try {
                pm.getPackageInfo(pkg, 0);
                out.add(pkg);
            } catch (PackageManager.NameNotFoundException ignored) {
                // 未安装
            }
        }
        return out;
    }

    /**
     * 启动时调用：发现旧包则尝试迁移并引导卸载。
     * 「稍后」仅跳过数小时，旧包还在会再次提醒。
     */
    public static void checkOnLaunch(final Activity activity, ConfigStore store, PriceRepo repo) {
        if (activity == null || store == null || repo == null) {
            return;
        }
        final List<String> legacy = findInstalledLegacy(activity);
        if (legacy.isEmpty()) {
            return;
        }
        SharedPreferences sp = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long skipUntil = sp.getLong(KEY_SKIP_SESSION, 0L);
        if (System.currentTimeMillis() < skipUntil) {
            return;
        }

        int migratedPrices = 0;
        boolean migratedConfig = false;
        for (String pkg : legacy) {
            MigrateResult r = tryMigrateFrom(activity, pkg, store, repo);
            migratedPrices += r.prices;
            migratedConfig = migratedConfig || r.config;
        }

        StringBuilder msg = new StringBuilder();
        msg.append("检测到旧版本应用（包名不同），桌面会出现两个图标。\n\n");
        msg.append("旧包：").append(legacy.get(0)).append('\n');
        msg.append("当前：").append(activity.getPackageName()).append("\n\n");
        if (migratedConfig || migratedPrices > 0) {
            msg.append("已尽量迁入本版");
            if (migratedConfig) {
                msg.append("·配置");
            }
            if (migratedPrices > 0) {
                msg.append("·报价 ").append(migratedPrices).append(" 条");
            }
            msg.append("。\n");
        } else {
            msg.append("系统隔离了旧版私有数据，本版无法直接读取。");
            msg.append("若航线还在旧版里，请先记下再卸载；");
            msg.append("用电脑安装脚本可自动备份迁移。\n");
        }
        msg.append("\n卸载旧版不会影响本版已保存的数据。");

        final int prices = migratedPrices;
        final boolean cfg = migratedConfig;
        activity.runOnUiThread(() -> new AlertDialog.Builder(activity)
                .setTitle("发现旧版应用")
                .setMessage(msg.toString())
                .setCancelable(false)
                .setPositiveButton("卸载旧版", (d, w) -> {
                    if (cfg || prices > 0) {
                        Toast.makeText(activity, "数据已保留在本版，正在打开卸载…",
                                Toast.LENGTH_SHORT).show();
                    }
                    requestUninstall(activity, legacy.get(0));
                })
                .setNegativeButton("稍后", (d, w) -> sp.edit()
                        .putLong(KEY_SKIP_SESSION,
                                System.currentTimeMillis() + 6L * 3600L * 1000L)
                        .apply())
                .show());
    }

    /** 从设置/我页手动再次触发。 */
    public static void promptNow(Activity activity, ConfigStore store, PriceRepo repo) {
        if (activity == null) {
            return;
        }
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY_SKIP_SESSION).apply();
        List<String> legacy = findInstalledLegacy(activity);
        if (legacy.isEmpty()) {
            exportBackup(activity, store, repo);
            Toast.makeText(activity, "未检测到旧版应用，桌面应只有一个图标",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        checkOnLaunch(activity, store, repo);
    }

    public static void requestUninstall(Activity activity, String packageName) {
        if (activity == null || packageName == null || packageName.isEmpty()) {
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= 21) {
                PackageInstaller installer = activity.getPackageManager().getPackageInstaller();
                Intent callback = new Intent(ACTION_UNINSTALL_RESULT);
                callback.setPackage(activity.getPackageName());
                int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= 23) {
                    flags |= PendingIntent.FLAG_IMMUTABLE;
                }
                PendingIntent pi = PendingIntent.getBroadcast(activity, 0, callback, flags);
                installer.uninstall(packageName, pi.getIntentSender());
                return;
            }
        } catch (Exception e) {
            Log.w(TAG, "PackageInstaller.uninstall failed: " + e.getMessage());
        }
        try {
            Intent intent = new Intent(Intent.ACTION_DELETE);
            intent.setData(Uri.parse("package:" + packageName));
            intent.putExtra(Intent.EXTRA_RETURN_RESULT, true);
            activity.startActivityForResult(intent, REQ_UNINSTALL);
        } catch (Exception e) {
            Toast.makeText(activity, "无法打开卸载界面，请到系统设置里卸载旧版",
                    Toast.LENGTH_LONG).show();
        }
    }

    private static final class MigrateResult {
        int prices;
        boolean config;
    }

    /**
     * 尽力从旧包迁移。同签名且系统允许时可读到私有库；否则跳过。
     */
    private static MigrateResult tryMigrateFrom(Context context, String legacyPkg,
                                                ConfigStore store, PriceRepo repo) {
        MigrateResult result = new MigrateResult();
        Context other;
        try {
            other = context.createPackageContext(legacyPkg, 0);
        } catch (PackageManager.NameNotFoundException e) {
            return result;
        }

        // 配置 SharedPreferences XML
        try {
            File prefsXml = new File(other.getApplicationInfo().dataDir,
                    "shared_prefs/travel_monitor_config.xml");
            if (!prefsXml.exists()) {
                // 部分机型路径不可靠，再试 Context 打开
                try {
                    SharedPreferences foreign = other.getSharedPreferences(
                            "travel_monitor_config", Context.MODE_PRIVATE);
                    String json = foreign.getString("json", null);
                    if (json != null && json.length() > 8) {
                        Config c = Config.fromJson(new JSONObject(json));
                        if (c != null && c.routes != null && !c.routes.isEmpty()) {
                            Config cur = store.load();
                            if (cur.routes == null || cur.routes.isEmpty()
                                    || isDefaultOnly(cur)) {
                                store.save(c);
                                result.config = true;
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            } else {
                String raw = readUtf8(prefsXml);
                String json = extractPrefString(raw, "json");
                if (json != null && json.length() > 8) {
                    Config c = Config.fromJson(new JSONObject(json));
                    if (c != null && c.routes != null && !c.routes.isEmpty()) {
                        Config cur = store.load();
                        if (cur.routes == null || cur.routes.isEmpty() || isDefaultOnly(cur)) {
                            store.save(c);
                            result.config = true;
                        }
                    }
                }
            }
        } catch (Exception e) {
            Log.i(TAG, "config migrate skip: " + e.getMessage());
        }

        // 报价库
        try {
            File dbFile = other.getDatabasePath("prices.db");
            if (dbFile != null && dbFile.exists() && dbFile.canRead()) {
                result.prices = repo.importFromDbFile(dbFile);
            } else if (dbFile != null) {
                // 复制到缓存再读（个别机型 canRead 不准）
                File tmp = new File(context.getCacheDir(), "legacy_prices.db");
                if (copyFile(dbFile, tmp)) {
                    result.prices = repo.importFromDbFile(tmp);
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
            }
        } catch (Exception e) {
            Log.i(TAG, "db migrate skip: " + e.getMessage());
        }

        // 公共备份目录（电脑脚本 / 旧版导出可能写过）
        try {
            File pub = new File(context.getExternalFilesDir(null), "import");
            File cfg = new File(pub, "config.json");
            if (!result.config && cfg.exists()) {
                String json = readUtf8(cfg);
                Config c = Config.fromJson(new JSONObject(json));
                if (c != null && c.routes != null && !c.routes.isEmpty()) {
                    store.save(c);
                    result.config = true;
                }
            }
            File db = new File(pub, "prices.db");
            if (db.exists()) {
                result.prices += repo.importFromDbFile(db);
            }
        } catch (Exception e) {
            Log.i(TAG, "public import skip: " + e.getMessage());
        }

        return result;
    }

    private static boolean isDefaultOnly(Config c) {
        if (c == null || c.routes == null) {
            return true;
        }
        if (c.routes.size() != 1) {
            return false;
        }
        // 默认深圳→北京 单航线视为可被旧数据覆盖
        String label = c.routes.get(0).label();
        return label != null && label.contains("深圳") && label.contains("北京");
    }

    private static String readUtf8(File file) throws Exception {
        FileInputStream in = new FileInputStream(file);
        try {
            byte[] buf = new byte[(int) Math.min(file.length(), 2_000_000)];
            int n = in.read(buf);
            return new String(buf, 0, Math.max(0, n), Charset.forName("UTF-8"));
        } finally {
            in.close();
        }
    }

    private static boolean copyFile(File from, File to) {
        FileInputStream in = null;
        FileOutputStream out = null;
        try {
            in = new FileInputStream(from);
            out = new FileOutputStream(to);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Exception ignored) {
            }
            try {
                if (out != null) {
                    out.close();
                }
            } catch (Exception ignored) {
            }
        }
    }

    /** 从 SharedPreferences XML 里抠出 string 值（简易）。 */
    private static String extractPrefString(String xml, String key) {
        if (xml == null || key == null) {
            return null;
        }
        String marker = "name=\"" + key + "\"";
        int i = xml.indexOf(marker);
        if (i < 0) {
            return null;
        }
        int gt = xml.indexOf('>', i);
        if (gt < 0) {
            return null;
        }
        // <string ...>VALUE</string> 或 value="..."
        int valAttr = xml.indexOf("value=\"", i);
        if (valAttr > 0 && valAttr < gt) {
            int start = valAttr + 7;
            int end = xml.indexOf('"', start);
            return end > start ? unescapeXml(xml.substring(start, end)) : null;
        }
        int start = gt + 1;
        int end = xml.indexOf("</string>", start);
        if (end < 0) {
            return null;
        }
        return unescapeXml(xml.substring(start, end));
    }

    private static String unescapeXml(String s) {
        return s.replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&amp;", "&");
    }

    /** 导出本版数据到外部目录，便于电脑脚本 / 换机迁移。 */
    public static void exportBackup(Context context, ConfigStore store, PriceRepo repo) {
        try {
            File dir = new File(context.getExternalFilesDir(null), "backup");
            if (!dir.exists() && !dir.mkdirs()) {
                return;
            }
            Config c = store.load();
            File cfg = new File(dir, "config.json");
            FileOutputStream out = new FileOutputStream(cfg);
            try {
                byte[] bytes = c.toJson().toString().getBytes(Charset.forName("UTF-8"));
                out.write(bytes);
            } finally {
                out.close();
            }
            File dbSrc = context.getDatabasePath("prices.db");
            if (dbSrc != null && dbSrc.exists()) {
                copyFile(dbSrc, new File(dir, "prices.db"));
            }
        } catch (Exception e) {
            Log.w(TAG, "exportBackup: " + e.getMessage());
        }
    }

    public static String describeLegacyVersion(Context context, String pkg) {
        try {
            PackageInfo pi = context.getPackageManager().getPackageInfo(pkg, 0);
            return pkg + " v" + pi.versionName + " (" + pi.versionCode + ")";
        } catch (Exception e) {
            return pkg;
        }
    }
}
