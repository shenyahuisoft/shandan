package com.shaudan.app;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.amap.api.location.AMapLocation;
import com.amap.api.location.AMapLocationClient;
import com.amap.api.location.AMapLocationClientOption;
import com.amap.api.maps.MapsInitializer;

/**
 * 骑手当前位置（高德 GCJ-02 坐标，与标记点/订单地址坐标同一坐标系）。
 * 仅在开启“使用当前位置”顺路模式时启动定位；定位结果过期后视为不可用。
 */
final class RiderLocation {

    private static final String TAG = "ShaudanLoc";
    /** 定位间隔：兼顾实时性与耗电。 */
    private static final long INTERVAL_MS = 15_000L;
    /** 定位结果最大有效期，超过则认为位置已不可信。 */
    private static final long MAX_AGE_MS = 120_000L;

    private static volatile RiderLocation instance;

    static RiderLocation get(Context context) {
        if (instance == null) {
            synchronized (RiderLocation.class) {
                if (instance == null) {
                    instance = new RiderLocation(context.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private final Context appContext;
    private final Handler main = new Handler(Looper.getMainLooper());
    private AMapLocationClient client;
    private volatile RouteMatcher.GeoPoint lastPoint;
    private volatile String lastAddress;
    private volatile long lastFixAt;

    private RiderLocation(Context appContext) {
        this.appContext = appContext;
    }

    static boolean hasPermission(Context context) {
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED
                || context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    /** 确保定位已启动（可重复调用，可在任意线程调用）。 */
    void ensureStarted() {
        if (!hasPermission(appContext)) return;
        main.post(() -> {
            if (client != null) return;
            try {
                MapsInitializer.updatePrivacyShow(appContext, true, true);
                MapsInitializer.updatePrivacyAgree(appContext, true);
                client = new AMapLocationClient(appContext);
                AMapLocationClientOption option = new AMapLocationClientOption();
                option.setLocationMode(AMapLocationClientOption.AMapLocationMode.Hight_Accuracy);
                option.setInterval(INTERVAL_MS);
                client.setLocationOption(option);
                client.setLocationListener(this::onLocation);
                client.startLocation();
                Log.d(TAG, "骑手定位已启动");
            } catch (Exception e) {
                Log.d(TAG, "骑手定位启动失败: " + e);
                client = null;
            }
        });
    }

    void stop() {
        main.post(() -> {
            if (client == null) return;
            try {
                client.stopLocation();
                client.onDestroy();
            } catch (Exception ignored) {
            }
            client = null;
            Log.d(TAG, "骑手定位已停止");
        });
    }

    private void onLocation(AMapLocation location) {
        if (location == null || location.getErrorCode() != 0) {
            if (location != null) {
                Log.d(TAG, "定位失败: " + location.getErrorCode() + " " + location.getErrorInfo());
            }
            return;
        }
        lastPoint = new RouteMatcher.GeoPoint(location.getLatitude(), location.getLongitude());
        String addr = location.getAddress();
        if (addr == null || addr.trim().isEmpty()) {
            addr = location.getPoiName();
        }
        lastAddress = addr;
        lastFixAt = System.currentTimeMillis();
    }

    /** 最近一次有效定位；没有或已过期返回 null。 */
    RouteMatcher.GeoPoint latest() {
        RouteMatcher.GeoPoint point = lastPoint;
        if (point == null) return null;
        if (System.currentTimeMillis() - lastFixAt > MAX_AGE_MS) return null;
        return point;
    }

    /** 最近一次有效定位的地址描述；没有或已过期返回 null。 */
    String latestAddress() {
        if (lastPoint == null || System.currentTimeMillis() - lastFixAt > MAX_AGE_MS) return null;
        return lastAddress;
    }
}
