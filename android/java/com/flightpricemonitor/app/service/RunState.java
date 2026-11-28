package com.flightpricemonitor.app.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 抓取运行状态，供界面轮询展示。 */
public final class RunState {

    public static volatile boolean running = false;
    public static volatile String status = "空闲";
    public static volatile String startedAt = "";
    public static volatile String lastFinishedAt = "";
    public static volatile long startedAtMs = 0L;
    /** 有新报价入库时递增，界面据此边抓边刷新。 */
    public static volatile int priceTick = 0;
    public static volatile int progressDone = 0;
    public static volatile int progressTotal = 0;

    private static final List<String> LOGS = Collections.synchronizedList(new ArrayList<String>());

    private RunState() {
    }

    /**
     * UI 点击「立即抓取」时调用：立刻进入忙碌态，不重置已有计时/日志。
     * 真正开抓由 {@link #beginCrawl} 接管。
     */
    public static synchronized void markStarting(String text) {
        running = true;
        if (startedAtMs <= 0L) {
            startedAtMs = System.currentTimeMillis();
            startedAt = nowTime();
        }
        status = text == null ? "正在启动抓取…" : text;
    }

    /**
     * 服务侧开抓：若 UI 已 markStarting，则保留计时，只更新文案并清空上一轮日志。
     */
    public static synchronized void beginCrawl(String text) {
        running = true;
        boolean fresh = startedAtMs <= 0L;
        if (fresh) {
            startedAtMs = System.currentTimeMillis();
            startedAt = nowTime();
        }
        progressDone = 0;
        progressTotal = 0;
        LOGS.clear();
        status = text == null ? "抓取中…" : text;
    }

    /** @deprecated 用 {@link #beginCrawl} / {@link #markStarting}，避免双 begin 清状态 */
    public static void begin(String text) {
        beginCrawl(text);
    }

    public static void setStatus(String text) {
        status = text == null ? "" : text;
    }

    public static void setProgress(int done, int total) {
        progressDone = Math.max(0, done);
        progressTotal = Math.max(0, total);
    }

    public static void bumpPrice() {
        priceTick++;
    }

    public static synchronized void end(String text) {
        running = false;
        status = text == null ? "空闲" : text;
        lastFinishedAt = nowTime();
        startedAtMs = 0L;
        progressDone = 0;
        progressTotal = 0;
    }

    public static void addLog(String line) {
        if (line == null) {
            return;
        }
        synchronized (LOGS) {
            LOGS.add(line);
            while (LOGS.size() > 200) {
                LOGS.remove(0);
            }
        }
    }

    public static List<String> logs() {
        synchronized (LOGS) {
            return new ArrayList<>(LOGS);
        }
    }

    public static int elapsedSec() {
        if (startedAtMs <= 0L) {
            return 0;
        }
        long ms = System.currentTimeMillis() - startedAtMs;
        return (int) Math.max(0L, ms / 1000L);
    }

    public static String nowTime() {
        return new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.CHINA)
                .format(new java.util.Date());
    }
}
