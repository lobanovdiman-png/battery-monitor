package ru.dsh.battery;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.ParcelFileDescriptor;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuService;
import rikka.shizuku.Shizuku;

/**
 * Optional Shizuku-backed readings that are not available through the public
 * battery API. The shell is used only for read-only commands. The hardware
 * cycle counter is published by Samsung's battery-info service in logcat and
 * written to a sysfs node that normal apps - and even the shell - cannot read.
 */
final class ShizukuBatteryData {
    static final int REQUEST_CODE = 0x5348;

    private static final String KEY_CYCLES = "shizuku_cycles";
    private static final String KEY_ESTIMATED = "shizuku_estimated_mah";
    private static final String KEY_LEARNED = "shizuku_learned_mah";
    private static final String KEY_RATED = "shizuku_rated_mah";
    private static final String KEY_TYPICAL = "shizuku_typical_mah";
    private static final String KEY_FETCHED_AT = "shizuku_fetched_at";
    private static final String KEY_CAPACITY_FETCHED_AT = "shizuku_capacity_fetched_at";

    private static final long CAPACITY_CACHE_MS = 7L * 24L * 60L * 60L * 1000L;

    private static final Pattern CYCLE_STR = Pattern.compile("cycleStr:(\\d+)");
    private static final Pattern CYCLE_NODE = Pattern.compile("battery_cycle\\s*,?data:(\\d+)");
    private static final Pattern ESTIMATED = Pattern.compile(
            "Estimated battery capacity:\\s*(\\d+)\\s*mAh");
    private static final Pattern LEARNED = Pattern.compile(
            "Last learned battery capacity:\\s*(\\d+)\\s*mAh");
    private static final Pattern RATED_TYPICAL = Pattern.compile(
            "Capacity:\\s*(\\d+),\\s*Rated:\\s*(\\d+),\\s*Typical:\\s*(\\d+)");

    private static final int MAX_OUTPUT_BYTES = 256 * 1024;

    private ShizukuBatteryData() {
    }

    static final class Snapshot {
        Integer cycleCount;
        Integer estimatedMah;
        Integer learnedMah;
        Integer ratedMah;
        Integer typicalMah;
        long fetchedAtMs;
    }

    static boolean isServiceAvailable() {
        try {
            return Shizuku.pingBinder();
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean hasPermission() {
        if (!isServiceAvailable()) {
            return false;
        }
        try {
            return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static void requestPermission() {
        try {
            Shizuku.requestPermission(REQUEST_CODE);
        } catch (Throwable ignored) {
            // The UI reports that Shizuku is unavailable before calling this.
        }
    }

    static Snapshot cached(Context context) {
        SharedPreferences prefs = context.getApplicationContext()
                .getSharedPreferences(BatteryMonitorService.PREFS, Context.MODE_PRIVATE);
        Snapshot snapshot = new Snapshot();
        snapshot.cycleCount = readInt(prefs, KEY_CYCLES);
        snapshot.estimatedMah = readInt(prefs, KEY_ESTIMATED);
        snapshot.learnedMah = readInt(prefs, KEY_LEARNED);
        snapshot.ratedMah = readInt(prefs, KEY_RATED);
        snapshot.typicalMah = readInt(prefs, KEY_TYPICAL);
        snapshot.fetchedAtMs = prefs.getLong(KEY_FETCHED_AT, 0L);
        return snapshot;
    }

    static Snapshot fetch(Context context) {
        if (!isServiceAvailable()) {
            throw new IllegalStateException("Shizuku не запущен");
        }
        if (!hasPermission()) {
            throw new IllegalStateException("Нет разрешения Shizuku");
        }

        SharedPreferences prefs = context.getApplicationContext()
                .getSharedPreferences(BatteryMonitorService.PREFS, Context.MODE_PRIVATE);
        Snapshot previous = cached(context);
        boolean needCapacity = System.currentTimeMillis()
                - prefs.getLong(KEY_CAPACITY_FETCHED_AT, 0L) > CAPACITY_CACHE_MS
                || previous.ratedMah == null || previous.typicalMah == null
                || previous.learnedMah == null || previous.estimatedMah == null;
        String command = "echo @@CYCLE; "
                + "/system/bin/logcat -b all -d -v brief "
                + "-s '[SS][BattInfo]DischargeLevelData' '[SS]BattUtils'";
        if (needCapacity) {
            command += "; echo @@CAP; "
                    + "dumpsys batterystats | "
                    + "grep -E 'Estimated battery capacity|Last learned battery capacity|Capacity: [0-9]' "
                    + "| head -5";
        }
        String output = runShell(new String[]{"sh", "-c", command});
        Parsed parsed = parse(output);
        if (!parsed.hasAnyData()) {
            throw new IllegalStateException("Системный счётчик не найден в журнале");
        }

        Snapshot snapshot = cached(context);
        if (parsed.cycleCount != null) {
            snapshot.cycleCount = parsed.cycleCount;
        }
        if (parsed.estimatedMah != null) {
            snapshot.estimatedMah = parsed.estimatedMah;
        }
        if (parsed.learnedMah != null) {
            snapshot.learnedMah = parsed.learnedMah;
        }
        if (parsed.ratedMah != null) {
            snapshot.ratedMah = parsed.ratedMah;
        }
        if (parsed.typicalMah != null) {
            snapshot.typicalMah = parsed.typicalMah;
        }
        snapshot.fetchedAtMs = System.currentTimeMillis();
        save(context, snapshot);
        if (needCapacity && parsed.hasCapacity()) {
            prefs.edit().putLong(KEY_CAPACITY_FETCHED_AT, snapshot.fetchedAtMs).apply();
        }
        return snapshot;
    }

    private static String runShell(String[] command) {
        InputStream out = null;
        InputStream err = null;
        IRemoteProcess process = null;
        try {
            IShizukuService service = IShizukuService.Stub.asInterface(Shizuku.getBinder());
            if (service == null) {
                throw new IllegalStateException("Shizuku недоступен");
            }
            process = service.newProcess(command, null, null);
            if (process == null) {
                throw new IllegalStateException("Не удалось запустить команду");
            }
            out = new ParcelFileDescriptor.AutoCloseInputStream(process.getInputStream());
            err = new ParcelFileDescriptor.AutoCloseInputStream(process.getErrorStream());
            byte[] buffer = new byte[4096];
            ByteArrayOutputStream collected = new ByteArrayOutputStream();
            int total = 0;
            int read;
            while ((read = out.read(buffer)) > 0) {
                if (total < MAX_OUTPUT_BYTES) {
                    int keep = Math.min(read, MAX_OUTPUT_BYTES - total);
                    collected.write(buffer, 0, keep);
                    total += keep;
                }
                if (total >= MAX_OUTPUT_BYTES) {
                    break;
                }
            }
            process.waitFor();
            return new String(collected.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            if (t instanceof RuntimeException) {
                throw (RuntimeException) t;
            }
            throw new IllegalStateException("Ошибка чтения через Shizuku", t);
        } finally {
            closeQuietly(out);
            closeQuietly(err);
            if (process != null) {
                try {
                    process.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static Parsed parse(String output) {
        Parsed parsed = new Parsed();
        String[] lines = output.split("\\r?\\n");
        for (String line : lines) {
            Matcher cycle = CYCLE_STR.matcher(line);
            if (cycle.find()) {
                parsed.cycleCount = validCycle(cycle.group(1));
            }
            Matcher node = CYCLE_NODE.matcher(line);
            if (node.find()) {
                // Prefer the battery-info service's cycleStr line, which is
                // logged next to the sysfs write.
                if (parsed.cycleCount == null) {
                    parsed.cycleCount = validCycle(node.group(1));
                }
            }
            Matcher estimated = ESTIMATED.matcher(line);
            if (estimated.find()) {
                parsed.estimatedMah = validCapacity(estimated.group(1));
            }
            Matcher learned = LEARNED.matcher(line);
            if (learned.find()) {
                parsed.learnedMah = validCapacity(learned.group(1));
            }
            Matcher rated = RATED_TYPICAL.matcher(line);
            if (rated.find()) {
                parsed.ratedMah = validCapacity(rated.group(2));
                parsed.typicalMah = validCapacity(rated.group(3));
            }
        }
        return parsed;
    }

    private static Integer validCycle(String raw) {
        try {
            int value = Integer.parseInt(raw);
            return value >= 0 && value <= 1_000_000 ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer validCapacity(String raw) {
        try {
            int value = Integer.parseInt(raw);
            return value >= 100 && value <= 30_000 ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer readInt(SharedPreferences prefs, String key) {
        int value = prefs.getInt(key, -1);
        return value >= 0 ? value : null;
    }

    private static void save(Context context, Snapshot snapshot) {
        SharedPreferences.Editor editor = context.getApplicationContext()
                .getSharedPreferences(BatteryMonitorService.PREFS, Context.MODE_PRIVATE)
                .edit();
        if (snapshot.cycleCount != null) {
            editor.putInt(KEY_CYCLES, snapshot.cycleCount);
        }
        if (snapshot.estimatedMah != null) {
            editor.putInt(KEY_ESTIMATED, snapshot.estimatedMah);
        }
        if (snapshot.learnedMah != null) {
            editor.putInt(KEY_LEARNED, snapshot.learnedMah);
        }
        if (snapshot.ratedMah != null) {
            editor.putInt(KEY_RATED, snapshot.ratedMah);
        }
        if (snapshot.typicalMah != null) {
            editor.putInt(KEY_TYPICAL, snapshot.typicalMah);
        }
        editor.putLong(KEY_FETCHED_AT, snapshot.fetchedAtMs);
        editor.apply();
    }

    private static void closeQuietly(InputStream stream) {
        if (stream == null) {
            return;
        }
        try {
            stream.close();
        } catch (Throwable ignored) {
        }
    }

    private static final class Parsed {
        Integer cycleCount;
        Integer estimatedMah;
        Integer learnedMah;
        Integer ratedMah;
        Integer typicalMah;

        boolean hasAnyData() {
            return cycleCount != null || estimatedMah != null || learnedMah != null
                    || ratedMah != null || typicalMah != null;
        }

        boolean hasCapacity() {
            return estimatedMah != null || learnedMah != null
                    || ratedMah != null || typicalMah != null;
        }
    }
}
