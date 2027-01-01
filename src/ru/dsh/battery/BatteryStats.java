package ru.dsh.battery;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure analysis of recorded battery readings: drain/charge throughput,
 * charging sessions, temperature/voltage range, and cycle equivalents. It
 * never invents a hardware cycle count: cycles are derived from measured
 * charge-counter throughput.
 */
final class BatteryStats {
    static final long MAX_GAP_MS = 15L * 60L * 1000L;
    private static final int MIN_CAPACITY_MAH = 500;
    private static final int MAX_CAPACITY_MAH = 20000;
    private static final long MIN_SESSION_MS = 30_000L;
    private static final long MIN_SESSION_CHARGE_UAH = 5_000L;

    final long sinceMs;
    final long nowMs;
    final int sampleCount;
    final long firstTs;
    final long lastTs;
    final float coverage;
    final long chargedUah;
    final long dischargedUah;
    final float chargedWh;
    final float dischargedWh;
    final Float cyclesEquivalent;
    final Integer capacityMah;
    final boolean capacityMeasured;
    final long capacityMeasuredAtMs;
    final Float minTempC;
    final Float maxTempC;
    final Float avgTempC;
    final Integer minVoltageMv;
    final Integer maxVoltageMv;
    final Integer avgVoltageMv;
    final int firstLevel;
    final int lastLevel;
    final int chargeSessionCount;
    final List<ChargeSession> sessions;
    final List<ChartPoint> chartPoints;
    final long chartBucketMs;
    final long chartGapMs;

    private BatteryStats(long sinceMs, long nowMs, int sampleCount, long firstTs,
            long lastTs, float coverage, long chargedUah, long dischargedUah,
            float chargedWh, float dischargedWh, Float cyclesEquivalent,
            Integer capacityMah, boolean capacityMeasured, long capacityMeasuredAtMs,
            Float minTempC, Float maxTempC, Float avgTempC, Integer minVoltageMv,
            Integer maxVoltageMv, Integer avgVoltageMv, int firstLevel, int lastLevel,
            int chargeSessionCount, List<ChargeSession> sessions,
            List<ChartPoint> chartPoints, long chartBucketMs, long chartGapMs) {
        this.sinceMs = sinceMs;
        this.nowMs = nowMs;
        this.sampleCount = sampleCount;
        this.firstTs = firstTs;
        this.lastTs = lastTs;
        this.coverage = coverage;
        this.chargedUah = chargedUah;
        this.dischargedUah = dischargedUah;
        this.chargedWh = chargedWh;
        this.dischargedWh = dischargedWh;
        this.cyclesEquivalent = cyclesEquivalent;
        this.capacityMah = capacityMah;
        this.capacityMeasured = capacityMeasured;
        this.capacityMeasuredAtMs = capacityMeasuredAtMs;
        this.minTempC = minTempC;
        this.maxTempC = maxTempC;
        this.avgTempC = avgTempC;
        this.minVoltageMv = minVoltageMv;
        this.maxVoltageMv = maxVoltageMv;
        this.avgVoltageMv = avgVoltageMv;
        this.firstLevel = firstLevel;
        this.lastLevel = lastLevel;
        this.chargeSessionCount = chargeSessionCount;
        this.sessions = sessions;
        this.chartPoints = chartPoints;
        this.chartBucketMs = chartBucketMs;
        this.chartGapMs = chartGapMs;
    }

    static BatteryStats compute(List<BatteryReading> input, BatteryReading latestFullCharge,
            long sinceMs, long nowMs) {
        List<BatteryReading> samples = input == null
                ? Collections.<BatteryReading>emptyList() : input;
        int count = samples.size();
        if (count == 0) {
            return new BatteryStats(sinceMs, nowMs, 0, 0L, 0L, 0f, 0L, 0L,
                    0f, 0f, null, null, false, 0L, null, null, null,
                    null, null, null, -1, -1, 0, Collections.<ChargeSession>emptyList(),
                    Collections.<ChartPoint>emptyList(), 30_000L, MAX_GAP_MS);
        }

        long firstTs = samples.get(0).timestampMs;
        long lastTs = samples.get(count - 1).timestampMs;
        int firstLevel = samples.get(0).level;
        int lastLevel = samples.get(count - 1).level;

        long observedMs = 0L;
        long chargedUah = 0L;
        long dischargedUah = 0L;
        double chargedWh = 0.0;
        double dischargedWh = 0.0;
        boolean hasDischargeData = false;

        for (int i = 1; i < count; i++) {
            BatteryReading previous = samples.get(i - 1);
            BatteryReading current = samples.get(i);
            long dt = current.timestampMs - previous.timestampMs;
            if (dt <= 0L) {
                continue;
            }
            if (dt <= MAX_GAP_MS) {
                observedMs += dt;
            }
            if (dt > MAX_GAP_MS || !previous.hasChargeCounter()
                    || !current.hasChargeCounter()) {
                continue;
            }
            long deltaUah = current.chargeUah - previous.chargeUah;
            boolean bothCharging = previous.status == BatteryReading.STATUS_CHARGING
                    && current.status == BatteryReading.STATUS_CHARGING;
            boolean bothDischarging = previous.status == BatteryReading.STATUS_DISCHARGING
                    && current.status == BatteryReading.STATUS_DISCHARGING;
            float averageVoltage = averageVoltage(previous, current);

            if (bothCharging && deltaUah > 0L) {
                chargedUah += deltaUah;
                if (!Float.isNaN(averageVoltage)) {
                    chargedWh += deltaUah / 1000.0 * averageVoltage / 1000.0;
                }
            } else if (bothDischarging && deltaUah < 0L) {
                long amount = -deltaUah;
                dischargedUah += amount;
                hasDischargeData = true;
                if (!Float.isNaN(averageVoltage)) {
                    dischargedWh += amount / 1000.0 * averageVoltage / 1000.0;
                }
            }
        }

        float coverage = (float) Math.max(0.0, Math.min(1.0,
                observedMs / (double) Math.max(1L, nowMs - sinceMs)));

        float minTemp = Float.MAX_VALUE;
        float maxTemp = -Float.MAX_VALUE;
        double sumTemp = 0.0;
        int tempCount = 0;
        int minVoltage = Integer.MAX_VALUE;
        int maxVoltage = Integer.MIN_VALUE;
        double sumVoltage = 0.0;
        int voltageCount = 0;
        for (BatteryReading sample : samples) {
            if (sample.temperatureC != null) {
                minTemp = Math.min(minTemp, sample.temperatureC);
                maxTemp = Math.max(maxTemp, sample.temperatureC);
                sumTemp += sample.temperatureC;
                tempCount++;
            }
            if (sample.voltageMv != null) {
                minVoltage = Math.min(minVoltage, sample.voltageMv);
                maxVoltage = Math.max(maxVoltage, sample.voltageMv);
                sumVoltage += sample.voltageMv;
                voltageCount++;
            }
        }
        Float minTempResult = tempCount > 0 ? minTemp : null;
        Float maxTempResult = tempCount > 0 ? maxTemp : null;
        Float avgTempResult = tempCount > 0 ? (float) (sumTemp / tempCount) : null;
        Integer minVoltageResult = voltageCount > 0 ? minVoltage : null;
        Integer maxVoltageResult = voltageCount > 0 ? maxVoltage : null;
        Integer avgVoltageResult = voltageCount > 0
                ? Math.round((float) (sumVoltage / voltageCount)) : null;

        int capacityMah = 0;
        boolean capacityMeasured = false;
        long capacityMeasuredAtMs = 0L;
        if (latestFullCharge != null && latestFullCharge.hasChargeCounter()) {
            int value = Math.round(latestFullCharge.chargeUah / 1000f);
            if (isPlausibleCapacity(value)) {
                capacityMah = value;
                capacityMeasured = true;
                capacityMeasuredAtMs = latestFullCharge.timestampMs;
            }
        }
        if (capacityMah == 0) {
            BatteryReading last = samples.get(count - 1);
            if (last.level > 0 && last.hasChargeCounter()) {
                float estimate = last.chargeUah / 1000f / (last.level / 100f);
                int value = Math.round(estimate / 10f) * 10;
                if (isPlausibleCapacity(value)) {
                    capacityMah = value;
                }
            }
        }

        Float cyclesEquivalent = null;
        if (capacityMah > 0 && hasDischargeData) {
            cyclesEquivalent = dischargedUah / (capacityMah * 1000f);
        }

        List<ChargeSession> sessions = buildSessions(samples);
        List<ChartPoint> chartPoints = new ArrayList<>();
        long duration = Math.max(1L, nowMs - sinceMs);
        long bucketMs = Math.max(30_000L, (long) Math.ceil(duration / 360.0));
        long chartGapMs = Math.max(MAX_GAP_MS, bucketMs * 2L + 60_000L);
        buildChart(samples, sinceMs, bucketMs, chartPoints);

        return new BatteryStats(
                sinceMs, nowMs, count, firstTs, lastTs, coverage,
                chargedUah, dischargedUah, (float) chargedWh, (float) dischargedWh,
                cyclesEquivalent, capacityMah > 0 ? capacityMah : null,
                capacityMeasured, capacityMeasuredAtMs,
                minTempResult, maxTempResult, avgTempResult,
                minVoltageResult, maxVoltageResult, avgVoltageResult,
                firstLevel, lastLevel, sessions.size(), sessions,
                chartPoints, bucketMs, chartGapMs);
    }

    private static float averageVoltage(BatteryReading first, BatteryReading second) {
        if (first.voltageMv == null || second.voltageMv == null) {
            return Float.NaN;
        }
        return (first.voltageMv + second.voltageMv) / 2000f;
    }

    private static boolean isPlausibleCapacity(int mah) {
        return mah >= MIN_CAPACITY_MAH && mah <= MAX_CAPACITY_MAH;
    }

    private static List<ChargeSession> buildSessions(List<BatteryReading> samples) {
        List<ChargeSession> sessions = new ArrayList<>();
        boolean active = false;
        long startTs = 0L;
        int startLevel = -1;
        long startCharge = -1L;
        long endTs = 0L;
        int endLevel = -1;
        long endCharge = -1L;

        for (BatteryReading sample : samples) {
            if (sample.status == BatteryReading.STATUS_CHARGING) {
                if (!active) {
                    active = true;
                    startTs = sample.timestampMs;
                    startLevel = sample.level;
                    startCharge = sample.chargeUah;
                    endCharge = sample.chargeUah;
                }
                endTs = sample.timestampMs;
                endLevel = sample.level;
                if (sample.hasChargeCounter()) {
                    endCharge = sample.chargeUah;
                }
            } else if (active) {
                endTs = sample.timestampMs;
                endLevel = sample.level;
                if (sample.hasChargeCounter()) {
                    endCharge = sample.chargeUah;
                }
                finishSession(sessions, startTs, startLevel, startCharge,
                        endTs, endLevel, endCharge, false);
                active = false;
            }
        }
        if (active) {
            finishSession(sessions, startTs, startLevel, startCharge,
                    endTs, endLevel, endCharge, true);
        }
        return sessions;
    }

    private static void finishSession(List<ChargeSession> sessions, long startTs,
            int startLevel, long startCharge, long endTs, int endLevel,
            long endCharge, boolean ongoing) {
        long durationMs = endTs - startTs;
        long chargedUah = 0L;
        if (startCharge >= 0L && endCharge >= 0L) {
            chargedUah = Math.max(0L, endCharge - startCharge);
        }
        boolean meaningful = durationMs >= MIN_SESSION_MS
                && (chargedUah >= MIN_SESSION_CHARGE_UAH
                || (startLevel >= 0 && endLevel > startLevel));
        if (!meaningful) {
            return;
        }
        sessions.add(new ChargeSession(startTs, endTs, startLevel, endLevel,
                chargedUah, ongoing));
    }

    private static void buildChart(List<BatteryReading> samples, long sinceMs,
            long bucketMs, List<ChartPoint> out) {
        long currentBucket = Long.MIN_VALUE;
        long sumTs = 0L;
        double sumLevel = 0.0;
        int levelCount = 0;
        double sumTemp = 0.0;
        int tempCount = 0;
        int allCount = 0;

        for (BatteryReading sample : samples) {
            long bucket = (sample.timestampMs - sinceMs) / bucketMs;
            if (bucket != currentBucket) {
                if (allCount > 0) {
                    out.add(new ChartPoint(
                            sumTs / allCount,
                            levelCount > 0 ? (float) (sumLevel / levelCount) : null,
                            tempCount > 0 ? (float) (sumTemp / tempCount) : null));
                }
                currentBucket = bucket;
                sumTs = 0L;
                sumLevel = 0.0;
                levelCount = 0;
                sumTemp = 0.0;
                tempCount = 0;
                allCount = 0;
            }
            sumTs += sample.timestampMs;
            allCount++;
            if (sample.level >= 0) {
                sumLevel += sample.level;
                levelCount++;
            }
            if (sample.temperatureC != null) {
                sumTemp += sample.temperatureC;
                tempCount++;
            }
        }
        if (allCount > 0) {
            out.add(new ChartPoint(
                    sumTs / allCount,
                    levelCount > 0 ? (float) (sumLevel / levelCount) : null,
                    tempCount > 0 ? (float) (sumTemp / tempCount) : null));
        }
    }

    static final class ChartPoint {
        final long timestampMs;
        final Float level;
        final Float temperatureC;

        ChartPoint(long timestampMs, Float level, Float temperatureC) {
            this.timestampMs = timestampMs;
            this.level = level;
            this.temperatureC = temperatureC;
        }
    }

    static final class ChargeSession {
        final long startTs;
        final long endTs;
        final int startLevel;
        final int endLevel;
        final long chargedUah;
        final boolean ongoing;

        ChargeSession(long startTs, long endTs, int startLevel, int endLevel,
                long chargedUah, boolean ongoing) {
            this.startTs = startTs;
            this.endTs = endTs;
            this.startLevel = startLevel;
            this.endLevel = endLevel;
            this.chargedUah = chargedUah;
            this.ongoing = ongoing;
        }
    }
}
