package ru.dsh.battery;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

/**
 * Local, append-only battery history. One sample per 30 seconds while the app
 * is open or the background monitor is running, plus every charging-state
 * transition so that charge sessions are not missed.
 */
final class BatteryHistory {
    static final long LOG_INTERVAL_MS = 30_000L;
    private static final long RETENTION_MS = 35L * 24L * 60L * 60L * 1000L;
    private static final long PRUNE_INTERVAL_MS = 6L * 60L * 60L * 1000L;
    private static final String DB_NAME = "battery_history.db";
    private static final int DB_VERSION = 1;

    private static volatile BatteryHistory instance;

    private final DbHelper helper;
    private boolean loaded;
    private long lastTimestampMs;
    private int lastStatus = Integer.MIN_VALUE;
    private int lastPlugged = -1;
    private long lastPruneAtMs;

    private BatteryHistory(Context context) {
        helper = new DbHelper(context.getApplicationContext());
    }

    static BatteryHistory get(Context context) {
        if (instance == null) {
            synchronized (BatteryHistory.class) {
                if (instance == null) {
                    instance = new BatteryHistory(context);
                }
            }
        }
        return instance;
    }

    synchronized void record(BatteryInfo info) {
        if (info == null) {
            return;
        }
        try {
            ensureLoaded();
            long now = info.updatedAtMs > 0 ? info.updatedAtMs : System.currentTimeMillis();
            boolean transition = info.status != lastStatus || info.plugged != lastPlugged;
            if (!transition && lastTimestampMs > 0
                    && now - lastTimestampMs < LOG_INTERVAL_MS) {
                return;
            }

            ContentValues values = new ContentValues();
            values.put("ts", now);
            values.put("level", info.percent);
            if (info.temperatureC == null) {
                values.putNull("temp_c");
            } else {
                values.put("temp_c", info.temperatureC);
            }
            if (info.voltageMv == null) {
                values.putNull("voltage_mv");
            } else {
                values.put("voltage_mv", info.voltageMv);
            }
            if (info.currentMa == null) {
                values.putNull("current_ma");
            } else {
                values.put("current_ma", info.currentMa);
            }
            values.put("charge_uah", info.chargeCounterUah);
            values.put("status", info.status);
            values.put("plugged", info.plugged);

            SQLiteDatabase db = helper.getWritableDatabase();
            db.insertOrThrow("samples", null, values);
            lastTimestampMs = now;
            lastStatus = info.status;
            lastPlugged = info.plugged;
            pruneIfNeeded(db, now);
        } catch (Throwable ignored) {
            // History must never take the monitor or the UI down.
        }
    }

    synchronized List<BatteryReading> loadSamplesSince(long sinceMs) {
        List<BatteryReading> result = new ArrayList<>();
        try (Cursor cursor = helper.getReadableDatabase().query(
                "samples",
                new String[]{"ts", "level", "temp_c", "voltage_mv", "current_ma",
                        "charge_uah", "status", "plugged"},
                "ts >= ?", new String[]{String.valueOf(sinceMs)},
                null, null, "ts ASC")) {
            while (cursor.moveToNext()) {
                result.add(readRow(cursor));
            }
        } catch (Throwable ignored) {
            // Return whatever was read before the failure.
        }
        return result;
    }

    synchronized BatteryReading loadLatestFullCharge() {
        try (Cursor cursor = helper.getReadableDatabase().query(
                "samples",
                new String[]{"ts", "level", "temp_c", "voltage_mv", "current_ma",
                        "charge_uah", "status", "plugged"},
                "level >= 100 AND charge_uah > 0", null,
                null, null, "ts DESC", "1")) {
            if (cursor.moveToFirst()) {
                return readRow(cursor);
            }
        } catch (Throwable ignored) {
            // No measured full-charge point is available.
        }
        return null;
    }

    private static BatteryReading readRow(Cursor cursor) {
        Float temperature = cursor.isNull(2) ? null : cursor.getFloat(2);
        Integer voltage = cursor.isNull(3) ? null : cursor.getInt(3);
        Float current = cursor.isNull(4) ? null : cursor.getFloat(4);
        return new BatteryReading(
                cursor.getLong(0),
                cursor.getInt(1),
                temperature,
                voltage,
                current,
                cursor.getLong(5),
                cursor.getInt(6),
                cursor.getInt(7));
    }

    private void ensureLoaded() {
        if (loaded) {
            return;
        }
        loaded = true;
        try (Cursor cursor = helper.getReadableDatabase().query(
                "samples", new String[]{"ts", "status", "plugged"},
                null, null, null, null, "ts DESC", "1")) {
            if (cursor.moveToFirst()) {
                lastTimestampMs = cursor.getLong(0);
                lastStatus = cursor.getInt(1);
                lastPlugged = cursor.getInt(2);
            }
        } catch (Throwable ignored) {
            // Start with an empty throttle if the database is unavailable.
        }
    }

    private void pruneIfNeeded(SQLiteDatabase db, long now) {
        if (lastPruneAtMs > 0 && now - lastPruneAtMs < PRUNE_INTERVAL_MS) {
            return;
        }
        lastPruneAtMs = now;
        db.delete("samples", "ts < ?",
                new String[]{String.valueOf(now - RETENTION_MS)});
    }

    private static final class DbHelper extends SQLiteOpenHelper {
        DbHelper(Context context) {
            super(context, DB_NAME, null, DB_VERSION);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE samples ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                    + "ts INTEGER NOT NULL, "
                    + "level INTEGER NOT NULL, "
                    + "temp_c REAL, "
                    + "voltage_mv INTEGER, "
                    + "current_ma REAL, "
                    + "charge_uah INTEGER NOT NULL, "
                    + "status INTEGER NOT NULL, "
                    + "plugged INTEGER NOT NULL)");
            db.execSQL("CREATE INDEX idx_samples_ts ON samples(ts)");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            // The first public schema is version 1. If the layout changes,
            // replace onCreate/onUpgrade with a real migration then.
            if (oldVersion < newVersion) {
                db.execSQL("DROP TABLE IF EXISTS samples");
                onCreate(db);
            }
        }
    }
}
