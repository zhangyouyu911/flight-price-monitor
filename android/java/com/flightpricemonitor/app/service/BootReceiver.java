package com.flightpricemonitor.app.service;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import com.flightpricemonitor.app.data.Config;
import com.flightpricemonitor.app.data.ConfigStore;

/** 开机后按配置恢复监控。 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            return;
        }
        Config config = new ConfigStore(context).load();
        if (!config.monitoring || config.routes.isEmpty()) {
            return;
        }
        Intent service = new Intent(context, MonitorService.class);
        service.setAction(MonitorService.ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(service);
        } else {
            context.startService(service);
        }
    }
}
