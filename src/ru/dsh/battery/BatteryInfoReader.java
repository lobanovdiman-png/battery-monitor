package ru.dsh.battery;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Reads the public BatteryManager values first, then the Linux power-supply
 * nodes as a fallback. Some devices expose the real full-charge capacity and
 * cycle counter in sysfs; where they do not, capacity is estimated from the
 * remaining charge counter and the state-of-charge.
 */
final class BatteryInfoReader {
    private static final String BATTERY_DIR = "/sys/class/power_supply/battery";
    private static final long COUNTER_MAX_AGE_MS = 60_000L;
    private static final long COUNTER_MIN_SPAN_MS = 30_000L;

    private final Context context;
    private final BatteryManager batteryManager;
    private final ArrayDeque<CounterSample> counterSamples = new ArrayDeque<>();
    private int counterStatus = Integer.MIN_VALUE;

    BatteryInfoReader(Context context) {
        this.context = context.getApplicationContext();
        this.batteryManager = (BatteryManager) this.context.getSystemService(Context.BATTERY_SERVICE);
    }

    BatteryInfo read() {
        BatteryInfo info = new BatteryInfo();
        info.updatedAtMs = System.currentTimeMillis();
        Long bmCurrentRaw = null;
        Integer bmCurrentAverageRaw = null;
        Long bmEnergyRaw = null;
        Float chargeCounterMah = null;

        Intent battery = readStickyBatteryIntent();
        if (battery != null) {
            int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            if (level >= 0 && scale > 0) {
                info.percent = clamp(Math.round(level * 100f / scale), 0, 100);
            }
            info.status = battery.getIntExtra(BatteryManager.EXTRA_STATUS,
                    BatteryManager.BATTERY_STATUS_UNKNOWN);
            info.plugged = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            info.health = battery.getIntExtra(BatteryManager.EXTRA_HEALTH,
                    BatteryManager.BATTERY_HEALTH_UNKNOWN);
            info.present = battery.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true);
            info.technology = battery.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY);
            int cycleCount = Integer.MIN_VALUE;
            try {
                cycleCount = battery.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT,
                        Integer.MIN_VALUE);
            } catch (RuntimeException ignored) {
                // Some vendor builds put a different type in this extra.
            }
            if (cycleCount > 0 && cycleCount <= 100000) {
                info.cycleCount = cycleCount;
            }
            int temperature = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,
                    Integer.MIN_VALUE);
            if (temperature != Integer.MIN_VALUE && temperature > -400 && temperature < 1000) {
                info.temperatureC = temperature / 10f;
            }
            int voltage = battery.getIntExtra(BatteryManager.EXTRA_VOLTAGE, Integer.MIN_VALUE);
            if (voltage >= 2000 && voltage <= 6000) {
                info.voltageMv = voltage;
            }
        }

        if (batteryManager != null) {
            if (info.percent < 0) {
                Integer percent = intProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                if (percent != null) {
                    info.percent = clamp(percent, 0, 100);
                }
            }

            Long chargeCounter = longProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
            if (chargeCounter != null) {
                chargeCounterMah = chargeCounterToMahFloat(chargeCounter, info.percent);
                if (chargeCounterMah != null) {
                    info.chargeCounterMah = (long) Math.round(chargeCounterMah);
                }
            }

            Long current = longProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
            bmCurrentRaw = current;
            if (current == null) {
                Integer currentInt = intProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
                if (currentInt != null) {
                    bmCurrentRaw = (long) currentInt;
                }
            }
            bmCurrentAverageRaw = intProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                bmEnergyRaw = longProperty(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                try {
                    long remainingMs = batteryManager.computeChargeTimeRemaining();
                    if (remainingMs > 0) {
                        info.systemChargeEtaMinutes = (int) Math.max(1L,
                                Math.min(1440L, Math.round(remainingMs / 60000f)));
                    }
                } catch (Throwable ignored) {
                    // Not all devices implement the estimate.
                }
            }
        }

        SysfsBattery sysfs = readSysfs();

        // Pull the remaining fields from sysfs only when the framework did not
        // provide them.
        if (info.temperatureC == null && sysfs.temperatureRaw != null) {
            info.temperatureC = normalizeTemperature(sysfs.temperatureRaw);
        }
        if (info.voltageMv == null && sysfs.voltageRaw != null) {
            info.voltageMv = normalizeVoltageMv(sysfs.voltageRaw);
        }
        Float bmCurrentMa = bmCurrentRaw == null ? null : bmCurrentRaw / 1000f;
        Float bmAverageMa = bmCurrentAverageRaw == null
                ? null : bmCurrentAverageRaw / 1000f;
        Float sysCurrentMa = sysfs.currentRaw == null ? null : sysfs.currentRaw / 1000f;
        if (info.chargeCounterMah == null && sysfs.chargeCounterUah != null) {
            chargeCounterMah = chargeCounterToMahFloat(sysfs.chargeCounterUah, info.percent);
            if (chargeCounterMah != null) {
                info.chargeCounterMah = (long) Math.round(chargeCounterMah);
            }
        }

        Float counterCurrent = null;
        if (chargeCounterMah != null) {
            info.chargeCounterUah = Math.round(chargeCounterMah * 1000f);
            counterCurrent = updateCounterCurrent(info.updatedAtMs,
                    info.chargeCounterUah, info.status);
        }

        info.currentSource = BatteryInfo.CURRENT_SOURCE_NONE;
        if (bmCurrentMa != null && isCredibleCurrent(bmCurrentMa)) {
            info.currentMa = bmCurrentMa;
            info.currentSource = BatteryInfo.CURRENT_SOURCE_BATTERY_MANAGER;
        } else if (sysCurrentMa != null && isCredibleCurrent(sysCurrentMa)) {
            info.currentMa = sysCurrentMa;
            info.currentSource = BatteryInfo.CURRENT_SOURCE_SYSFS;
        } else if (bmAverageMa != null && isCredibleCurrent(bmAverageMa)) {
            info.currentMa = bmAverageMa;
            info.currentSource = BatteryInfo.CURRENT_SOURCE_AVERAGE;
        } else if (counterCurrent != null && isCredibleCurrent(counterCurrent)) {
            info.currentMa = counterCurrent;
            info.currentSource = BatteryInfo.CURRENT_SOURCE_COUNTER;
        } else {
            boolean active = info.status == BatteryManager.BATTERY_STATUS_CHARGING
                    || info.status == BatteryManager.BATTERY_STATUS_DISCHARGING;
            if (!active) {
                if (bmCurrentMa != null) {
                    info.currentMa = bmCurrentMa;
                    info.currentSource = BatteryInfo.CURRENT_SOURCE_BATTERY_MANAGER;
                } else if (sysCurrentMa != null) {
                    info.currentMa = sysCurrentMa;
                    info.currentSource = BatteryInfo.CURRENT_SOURCE_SYSFS;
                } else if (bmAverageMa != null) {
                    info.currentMa = bmAverageMa;
                    info.currentSource = BatteryInfo.CURRENT_SOURCE_AVERAGE;
                } else if (counterCurrent != null) {
                    info.currentMa = counterCurrent;
                    info.currentSource = BatteryInfo.CURRENT_SOURCE_COUNTER;
                }
            }
        }
        if (info.cycleCount == null && sysfs.cycleCount != null
                && sysfs.cycleCount > 0 && sysfs.cycleCount <= 100000) {
            info.cycleCount = sysfs.cycleCount.intValue();
        }
        if ((info.technology == null || info.technology.trim().isEmpty())
                && sysfs.technology != null) {
            info.technology = sysfs.technology;
        }
        if (info.health == BatteryManager.BATTERY_HEALTH_UNKNOWN && sysfs.health != null) {
            Integer mapped = mapHealth(sysfs.health);
            if (mapped != null) {
                info.health = mapped;
            }
        }

        // BatteryManager documents positive current while charging. Some
        // sysfs implementations use the opposite sign, so make the displayed
        // sign follow the charging state unless the value is basically zero.
        if (info.currentMa != null) {
            if (info.status == BatteryManager.BATTERY_STATUS_CHARGING && info.currentMa < -10f) {
                info.currentMa = -info.currentMa;
            } else if (info.status == BatteryManager.BATTERY_STATUS_DISCHARGING
                    && info.currentMa > 10f) {
                info.currentMa = -info.currentMa;
            }
        }
        info.currentEstimatePending = info.currentMa == null && counterCurrent == null
                && chargeCounterMah != null
                && (info.status == BatteryManager.BATTERY_STATUS_CHARGING
                || info.status == BatteryManager.BATTERY_STATUS_DISCHARGING);

        // Real full-charge capacity: prefer the controller's own value.
        Long fullMah = normalizeFullCapacity(sysfs.chargeFullUah);
        if (fullMah != null) {
            info.actualCapacityMah = fullMah.intValue();
            info.capacitySource = BatteryInfo.SOURCE_SYSFS;
        }

        if (info.actualCapacityMah == null && info.chargeCounterMah != null
                && info.percent > 0) {
            float estimate = info.chargeCounterMah / (info.percent / 100f);
            if (isPlausibleCapacity(estimate)) {
                info.actualCapacityMah = Math.round(estimate / 10f) * 10;
                info.capacitySource = BatteryInfo.SOURCE_CHARGE_COUNTER;
            }
        }

        // Energy counter is a last-resort way to estimate full capacity.
        if (info.actualCapacityMah == null && info.percent > 0 && info.voltageMv != null
                && bmEnergyRaw != null) {
            if (bmEnergyRaw > 0) {
                float remainingMah = bmEnergyRaw / 1_000_000_000f
                        / (info.voltageMv / 1000f) * 1000f;
                float estimate = remainingMah / (info.percent / 100f);
                if (isPlausibleCapacity(estimate)) {
                    info.actualCapacityMah = Math.round(estimate / 10f) * 10;
                    info.capacitySource = BatteryInfo.SOURCE_ENERGY_COUNTER;
                }
            }
        }

        Long designMah = normalizeFullCapacity(sysfs.fullDesignUah);
        if (designMah != null) {
            info.designCapacityMah = designMah.intValue();
        } else {
            Integer known = knownDesignCapacity();
            if (known != null) {
                info.designCapacityMah = known;
                info.designFromSpec = true;
            }
        }

        return info;
    }

    private Intent readStickyBatteryIntent() {
        IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                return context.registerReceiver(null, filter, Context.RECEIVER_NOT_EXPORTED);
            } catch (Throwable ignored) {
                // Fall through to the pre-Android-13 overload.
            }
        }
        try {
            return context.registerReceiver(null, filter);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Integer intProperty(int property) {
        if (batteryManager == null) {
            return null;
        }
        try {
            int value = batteryManager.getIntProperty(property);
            return value == Integer.MIN_VALUE ? null : value;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Long longProperty(int property) {
        if (batteryManager == null) {
            return null;
        }
        try {
            long value = batteryManager.getLongProperty(property);
            return value == Long.MIN_VALUE ? null : value;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Integer knownDesignCapacity() {
        String model = Build.MODEL == null ? "" : Build.MODEL.toUpperCase(Locale.US);
        // Galaxy Z Fold4 has a 4400 mAh typical dual-cell battery. This is
        // only a fallback for devices whose power-supply driver does not
        // publish charge_full_design.
        if (model.startsWith("SM-F936")) {
            return 4400;
        }
        return null;
    }

    private static Integer mapHealth(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim().toLowerCase(Locale.US);
        if (value.contains("good")) {
            return BatteryManager.BATTERY_HEALTH_GOOD;
        }
        if (value.contains("overheat") || value.contains("hot")) {
            return BatteryManager.BATTERY_HEALTH_OVERHEAT;
        }
        if (value.contains("dead") || value.contains("fail")) {
            return BatteryManager.BATTERY_HEALTH_DEAD;
        }
        if (value.contains("over")) {
            return BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE;
        }
        if (value.contains("cold")) {
            return BatteryManager.BATTERY_HEALTH_COLD;
        }
        return null;
    }

    private static Float normalizeTemperature(long raw) {
        // Standard power-supply temperature is in tenths of a degree C.
        // Some drivers use millidegrees.
        float celsius = Math.abs(raw) > 2000 ? raw / 1000f : raw / 10f;
        if (celsius < -40f || celsius > 100f) {
            return null;
        }
        return celsius;
    }

    private static Integer normalizeVoltageMv(long raw) {
        float millivolts = raw > 100000 ? raw / 1000f : raw;
        if (millivolts < 2000f || millivolts > 6000f) {
            return null;
        }
        return Math.round(millivolts);
    }

    /**
     * charge_full is normally in uAh. A few drivers expose mAh instead, which
     * is easy to detect because a phone battery is far larger than 500 mAh.
     */
    private static Long normalizeFullCapacity(Long raw) {
        if (raw == null || raw <= 0) {
            return null;
        }
        float mah = raw / 1000f;
        if (mah < 500f && raw >= 500 && raw <= 20000) {
            mah = raw;
        }
        if (mah < 500f || mah > 20000f) {
            return null;
        }
        return (long) Math.round(mah);
    }

    private static Float chargeCounterToMahFloat(long raw, int percent) {
        if (raw < 0) {
            return null;
        }
        float asUah = raw / 1000f;
        if (percent > 0) {
            float uahEstimate = asUah / (percent / 100f);
            float mahEstimate = raw / (percent / 100f);
            boolean uahPlausible = isPlausibleCapacity(uahEstimate);
            boolean mahPlausible = isPlausibleCapacity(mahEstimate);
            if (!uahPlausible && mahPlausible) {
                return (float) raw;
            }
        }
        if (asUah <= 20000f) {
            return asUah;
        }
        if (raw <= 20000f) {
            return (float) raw;
        }
        return null;
    }

    private static boolean isPlausibleCapacity(float mah) {
        return mah >= 500f && mah <= 20000f;
    }

    private static boolean isCredibleCurrent(float currentMa) {
        return Math.abs(currentMa) >= 10f;
    }

    /**
     * Derives current from the charge counter when the vendor exposes only a
     * placeholder on the normal current properties. The counter updates in
     * coarse steps, so a least-squares slope over the last minute is much more
     * trustworthy than a two-point derivative over a few seconds.
     */
    private Float updateCounterCurrent(long nowMs, long chargeUah, int status) {
        if (status != counterStatus) {
            counterSamples.clear();
            counterStatus = status;
        }
        counterSamples.addLast(new CounterSample(nowMs, chargeUah));
        while (!counterSamples.isEmpty()
                && nowMs - counterSamples.peekFirst().timestampMs > COUNTER_MAX_AGE_MS) {
            counterSamples.removeFirst();
        }
        if (counterSamples.size() < 2) {
            return null;
        }
        CounterSample baseline = counterSamples.peekFirst();
        if (baseline == null) {
            return null;
        }
        long spanMs = nowMs - baseline.timestampMs;
        if (spanMs < COUNTER_MIN_SPAN_MS) {
            return null;
        }

        double sumX = 0.0;
        double sumY = 0.0;
        double sumXY = 0.0;
        double sumXX = 0.0;
        int count = 0;
        for (CounterSample sample : counterSamples) {
            double x = (sample.timestampMs - baseline.timestampMs) / 1000.0;
            double y = sample.chargeUah / 1000.0;
            sumX += x;
            sumY += y;
            sumXY += x * y;
            sumXX += x * x;
            count++;
        }
        double denominator = count * sumXX - sumX * sumX;
        if (Math.abs(denominator) < 1e-9) {
            return null;
        }
        double slopeMahPerSecond = (count * sumXY - sumX * sumY) / denominator;
        float currentMa = (float) (slopeMahPerSecond * 3600.0);
        if (!Float.isFinite(currentMa) || Math.abs(currentMa) > 8000f) {
            // A jump this large is a gauge recalibration, not real current.
            counterSamples.clear();
            return null;
        }
        return currentMa;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private SysfsBattery readSysfs() {
        SysfsBattery result = new SysfsBattery();
        String ueventText = readAllText(BATTERY_DIR + "/uevent");
        Map<String, String> uevent = parseUevent(ueventText);
        result.chargeFullUah = readNumber(uevent, "CHARGE_FULL",
                "charge_full", "fcc", "fg_charge_full", "full_charge_capacity");
        result.fullDesignUah = readNumber(uevent, "CHARGE_FULL_DESIGN",
                "charge_full_design", "fcc_design", "fg_charge_full_design",
                "full_charge_capacity_design");
        result.chargeCounterUah = readNumber(uevent, "CHARGE_COUNTER",
                "charge_counter", "charge_now");
        result.temperatureRaw = readNumber(uevent, "TEMP",
                "temp", "batt_temp", "battery_temp");
        result.voltageRaw = readNumber(uevent, "VOLTAGE_NOW",
                "voltage_now", "batt_voltage", "battery_voltage");
        result.currentRaw = readNumber(uevent, "CURRENT_NOW",
                "current_now", "batt_current", "battery_current");
        result.currentAverageRaw = readNumber(uevent, "CURRENT_AVG",
                "current_avg", "current_average", "average_current",
                "batt_current_avg", "battery_current_avg");
        result.cycleCount = readNumber(uevent, "CYCLE_COUNT",
                "cycle_count", "battery_cycle", "batt_cycle", "fg_cycle", "cycle");
        result.health = readString(uevent, "HEALTH", "health", "battery_health");
        result.technology = readString(uevent, "TECHNOLOGY", "technology");
        return result;
    }

    private static Map<String, String> parseUevent(String text) {
        Map<String, String> values = new HashMap<>();
        if (text == null) {
            return values;
        }
        for (String line : text.split("\\r?\\n")) {
            int equals = line.indexOf('=');
            if (equals > 0) {
                values.put(line.substring(0, equals).trim(), line.substring(equals + 1).trim());
            }
        }
        return values;
    }

    private static Long readNumber(Map<String, String> uevent, String ueventKey,
            String... files) {
        Long value = parseLong(uevent.get("POWER_SUPPLY_" + ueventKey));
        if (value != null) {
            return value;
        }
        for (String file : files) {
            value = parseLong(readText(BATTERY_DIR + "/" + file));
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static String readString(Map<String, String> uevent, String ueventKey,
            String... files) {
        String value = uevent.get("POWER_SUPPLY_" + ueventKey);
        if (value != null && !value.trim().isEmpty()) {
            return value.trim();
        }
        for (String file : files) {
            String text = readText(BATTERY_DIR + "/" + file);
            if (text != null && !text.trim().isEmpty()) {
                return text.trim();
            }
        }
        return null;
    }

    private static String readText(String path) {
        try (BufferedReader reader = new BufferedReader(new FileReader(path))) {
            return reader.readLine();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String readAllText(String path) {
        try (BufferedReader reader = new BufferedReader(new FileReader(path))) {
            StringBuilder text = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                if (text.length() > 0) {
                    text.append('\n');
                }
                text.append(line);
                if (text.length() > 16384) {
                    break;
                }
            }
            return text.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Long parseLong(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        try {
            return Long.parseLong(trimmed);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static final class SysfsBattery {
        Long chargeFullUah;
        Long fullDesignUah;
        Long chargeCounterUah;
        Long temperatureRaw;
        Long voltageRaw;
        Long currentRaw;
        Long cycleCount;
        Long currentAverageRaw;
        String health;
        String technology;
    }

    private static final class CounterSample {
        final long timestampMs;
        final long chargeUah;

        CounterSample(long timestampMs, long chargeUah) {
            this.timestampMs = timestampMs;
            this.chargeUah = chargeUah;
        }
    }
}
