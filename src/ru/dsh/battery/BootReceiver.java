package ru.dsh.battery;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;

/**
 * Restores an opted-in background monitor after a reboot or an app update.
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) {
            return;
        }
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }

        SharedPreferences preferences = context.getSharedPreferences(
                BatteryMonitorService.PREFS, Context.MODE_PRIVATE);
        if (!preferences.getBoolean(BatteryMonitorService.KEY_ENABLED, false)) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }

        try {
            context.startForegroundService(
                    new Intent(context, BatteryMonitorService.class));
        } catch (RuntimeException ignored) {
            // Some Android versions disallow background foreground-service
            // starts. The monitor still starts the next time the app is opened.
        }
    }
}
