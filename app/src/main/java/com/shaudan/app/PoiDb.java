package com.shaudan.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** 本地 POI 数据库：记录手动标记的小区/大厦/商家及经纬度。 */
public class PoiDb extends SQLiteOpenHelper {

    private static final String DB_NAME = "shaudan_poi.db";
    private static final int DB_VERSION = 4;
    private static volatile PoiDb instance;
    private final AtomicInteger dataVersion = new AtomicInteger(0);
    private volatile List<Poi> cachedPois;

    public static PoiDb get(Context context) {
        if (instance == null) {
            synchronized (PoiDb.class) {
                if (instance == null) {
                    instance = new PoiDb(context.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private PoiDb(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE pois (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "name TEXT NOT NULL UNIQUE," +
                "lat REAL NOT NULL," +
                "lng REAL NOT NULL," +
                "province TEXT," +
                "city TEXT," +
                "district TEXT," +
                "adcode TEXT," +
                "poi_type TEXT," +
                "no_elevator INTEGER NOT NULL DEFAULT 0," +
                "created_at INTEGER NOT NULL)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 3) {
            // 早期版本内置过单个商家标记，现改用高德 POI 搜索自动解析，移除硬编码数据。
            db.delete("pois", "name=?", new String[]{"切果NOW"});
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE pois ADD COLUMN no_elevator INTEGER NOT NULL DEFAULT 0");
        }
    }

    public int getVersion() {
        return dataVersion.get();
    }

    public synchronized long insertPoi(Poi poi) {
        ContentValues values = new ContentValues();
        values.put("name", poi.name);
        values.put("lat", poi.lat);
        values.put("lng", poi.lng);
        values.put("province", poi.province);
        values.put("city", poi.city);
        values.put("district", poi.district);
        values.put("adcode", poi.adcode);
        values.put("poi_type", poi.poiType);
        values.put("no_elevator", poi.noElevator ? 1 : 0);
        values.put("created_at", System.currentTimeMillis());
        long rowId = getWritableDatabase().insertWithOnConflict(
                "pois", null, values, SQLiteDatabase.CONFLICT_IGNORE);
        if (rowId != -1) {
            cachedPois = null;
            dataVersion.incrementAndGet();
        }
        return rowId;
    }

    public synchronized void deletePoi(long id) {
        int rows = getWritableDatabase().delete("pois", "id=?", new String[]{String.valueOf(id)});
        if (rows > 0) {
            cachedPois = null;
            dataVersion.incrementAndGet();
        }
    }

    /** 更新已标记地点的名称与无电梯属性；返回 true 表示更新成功。 */
    public synchronized boolean updatePoi(long id, String newName, boolean noElevator) {
        ContentValues values = new ContentValues();
        values.put("name", newName);
        values.put("no_elevator", noElevator ? 1 : 0);
        int rows = getWritableDatabase().updateWithOnConflict(
                "pois", values, "id=?", new String[]{String.valueOf(id)},
                SQLiteDatabase.CONFLICT_IGNORE);
        if (rows > 0) {
            cachedPois = null;
            dataVersion.incrementAndGet();
            return true;
        }
        return false;
    }

    /** 更新已标记地点的名称；返回 true 表示更新成功。 */
    public synchronized boolean updatePoiName(long id, String newName) {
        ContentValues values = new ContentValues();
        values.put("name", newName);
        int rows = getWritableDatabase().updateWithOnConflict(
                "pois", values, "id=?", new String[]{String.valueOf(id)},
                SQLiteDatabase.CONFLICT_IGNORE);
        if (rows > 0) {
            cachedPois = null;
            dataVersion.incrementAndGet();
            return true;
        }
        return false;
    }

    public synchronized List<Poi> allPois() {
        if (cachedPois != null) {
            return new ArrayList<>(cachedPois);
        }
        List<Poi> list = new ArrayList<>();
        Cursor cursor = getReadableDatabase().query(
                "pois", null, null, null, null, null, "created_at DESC");
        try {
            while (cursor.moveToNext()) {
                list.add(readPoi(cursor));
            }
        } finally {
            cursor.close();
        }
        cachedPois = Collections.unmodifiableList(list);
        return new ArrayList<>(list);
    }

    private Poi readPoi(Cursor cursor) {
        Poi poi = new Poi();
        poi.id = cursor.getLong(cursor.getColumnIndexOrThrow("id"));
        poi.name = cursor.getString(cursor.getColumnIndexOrThrow("name"));
        poi.lat = cursor.getDouble(cursor.getColumnIndexOrThrow("lat"));
        poi.lng = cursor.getDouble(cursor.getColumnIndexOrThrow("lng"));
        poi.province = cursor.getString(cursor.getColumnIndexOrThrow("province"));
        poi.city = cursor.getString(cursor.getColumnIndexOrThrow("city"));
        poi.district = cursor.getString(cursor.getColumnIndexOrThrow("district"));
        poi.adcode = cursor.getString(cursor.getColumnIndexOrThrow("adcode"));
        poi.poiType = cursor.getString(cursor.getColumnIndexOrThrow("poi_type"));
        int noElevatorIdx = cursor.getColumnIndex("no_elevator");
        poi.noElevator = noElevatorIdx >= 0 && cursor.getInt(noElevatorIdx) != 0;
        poi.createdAt = cursor.getLong(cursor.getColumnIndexOrThrow("created_at"));
        return poi;
    }
}
