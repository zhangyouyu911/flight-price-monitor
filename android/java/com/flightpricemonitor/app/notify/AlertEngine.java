package com.flightpricemonitor.app.notify;

import android.content.Context;

import com.flightpricemonitor.app.data.Config;
import com.flightpricemonitor.app.data.FlightPrice;
import com.flightpricemonitor.app.data.PriceRepo;
import com.flightpricemonitor.app.util.FormatUtil;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 价格提醒：复用 core/alerter.py 的阈值与去抖规则。 */
public class AlertEngine {

    private static final ExecutorService PUSH_EXEC =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "serverchan-push");
                t.setDaemon(true);
                return t;
            });

    private final Context context;
    private final PriceRepo repo;

    public AlertEngine(Context context, PriceRepo repo) {
        this.context = context.getApplicationContext();
        this.repo = repo;
    }

    public void check(Config config, Config.Leg leg, List<FlightPrice> prices) {
        if (prices == null || prices.isEmpty()) {
            return;
        }
        FlightPrice best = null;
        for (FlightPrice p : prices) {
            if (best == null || p.price < best.price) {
                best = p;
            }
        }
        if (best == null || best.price <= 0) {
            return;
        }
        double threshold = leg.route.alertThresholdFor(leg.isReturn);
        String key = leg.key();
        if (threshold > 0 && best.price > threshold) {
            // 涨出阈值：清除状态，下次跌破按“首次”重新推
            repo.clearAlertState(key);
            return;
        }
        Double last = repo.getAlertState(key);
        if (!shouldPush(best.price, last, config)) {
            return;
        }
        String title = "出行提醒 " + leg.label();
        String text = leg.label() + "\n"
                + Config.platformLabel(best.platform) + " ¥" + FormatUtil.money(best.price)
                + (best.summary().isEmpty() ? "" : "\n" + best.summary())
                + (last == null ? "\n首次记录" : "\n上次 ¥" + FormatUtil.money(last));
        NotificationHelper.notifyAlert(context, title, text);
        if (ServerChanNotifier.ENABLED && config.serverChanEnabled) {
            final String sendKey = config.serverChanKey;
            final String pushTitle = title;
            final String pushText = text;
            PUSH_EXEC.execute(() -> ServerChanNotifier.send(sendKey, pushTitle, pushText));
        }
        repo.setAlertState(key, best.price);
    }

    private static boolean shouldPush(double current, Double last, Config config) {
        if (last == null) {
            return true;
        }
        double diff = current - last;
        return diff <= -config.pushDropMin || diff >= config.pushRiseMin;
    }
}
