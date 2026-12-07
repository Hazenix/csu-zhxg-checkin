package cn.csu.zhixue.checkin;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Looper;
import android.os.SystemClock;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Reads a real device fix, then converts WGS84 to the GCJ02 coordinates used by the H5 page. */
final class LocationSource {
    private LocationSource() {}

    static double[] currentGcj02(Context context) throws Exception {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) throw new SecurityException("缺少精确位置权限");
        if (Build.VERSION.SDK_INT >= 29 && context.checkSelfPermission(
                Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("缺少始终允许位置权限");
        }
        LocationManager manager = context.getSystemService(LocationManager.class);
        if (manager == null) throw new IllegalStateException("定位服务不可用");
        AtomicReference<Location> best = new AtomicReference<>();
        CountDownLatch found = new CountDownLatch(1);
        LocationListener listener = new LocationListener() {
            @Override public void onLocationChanged(Location location) {
                Location prior = best.get();
                if (prior == null || location.getAccuracy() < prior.getAccuracy()) best.set(location);
                if (location.hasAccuracy() && location.getAccuracy() <= 200) found.countDown();
            }

            @Override public void onStatusChanged(String provider, int status,
                    android.os.Bundle extras) {}

            @Override public void onProviderEnabled(String provider) {}

            @Override public void onProviderDisabled(String provider) {}
        };
        boolean requested = false;
        for (String provider : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
            if (!manager.isProviderEnabled(provider)) continue;
            try {
                Location cached = manager.getLastKnownLocation(provider);
                if (cached != null && fresh(cached)) listener.onLocationChanged(cached);
                manager.requestLocationUpdates(provider, 0, 0, listener, Looper.getMainLooper());
                requested = true;
            } catch (IllegalArgumentException ignored) {
                // Some devices advertise a provider but do not implement it.
            }
        }
        try {
            if (!requested) throw new IllegalStateException("请开启手机定位服务");
            if (found.getCount() > 0) found.await(10, TimeUnit.SECONDS);
        } finally {
            manager.removeUpdates(listener);
        }
        Location location = best.get();
        if (location == null || !fresh(location)) throw new IllegalStateException("10 秒内没有获得当前真实位置");
        return wgs84ToGcj02(location.getLongitude(), location.getLatitude());
    }

    private static boolean fresh(Location location) {
        long ageMs = SystemClock.elapsedRealtime() - location.getElapsedRealtimeNanos() / 1_000_000;
        return ageMs >= 0 && ageMs < 2 * 60 * 1000;
    }

    static double[] wgs84ToGcj02(double longitude, double latitude) {
        if (longitude < 72.004 || longitude > 137.8347 || latitude < 0.8293 || latitude > 55.8271) {
            return new double[]{longitude, latitude};
        }
        double latitudeDelta = transformLat(longitude - 105, latitude - 35);
        double longitudeDelta = transformLon(longitude - 105, latitude - 35);
        double rad = latitude / 180 * Math.PI;
        double sin = Math.sin(rad);
        double magic = 1 - 0.00669342162296594323 * sin * sin;
        double sqrt = Math.sqrt(magic);
        latitudeDelta = latitudeDelta * 180 / ((6335552.717000426 / (magic * sqrt)) * Math.PI);
        longitudeDelta = longitudeDelta * 180 / ((6378245 / sqrt) * Math.cos(rad) * Math.PI);
        return new double[]{longitude + longitudeDelta, latitude + latitudeDelta};
    }

    private static double transformLat(double x, double y) {
        double value = -100 + 2 * x + 3 * y + 0.2 * y * y + 0.1 * x * y
                + 0.2 * Math.sqrt(Math.abs(x));
        value += (20 * Math.sin(6 * x * Math.PI) + 20 * Math.sin(2 * x * Math.PI)) * 2 / 3;
        value += (20 * Math.sin(y * Math.PI) + 40 * Math.sin(y / 3 * Math.PI)) * 2 / 3;
        value += (160 * Math.sin(y / 12 * Math.PI) + 320 * Math.sin(y * Math.PI / 30)) * 2 / 3;
        return value;
    }

    private static double transformLon(double x, double y) {
        double value = 300 + x + 2 * y + 0.1 * x * x + 0.1 * x * y
                + 0.1 * Math.sqrt(Math.abs(x));
        value += (20 * Math.sin(6 * x * Math.PI) + 20 * Math.sin(2 * x * Math.PI)) * 2 / 3;
        value += (20 * Math.sin(x * Math.PI) + 40 * Math.sin(x / 3 * Math.PI)) * 2 / 3;
        value += (150 * Math.sin(x / 12 * Math.PI) + 300 * Math.sin(x / 30 * Math.PI)) * 2 / 3;
        return value;
    }
}
