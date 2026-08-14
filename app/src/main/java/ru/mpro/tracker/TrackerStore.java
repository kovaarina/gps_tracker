package ru.mpro.tracker;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

public final class TrackerStore extends SQLiteOpenHelper {
    private static final String DB_NAME = "tracker.db";
    private static final int DB_VERSION = 1;

    public TrackerStore(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE points (id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL, rssi INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX points_ts ON points(ts DESC)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) { }

    public synchronized void add(long timestamp, double lat, double lon, int rssi) {
        ContentValues values = new ContentValues();
        values.put("ts", timestamp);
        values.put("lat", lat);
        values.put("lon", lon);
        values.put("rssi", rssi);
        getWritableDatabase().insert("points", null, values);
        // Retain the newest 2000 observations to keep storage bounded.
        getWritableDatabase().execSQL("DELETE FROM points WHERE id NOT IN (SELECT id FROM points ORDER BY ts DESC LIMIT 2000)");
    }

    public synchronized TrackerPoint latest() {
        List<TrackerPoint> points = list(1);
        return points.isEmpty() ? null : points.get(0);
    }

    public synchronized List<TrackerPoint> list(int limit) {
        List<TrackerPoint> result = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("points",
                new String[]{"id", "ts", "lat", "lon", "rssi"}, null, null,
                null, null, "ts DESC", Integer.toString(limit))) {
            while (c.moveToNext()) {
                result.add(new TrackerPoint(c.getLong(0), c.getLong(1), c.getDouble(2), c.getDouble(3), c.getInt(4)));
            }
        }
        return result;
    }

    public synchronized void clear() {
        getWritableDatabase().delete("points", null, null);
    }
}
