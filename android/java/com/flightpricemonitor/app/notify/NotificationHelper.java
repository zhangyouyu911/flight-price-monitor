package com.flightpricemonitor.app.notify;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

import com.flightpricemonitor.app.MainActivity;
import com.flightpricemonitor.app.R;

/** 通知渠道与通知构造。 */
public final class NotificationHelper {

    public static final String CHANNEL_SERVICE = "monitor_service";
    public static final String CHANNEL_ALERT = "price_alert";
    public static final int SERVICE_ID = 1001;
    public static final int ALERT_ID = 2001;

    private NotificationHelper() {
    }

    public static void ensureChannels(Context context) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel service = new NotificationChannel(
                CHANNEL_SERVICE, "监控服务", NotificationManager.IMPORTANCE_LOW);
        service.setDescription("后台机票监控运行状态");
        nm.createNotificationChannel(service);
        NotificationChannel alert = new NotificationChannel(
                CHANNEL_ALERT, "价格提醒", NotificationManager.IMPORTANCE_HIGH);
        alert.setDescription("出行价格变化提醒");
        nm.createNotificationChannel(alert);
    }

    public static Notification serviceNotification(Context context, String text) {
        ensureChannels(context);
        return new Notification.Builder(context, CHANNEL_SERVICE)
                .setSmallIcon(R.drawable.ic_stat_price)
                .setContentTitle("机票监控")
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(mainIntent(context))
                .build();
    }

    public static void notifyAlert(Context context, String title, String text) {
        ensureChannels(context);
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        Notification n = new Notification.Builder(context, CHANNEL_ALERT)
                .setSmallIcon(R.drawable.ic_stat_price)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(mainIntent(context))
                .build();
        nm.notify(ALERT_ID, n);
    }

    public static void notifyTest(Context context) {
        notifyAlert(context, "机票监控 测试", "通知渠道正常，价格变化时会在这里提醒你。");
    }

    private static PendingIntent mainIntent(Context context) {
        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
