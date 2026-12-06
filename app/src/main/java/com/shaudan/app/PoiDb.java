package com.shaudan.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

/** 本地 POI 数据库：记录手动标记的小区/大厦/商家及经纬度。 */
public class PoiDb extends SQLiteOpenHelper {

    private static final String DB_NAME = "shaudan_poi.db";
    private static final int DB_VERSION = 1;
    private static volatile PoiDb instance;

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
                "created_at INTEGER NOT NULL)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
    }

    public long insertPoi(Poi poi) {
        ContentValues values = new ContentValues();
        values.put("name", poi.name);
        values.put("lat", poi.lat);
        values.put("lng", poi.lng);
        values.put("province", poi.province);
        values.put("city", poi.city);
        values.put("district", poi.district);
        values.put("adcode", poi.adcode);
        values.put("poi_type", poi.poiType);
        values.put("created_at", System.currentTimeMillis());
        return getWritableDatabase().insertWithOnConflict(
                "pois", null, values, SQLiteDatabase.CONFLICT_IGNORE);
    }

    public void deletePoi(long id) {
        getWritableDatabase().delete("pois", "id=?", new String[]{String.valueOf(id)});
    }

    public List<Poi> allPois() {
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
        return list;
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
        poi.createdAt = cursor.getLong(cursor.getColumnIndexOrThrow("created_at"));
        return poi;
    }
}
