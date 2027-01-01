package ru.dsh.battery;

import android.os.BatteryManager;

/**
 * A single snapshot of everything the app knows about the battery.
 * Capacity values are in mAh; current is signed from the battery's point of
 * view (positive while charging, negative while discharging).
 */
final class BatteryInfo {
    static final int SOURCE_NONE = 0;
    static final int SOURCE_SYSFS = 1;
    static final int SOURCE_CHARGE_COUNTER = 2;
    static final int SOURCE_ENERGY_COUNTER = 3;

    static final int CURRENT_SOURCE_NONE = 0;
    static final int CURRENT_SOURCE_BATTERY_MANAGER = 1;
    static final int CURRENT_SOURCE_SYSFS = 2;
    static final int CURRENT_SOURCE_AVERAGE = 3;
    static final int CURRENT_SOURCE_COUNTER = 4;

    boolean present = true;
    int percent = -1;
    int status = BatteryManager.BATTERY_STATUS_UNKNOWN;
    int plugged = 0;
    int health = BatteryManager.BATTERY_HEALTH_UNKNOWN;
    String technology;
    Float temperatureC;
    Integer voltageMv;
    Float currentMa;
    int currentSource = CURRENT_SOURCE_NONE;
    boolean currentEstimatePending;
    Long chargeCounterMah;
    long chargeCounterUah = -1L;
    Integer actualCapacityMah;
    int capacitySource = SOURCE_NONE;
    Integer designCapacityMah;
    boolean designFromSpec;
    Integer cycleCount;
    Integer systemChargeEtaMinutes;
    long updatedAtMs;

    boolean isCharging() {
        return status == BatteryManager.BATTERY_STATUS_CHARGING;
    }

    boolean isFull() {
        return status == BatteryManager.BATTERY_STATUS_FULL;
    }

    Float powerW() {
        if (voltageMv == null || currentMa == null) {
            return null;
        }
        return voltageMv * currentMa / 1_000_000f;
    }

    Integer healthPercent() {
        if (actualCapacityMah == null || designCapacityMah == null || designCapacityMah <= 0) {
            return null;
        }
        return Math.round(actualCapacityMah * 100f / designCapacityMah);
    }

    String pluggedLabel() {
        switch (plugged) {
            case BatteryManager.BATTERY_PLUGGED_AC:
                return "сеть";
            case BatteryManager.BATTERY_PLUGGED_USB:
                return "USB";
            case BatteryManager.BATTERY_PLUGGED_WIRELESS:
                return "беспроводная";
            case BatteryManager.BATTERY_PLUGGED_DOCK:
                return "док-станция";
            default:
                return null;
        }
    }

    String statusCaption() {
        if (status == BatteryManager.BATTERY_STATUS_CHARGING) {
            String source = pluggedLabel();
            return source == null ? "заряжается" : "заряжается · " + source;
        }
        if (status == BatteryManager.BATTERY_STATUS_FULL) {
            return "заряд полный";
        }
        if (status == BatteryManager.BATTERY_STATUS_DISCHARGING) {
            return "разряжается";
        }
        if (status == BatteryManager.BATTERY_STATUS_NOT_CHARGING) {
            return "не заряжается";
        }
        return "статус неизвестен";
    }

    String healthLabel() {
        switch (health) {
            case BatteryManager.BATTERY_HEALTH_GOOD:
                return "хорошее";
            case BatteryManager.BATTERY_HEALTH_OVERHEAT:
                return "перегрев";
            case BatteryManager.BATTERY_HEALTH_DEAD:
                return "износ";
            case BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE:
                return "перенапряжение";
            case BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE:
                return "сбой";
            case BatteryManager.BATTERY_HEALTH_COLD:
                return "холод";
            default:
                return null;
        }
    }

    String etaLabel() {
        if (isCharging() && systemChargeEtaMinutes != null && percent >= 0 && percent < 100) {
            return "До 100%";
        }
        if (currentMa == null) {
            return "Время";
        }
        if (currentMa > 50f) {
            return "До 100%";
        }
        if (currentMa < -50f) {
            return "До разряда";
        }
        return "Время";
    }

    /**
     * Rough time estimate based on the present current. Returns minutes,
     * capped at 24 hours, or null if there is not enough data.
     */
    Integer etaMinutes() {
        if (isCharging() && systemChargeEtaMinutes != null
                && percent >= 0 && percent < 100) {
            return Math.min(1440, Math.max(1, systemChargeEtaMinutes));
        }
        if (currentMa == null || percent < 0) {
            return null;
        }
        float current = currentMa;
        if (Math.abs(current) < 50f) {
            return null;
        }

        float remainingMah;
        if (current > 0f) {
            if (percent >= 100) {
                return 0;
            }
            if (actualCapacityMah != null && chargeCounterMah != null) {
                remainingMah = Math.max(0f, actualCapacityMah - chargeCounterMah);
            } else if (actualCapacityMah != null) {
                remainingMah = actualCapacityMah * (100 - percent) / 100f;
            } else if (chargeCounterMah != null && percent > 0) {
                remainingMah = chargeCounterMah * (100 - percent) / (float) percent;
            } else {
                return null;
            }
        } else {
            if (chargeCounterMah != null) {
                remainingMah = chargeCounterMah;
            } else if (actualCapacityMah != null) {
                remainingMah = actualCapacityMah * percent / 100f;
            } else {
                return null;
            }
        }

        if (remainingMah <= 0f) {
            return 0;
        }
        float minutes = remainingMah / Math.abs(current) * 60f;
        if (minutes >= 1440f) {
            return 1440;
        }
        return Math.max(1, Math.round(minutes));
    }
}
