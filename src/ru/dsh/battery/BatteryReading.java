package ru.dsh.battery;

/**
 * Pure data record used by history storage and the statistics engine. Keeping
 * it free of Android imports makes the cycle arithmetic easy to test on a
 * desktop JVM as well.
 */
final class BatteryReading {
    // Values match android.os.BatteryManager.BATTERY_STATUS_*.
    static final int STATUS_UNKNOWN = 1;
    static final int STATUS_CHARGING = 2;
    static final int STATUS_DISCHARGING = 3;
    static final int STATUS_NOT_CHARGING = 4;
    static final int STATUS_FULL = 5;

    final long timestampMs;
    final int level;
    final Float temperatureC;
    final Integer voltageMv;
    final Float currentMa;
    final long chargeUah;
    final int status;
    final int plugged;

    BatteryReading(long timestampMs, int level, Float temperatureC, Integer voltageMv,
            Float currentMa, long chargeUah, int status, int plugged) {
        this.timestampMs = timestampMs;
        this.level = level;
        this.temperatureC = temperatureC;
        this.voltageMv = voltageMv;
        this.currentMa = currentMa;
        this.chargeUah = chargeUah;
        this.status = status;
        this.plugged = plugged;
    }

    boolean hasChargeCounter() {
        return chargeUah >= 0L;
    }
}
