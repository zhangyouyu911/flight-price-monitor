package com.flightpricemonitor.app.service;

import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import com.flightpricemonitor.app.crawl.CrawlEngine;
import com.flightpricemonitor.app.data.Config;
import com.flightpricemonitor.app.data.ConfigStore;
import com.flightpricemonitor.app.notify.NotificationHelper;

import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 前台监控服务：按「间隔 ± 抖动」循环抓取，支持立即抓取与停止。 */
public class MonitorService extends Service {

    public static final String ACTION_START = "com.flightpricemonitor.app.action.START";
    public static final String ACTION_STOP = "com.flightpricemonitor.app.action.STOP";
    public static final String ACTION_RUN_ONCE = "com.flightpricemonitor.app.action.RUN_ONCE";

    private static volatile boolean sBusy = false;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Random random = new Random();

    private ExecutorService executor;
    private PowerManager.WakeLock wakeLock;
    private volatile boolean looping = false;
    private volatile boolean destroyed = false;

    /** 供 UI 判断：服务已占用抓取通道（早于 RunState 文案更新）。 */
    public static boolean isBusy() {
        return sBusy;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        executor = Executors.newSingleThreadExecutor();
        NotificationHelper.ensureChannels(this);
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "flightpricemonitor:monitor");
            wakeLock.setReferenceCounted(false);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();

        if (ACTION_STOP.equals(action)) {
            looping = false;
            handler.removeCallbacks(runTask);
            new ConfigStore(this).setMonitoring(false);
            if (!sBusy) {
                RunState.end("监控已停止");
            }
            stopSelf();
            return START_NOT_STICKY;
        }

        startForeground(NotificationHelper.SERVICE_ID,
                NotificationHelper.serviceNotification(this, "准备抓取…"));

        if (ACTION_RUN_ONCE.equals(action)) {
            if (!sBusy) {
                handler.removeCallbacks(runTask);
                handler.post(runTask);
            } else {
                RunState.setStatus(RunState.nowTime() + "  抓取进行中，请稍候…");
            }
            return looping ? START_STICKY : START_NOT_STICKY;
        }

        if (ACTION_START.equals(action)) {
            looping = true;
            new ConfigStore(this).setMonitoring(true);
            if (!sBusy) {
                handler.removeCallbacks(runTask);
                handler.post(runTask);
            }
            return START_STICKY;
        }

        Config config = new ConfigStore(this).load();
        if (config.monitoring) {
            looping = true;
            handler.post(runTask);
            return START_STICKY;
        }
        stopSelf();
        return START_NOT_STICKY;
    }

    private final Runnable runTask = new Runnable() {
        @Override
        public void run() {
            if (sBusy || destroyed) {
                return;
            }
            sBusy = true;
            // 与 UI 同步：后台定时抓取也立刻显示忙碌，避免「空闲可点」窗口
            RunState.markStarting(RunState.nowTime() + "  准备抓取…");
            updateNotification(RunState.status);
            if (executor == null) {
                sBusy = false;
                RunState.end("抓取服务未就绪");
                return;
            }
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    runCrawl();
                }
            });
        }
    };

    private void runCrawl() {
        Config config = new ConfigStore(this).load();
        RunState.beginCrawl(RunState.nowTime() + "  开始抓取…");
        updateNotification(RunState.status);
        acquireWake();
        String summary;
        try {
            CrawlEngine engine = new CrawlEngine(this);
            CrawlEngine.Result result = engine.runOnce(config, new CrawlEngine.Listener() {
                @Override
                public void onLog(String line) {
                    RunState.addLog(line);
                    String stamped = RunState.nowTime() + "  " + line;
                    RunState.setStatus(stamped);
                    updateNotification(stamped);
                }

                @Override
                public void onProgress(int done, int total) {
                    RunState.setProgress(done, total);
                }

                @Override
                public void onPriceUpdated() {
                    RunState.bumpPrice();
                }
            });
            if (result.total == 0 && !result.failures.isEmpty()) {
                // 权限未开、无航线等启动前失败：直接展示原因，避免「完成 0/0，失败 1」难懂
                summary = result.failures.get(0);
                for (String f : result.failures) {
                    RunState.addLog("失败 · " + f);
                }
            } else {
                if (result.elapsedMs > 0) {
                    summary = result.timingSummary() + " · " + RunState.nowTime();
                } else {
                    summary = "完成 " + result.success + "/" + result.total
                            + " · 用时 " + RunState.elapsedSec() + " 秒 · " + RunState.nowTime();
                }
                if (result.legTotal > 0 && result.legCovered < result.legTotal) {
                    summary += "，未覆盖 " + (result.legTotal - result.legCovered) + " 段（点状态看详情）";
                } else if (!result.failures.isEmpty() && result.legCovered >= result.legTotal) {
                    // 有平台失败但航段已覆盖：不刷屏，细节已在日志
                } else if (!result.failures.isEmpty()) {
                    summary += "，失败 " + result.failures.size() + "（点状态看详情）";
                }
                for (String f : result.failures) {
                    RunState.addLog("失败 · " + f);
                }
            }
            RunState.setStatus(summary);
        } catch (Throwable t) {
            summary = "查询异常：" + t.getMessage() + " · " + RunState.nowTime();
        } finally {
            releaseWake();
        }
        RunState.end(summary);
        updateNotification(summary);
        sBusy = false;

        if (looping && !destroyed) {
            long delay = nextDelay(config);
            handler.removeCallbacks(runTask);
            handler.postDelayed(runTask, delay);
        } else if (!looping && !destroyed) {
            stopForeground(true);
            stopSelf();
        }
    }

    private long nextDelay(Config config) {
        // 最低 30 分钟，避免过频查询触发访问限制
        long base = Math.max(30, config.intervalMinutes) * 60000L;
        int jitter = Math.max(0, config.jitterMinutes);
        long delta = 0;
        if (jitter > 0) {
            delta = (long) (random.nextInt(jitter * 2 + 1) - jitter) * 60000L;
        }
        return Math.max(30 * 60000L, base + delta);
    }

    private void updateNotification(String text) {
        try {
            String shown = text == null ? "" : text;
            if (shown.length() > 120) {
                shown = shown.substring(0, 120) + "…";
            }
            NotificationManager nm = (NotificationManager)
                    getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NotificationHelper.SERVICE_ID,
                        NotificationHelper.serviceNotification(this, shown));
            }
        } catch (Throwable ignored) {
        }
    }

    private void acquireWake() {
        try {
            if (wakeLock != null && !wakeLock.isHeld()) {
                wakeLock.acquire(10 * 60 * 1000L);
            }
        } catch (Throwable ignored) {
        }
    }

    private void releaseWake() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        looping = false;
        handler.removeCallbacks(runTask);
        if (executor != null) {
            executor.shutdownNow();
        }
        releaseWake();
        sBusy = false;
        if (RunState.running) {
            RunState.end("监控已停止");
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
