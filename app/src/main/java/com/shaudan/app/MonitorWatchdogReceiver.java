package com.shaudan.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 定时探活：扫描定时器丢失时重新挂上。 */
public class MonitorWatchdogReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        OrderMonitorService service = OrderMonitorService.instance;
        if (service != null) {
            service.ensureScanAlive();
        }
    }
}
