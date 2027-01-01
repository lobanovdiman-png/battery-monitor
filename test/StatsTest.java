package ru.dsh.battery;

import java.util.ArrayList;
import java.util.List;

/**
 * Host-side arithmetic test for BatteryStats. Run after compiling the two pure
 * Java classes:
 *
 * javac -d /tmp/stats-test src/ru/dsh/battery/BatteryReading.java \
 *       src/ru/dsh/battery/BatteryStats.java test/StatsTest.java
 * java -cp /tmp/stats-test ru.dsh.battery.StatsTest
 */
public final class StatsTest {
    private static final long MINUTE = 60_000L;

    public static void main(String[] args) {
        List<BatteryReading> samples = new ArrayList<>();
        long t = 0L;
        // Charge from 50 % to 100 %: 2000 mAh in 50 minutes.
        for (int i = 0; i <= 10; i++) {
            samples.add(new BatteryReading(
                    t + i * 5 * MINUTE,
                    50 + i * 5,
                    30.0f,
                    3900,
                    2000f,
                    2_000_000L + i * 200_000L,
                    BatteryReading.STATUS_CHARGING,
                    2));
        }
        BatteryReading full = samples.get(10);
        // The logger writes a sample at the charging-state transition, so the
        // first discharge interval starts from a full, discharging reading.
        samples.add(new BatteryReading(
                samples.get(10).timestampMs,
                100,
                30.0f,
                3900,
                -20f,
                4_000_000L,
                BatteryReading.STATUS_DISCHARGING,
                0));
        // Discharge from 100 % to 0 %: 4000 mAh in 100 minutes.
        t = samples.get(samples.size() - 1).timestampMs;
        for (int i = 1; i <= 10; i++) {
            samples.add(new BatteryReading(
                    t + i * 10 * MINUTE,
                    100 - i * 10,
                    30.0f,
                    3800,
                    -2000f,
                    4_000_000L - i * 400_000L,
                    BatteryReading.STATUS_DISCHARGING,
                    0));
        }

        long since = samples.get(0).timestampMs;
        long now = samples.get(samples.size() - 1).timestampMs;
        BatteryStats stats = BatteryStats.compute(samples, full, since, now);
        check("charged mAh", stats.chargedUah / 1000f, 2000f, 0.5f);
        check("discharged mAh", stats.dischargedUah / 1000f, 4000f, 0.5f);
        check("capacity", stats.capacityMah == null ? -1f : stats.capacityMah, 4000f, 0f);
        check("cycles", stats.cyclesEquivalent == null ? -1f : stats.cyclesEquivalent,
                1.0f, 0.001f);
        check("charge sessions", stats.chargeSessionCount, 1f, 0f);
        check("charged Wh", stats.chargedWh, 7.7f, 0.3f);
        check("discharged Wh", stats.dischargedWh, 15.2f, 0.3f);
        check("samples", stats.sampleCount, 22f, 0f);
        check("session charge mAh",
                stats.sessions.isEmpty() ? -1f
                        : stats.sessions.get(0).chargedUah / 1000f, 2000f, 0.5f);
        if (stats.chartPoints.isEmpty()) {
            throw new AssertionError("chart points are empty");
        }

        BatteryStats empty = BatteryStats.compute(new ArrayList<BatteryReading>(),
                null, 1000L, 2000L);
        if (empty.sampleCount != 0 || empty.cyclesEquivalent != null) {
            throw new AssertionError("empty stats are wrong");
        }
        System.out.println("OK cycles=" + stats.cyclesEquivalent
                + " charged=" + stats.chargedUah + " discharged=" + stats.dischargedUah
                + " sessions=" + stats.chargeSessionCount);
    }

    private static void check(String name, float actual, float expected, float epsilon) {
        if (Math.abs(actual - expected) > epsilon) {
            throw new AssertionError(name + ": expected " + expected + ", got " + actual);
        }
    }
}
