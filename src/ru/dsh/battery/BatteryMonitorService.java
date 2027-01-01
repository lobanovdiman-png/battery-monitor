package ru.dsh.battery;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.media.AudioAttributes;
import android.media.RingtoneManager;

/**
 * Opt-in foreground monitor. It never wakes the CPU itself: readings are
 * refreshed when Android announces a battery change and on a relaxed timer
 * while the device is already awake.
 */
public final class BatteryMonitorService extends Service {
    static final String PREFS = "battery_monitor";
    static final String KEY_ENABLED = "enabled";
    static final String ACTION_STOP = "ru.dsh.battery.action.STOP_MONITOR";

    static final String CHANNEL_MONITOR = "battery_monitor";
    static final String CHANNEL_ALERTS = "battery_alerts";

    private static final int NOTIFICATION_ID = 1001;
    private static final int LOW_ALERT_ID = 1002;
    private static final int HOT_ALERT_ID = 1003;
    private static final long ALERT_COOLDOWN_MS = 30L * 60L * 1000L;
    private static final String KEY_LAST_LOW_ALERT = "last_low_alert";
    private static final String KEY_LAST_HOT_ALERT = "last_hot_alert";
    private static final long REFRESH_MS = 30_000L;

    private static final long LOW_PERCENT = 15;
    private static final long LOW_CLEAR_PERCENT = 17;
    private static final float HOT_CELSIUS = 43f;
    private static final float HOT_CLEAR_CELSIUS = 41.5f;

    static volatile boolean sRunning;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private BatteryInfoReader reader;
    private NotificationManager notificationManager;
    private SharedPreferences preferences;

    private final Runnable periodicRefresh = new Runnable() {
        @Override
        public void run() {
            if (sRunning) {
                refreshAndNotify();
            }
            handler.postDelayed(this, REFRESH_MS);
        }
    };

    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (sRunning) {
                refreshAndNotify();
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        reader = new BatteryInfoReader(this);
        notificationManager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        preferences = getSharedPreferences(PREFS, MODE_PRIVATE);
        createChannels();
        registerBatteryReceiver();
        handler.postDelayed(periodicRefresh, REFRESH_MS);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            preferences.edit().putBoolean(KEY_ENABLED, false).apply();
            stopMonitoring();
            return START_NOT_STICKY;
        }

        if (intent == null && !preferences.getBoolean(KEY_ENABLED, false)) {
            stopSelf();
            return START_NOT_STICKY;
        }

        preferences.edit().putBoolean(KEY_ENABLED, true).apply();

        // Show a notification immediately so the five-second foreground
        // deadline is never at the mercy of a slow sysfs read.
        Notification startup = new Notification.Builder(this, CHANNEL_MONITOR)
                .setSmallIcon(R.drawable.ic_stat_battery)
                .setContentTitle("Батарея под наблюдением")
                .setContentText("Считываю данные…")
                .setContentIntent(contentIntent())
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_STATUS)
                .setColor(Ui.ACCENT)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, startup,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, startup);
        }
        sRunning = true;
        refreshAndNotify();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        sRunning = false;
        handler.removeCallbacks(periodicRefresh);
        try {
            unregisterReceiver(batteryReceiver);
        } catch (IllegalArgumentException ignored) {
            // Receiver was already unregistered.
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        if (!preferences.getBoolean(KEY_ENABLED, false)) {
            notificationManager.cancel(LOW_ALERT_ID);
            notificationManager.cancel(HOT_ALERT_ID);
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void stopMonitoring() {
        handler.removeCallbacks(periodicRefresh);
        stopForeground(STOP_FOREGROUND_REMOVE);
        sRunning = false;
        notificationManager.cancel(NOTIFICATION_ID);
        notificationManager.cancel(LOW_ALERT_ID);
        notificationManager.cancel(HOT_ALERT_ID);
        stopSelf();
    }

    private void registerBatteryReceiver() {
        IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(batteryReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(batteryReceiver, filter);
            }
        } catch (RuntimeException ignored) {
            try {
                registerReceiver(batteryReceiver, filter);
            } catch (RuntimeException ignoredAgain) {
                // The 60-second timer still refreshes the monitor.
            }
        }
    }

    private void refreshAndNotify() {
        if (!sRunning || notificationManager == null) {
            return;
        }
        BatteryInfo info = reader.read();
        BatteryHistory.get(this).record(info);
        notificationManager.notify(NOTIFICATION_ID, buildMonitorNotification(info));
        handleAlerts(info);
    }

    private Notification buildMonitorNotification(BatteryInfo info) {
        String text = monitorText(info);
        return new Notification.Builder(this, CHANNEL_MONITOR)
                .setSmallIcon(R.drawable.ic_stat_battery)
                .setContentTitle("Батарея под наблюдением")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(contentIntent())
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_STATUS)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setColor(Ui.ACCENT)
                .build();
    }

    private String monitorText(BatteryInfo info) {
        StringBuilder text = new StringBuilder();
        text.append(info.statusCaption());
        if (info.percent >= 0) {
            text.append(" · ").append(info.percent).append(" %");
        }
        if (info.temperatureC != null) {
            text.append(" · ").append(Ui.decimal(info.temperatureC, 1)).append(" °C");
        }
        if (info.currentMa != null) {
            if (info.currentSource == BatteryInfo.CURRENT_SOURCE_COUNTER) {
                text.append(" · ≈ ");
            } else {
                text.append(" · ");
            }
            text.append(currentText(info.currentMa));
        }
        return text.toString();
    }

    private static String currentText(float currentMa) {
        float magnitude = Math.abs(currentMa);
        String sign = currentMa > 10f ? "+" : currentMa < -10f ? "−" : "";
        if (magnitude >= 1000f) {
            return sign + Ui.decimal(magnitude / 1000f, 2) + " А";
        }
        return sign + Math.round(magnitude) + " мА";
    }

    private PendingIntent contentIntent() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void handleAlerts(BatteryInfo info) {
        long now = System.currentTimeMillis();

        boolean low = info.percent >= 0 && info.percent <= LOW_PERCENT
                && !info.isCharging() && !info.isFull();
        if (low) {
            long last = preferences.getLong(KEY_LAST_LOW_ALERT, 0L);
            if (now - last > ALERT_COOLDOWN_MS) {
                notifyLow(info);
                preferences.edit().putLong(KEY_LAST_LOW_ALERT, now).apply();
            }
        } else if (info.percent > LOW_CLEAR_PERCENT || info.isCharging() || info.isFull()) {
            notificationManager.cancel(LOW_ALERT_ID);
        }

        boolean hot = info.temperatureC != null
                && info.temperatureC >= HOT_CELSIUS;
        if (hot) {
            long last = preferences.getLong(KEY_LAST_HOT_ALERT, 0L);
            if (now - last > ALERT_COOLDOWN_MS) {
                notifyHot(info);
                preferences.edit().putLong(KEY_LAST_HOT_ALERT, now).apply();
            }
        } else if (info.temperatureC != null && info.temperatureC < HOT_CLEAR_CELSIUS) {
            notificationManager.cancel(HOT_ALERT_ID);
        }
    }

    private void notifyLow(BatteryInfo info) {
        Notification notification = new Notification.Builder(this, CHANNEL_ALERTS)
                .setSmallIcon(R.drawable.ic_stat_battery)
                .setContentTitle("Низкий заряд батареи")
                .setContentText("Осталось " + info.percent
                        + " %. Подключите зарядное устройство.")
                .setContentIntent(contentIntent())
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_STATUS)
                .setColor(Ui.WARN)
                .build();
        notificationManager.notify(LOW_ALERT_ID, notification);
    }

    private void notifyHot(BatteryInfo info) {
        String temperature = info.temperatureC == null
                ? "" : " " + Ui.decimal(info.temperatureC, 1) + " °C";
        Notification notification = new Notification.Builder(this, CHANNEL_ALERTS)
                .setSmallIcon(R.drawable.ic_stat_battery)
                .setContentTitle("Батарея нагревается")
                .setContentText("Температура" + temperature
                        + ". Проверьте зарядку и нагрузку.")
                .setContentIntent(contentIntent())
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_STATUS)
                .setColor(Ui.BAD)
                .build();
        notificationManager.notify(HOT_ALERT_ID, notification);
    }

    private void createChannels() {
        NotificationChannel monitor = new NotificationChannel(CHANNEL_MONITOR,
                getString(R.string.channel_monitor_name), NotificationManager.IMPORTANCE_LOW);
        monitor.setDescription(getString(R.string.channel_monitor_description));
        monitor.setShowBadge(false);
        notificationManager.createNotificationChannel(monitor);

        NotificationChannel alerts = new NotificationChannel(CHANNEL_ALERTS,
                getString(R.string.channel_alerts_name), NotificationManager.IMPORTANCE_HIGH);
        alerts.setDescription(getString(R.string.channel_alerts_description));
        alerts.enableVibration(true);
        AudioAttributes audioAttributes = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        alerts.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                audioAttributes);
        notificationManager.createNotificationChannel(alerts);
    }
}
