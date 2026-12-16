package com.captiveautologin;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Restarts the WiFi watcher after a reboot or an app update, if it was switched on. */
public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent intent) {
        String a = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) return;
        if (!new Store(c).isEnabled()) return;
        try {
            MonitorService.start(c);
        } catch (RuntimeException e) {
            // Some Android versions refuse background starts after an update; opening the app restarts it.
            new Store(c).log("Couldn't restart watcher automatically: " + e.getClass().getSimpleName());
        }
    }
}
