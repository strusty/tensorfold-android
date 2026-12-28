package com.thinkoff.tensorfold;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;

import java.util.Calendar;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * LUXE senses (2026-12-28): the phone's body read once, as one plain-words line (~61 tokens).
 * All reads are single, on-demand, and permission-free except steps (skipped without it).
 * Rendered: "Body: Mon 14:32, day 41. Battery 74%, charging. Warm (thermal 1). Dark (3 lux),
 * still, pocket. 1,204 steps today. Wi-Fi home."
 */
final class Senses {
    private Senses() {}

    /** The snapshot the affect axes read. */
    static final class Snap {
        int battery = -1;          // percent 0..100
        boolean charging;
        int thermal = -1;          // PowerManager thermal status (0 cool .. 3+ severe)
        float lux = -1f;           // ambient light
        float motion = 0f;         // accelerometer std-dev magnitude
        boolean proximityNear;
        boolean screenOn;
        int steps = -1;            // steps today, -1 unknown
        int hour, minute, dayOfWeek;
        int dayNumber = 1;         // days since she was born
        String network = "";       // "Wi-Fi", "mobile", "offline"
        boolean recentTalk;        // a chat in the last 30 minutes
    }

    static Snap read(Context c) {
        Snap s = new Snap();
        Calendar cal = Calendar.getInstance();
        s.hour = cal.get(Calendar.HOUR_OF_DAY);
        s.minute = cal.get(Calendar.MINUTE);
        s.dayOfWeek = cal.get(Calendar.DAY_OF_WEEK);
        long born = EngineSetup.prefs(c).getLong("luxe_born", 0L);
        if (born == 0L) {
            born = System.currentTimeMillis();
            EngineSetup.prefs(c).edit().putLong("luxe_born", born).apply();
        }
        s.dayNumber = (int) Math.max(1, (System.currentTimeMillis() - born) / 86400000L + 1);
        long lastTalk = EngineSetup.prefs(c).getLong("luxe_last_talk", 0L);
        s.recentTalk = lastTalk > 0 && System.currentTimeMillis() - lastTalk < 30 * 60 * 1000L;

        try {
            Intent b = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (b != null) {
                int level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (level >= 0 && scale > 0) s.battery = level * 100 / scale;
                int st = b.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                s.charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL;
            }
        } catch (RuntimeException ignored) {}

        try {
            PowerManager pm = c.getSystemService(PowerManager.class);
            if (pm != null) {
                s.screenOn = pm.isInteractive();
                if (Build.VERSION.SDK_INT >= 29) s.thermal = pm.getCurrentThermalStatus();
            }
        } catch (RuntimeException ignored) {}

        SensorManager sm = c.getSystemService(SensorManager.class);
        if (sm != null) {
            s.lux = oneFloat(sm, Sensor.TYPE_LIGHT);
            float[] acc = oneVec(sm, Sensor.TYPE_ACCELEROMETER);
            if (acc != null) {
                float mag = (float) Math.sqrt(acc[0] * acc[0] + acc[1] * acc[1] + acc[2] * acc[2]);
                s.motion = Math.abs(mag - 9.81f);
            }
            float[] prox = oneVec(sm, Sensor.TYPE_PROXIMITY);
            if (prox != null) s.proximityNear = prox[0] < 1.0f;
            try {
                Sensor step = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER);
                if (step != null) {
                    long base = EngineSetup.prefs(c).getLong("luxe_steps_base", -1L);
                    long todayKey = cal.get(Calendar.YEAR) * 1000L + cal.get(Calendar.DAY_OF_YEAR);
                    long savedKey = EngineSetup.prefs(c).getLong("luxe_steps_day", -1L);
                    float[] st = oneVec(sm, Sensor.TYPE_STEP_COUNTER);
                    if (st != null && st[0] >= 0) {
                        if (savedKey != todayKey) {
                            base = (long) st[0];
                            EngineSetup.prefs(c).edit().putLong("luxe_steps_base", base)
                                    .putLong("luxe_steps_day", todayKey).apply();
                        }
                        s.steps = (int) Math.max(0, (long) st[0] - base);
                    }
                }
            } catch (RuntimeException ignored) {}
        }

        try {
            ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
            if (cm != null) {
                Network n = cm.getActiveNetwork();
                if (n == null) s.network = "offline";
                else {
                    android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                    if (nc != null && nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) s.network = "Wi-Fi";
                    else if (nc != null && nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)) s.network = "mobile";
                    else s.network = "online";
                }
            }
        } catch (RuntimeException ignored) {}
        return s;
    }

    /** One sensor reading, waiting up to 350 ms for a value. */
    private static float oneFloat(SensorManager sm, int type) {
        float[] v = oneVec(sm, type);
        return v == null ? -1f : v[0];
    }

    private static float[] oneVec(SensorManager sm, int type) {
        Sensor sensor = sm.getDefaultSensor(type);
        if (sensor == null) return null;
        final CountDownLatch latch = new CountDownLatch(1);
        final float[][] out = new float[1][];
        SensorEventListener l = new SensorEventListener() {
            @Override public void onSensorChanged(SensorEvent e) {
                out[0] = e.values.clone();
                latch.countDown();
            }
            @Override public void onAccuracyChanged(Sensor s, int a) {}
        };
        try {
            sm.registerListener(l, sensor, SensorManager.SENSOR_DELAY_NORMAL, new Handler(Looper.getMainLooper()));
            latch.await(350, TimeUnit.MILLISECONDS);
        } catch (RuntimeException | InterruptedException ignored) {
        } finally {
            try { sm.unregisterListener(l); } catch (RuntimeException ignored) {}
        }
        return out[0];
    }

    /** The body line, plain words, ~61 tokens. */
    static String line(Context c, Snap s) {
        StringBuilder b = new StringBuilder("Body: ");
        String[] dow = {"", "Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"};
        b.append(dow[s.dayOfWeek]).append(String.format(Locale.US, " %02d:%02d, day %d. ", s.hour, s.minute, s.dayNumber));
        if (s.battery >= 0) {
            b.append("Battery ").append(s.battery).append("%");
            b.append(s.charging ? ", charging. " : ". ");
        }
        if (s.thermal >= 0) {
            b.append(s.thermal <= 0 ? "Cool" : s.thermal == 1 ? "Warm" : s.thermal == 2 ? "Hot" : "Very hot");
            b.append(" (thermal ").append(s.thermal).append("). ");
        }
        if (s.lux >= 0) b.append(s.lux < 10 ? "Dark" : s.lux < 100 ? "Dim" : "Bright").append(" (").append(Math.round(s.lux)).append(" lux), ");
        b.append(s.motion < 0.3f ? "still" : s.motion < 2.0f ? "moving" : "walking");
        b.append(s.proximityNear ? ", covered" : ", open");
        b.append(s.screenOn ? ", screen on. " : ", screen off. ");
        if (s.steps >= 0) b.append(String.format(Locale.US, "%,d steps today. ", s.steps));
        if (!s.network.isEmpty()) b.append(s.network).append(".");
        return b.toString().trim();
    }

    static String line(Context c) {
        return line(c, read(c));
    }

    /** Last rendered line and when it was made: the prompt builder must not wait on sensors twice. */
    private static volatile String cachedLine = "";
    private static volatile Snap cachedSnap;
    private static volatile long cachedAt = 0L;
    private static final long CACHE_MS = 60_000L;

    /** The last snapshot read (or an empty one): never blocks the UI thread. */
    static Snap snapCached() {
        Snap s = cachedSnap;
        return s != null ? s : new Snap();
    }

    /** The body line, from the cache when fresh (<=60 s), else read now and cached. */
    static String lineCached(Context c) {
        long now = System.currentTimeMillis();
        String cur = cachedLine;
        if (!cur.isEmpty() && now - cachedAt < CACHE_MS) return cur;
        try {
            Snap sn = read(c);
            cachedSnap = sn;
            cur = line(c, sn);
            cachedLine = cur;
            cachedAt = now;
        } catch (RuntimeException e) {
            cur = cachedLine;
        }
        return cur;
    }

    /** Refresh the cache off the main thread (called from onResume). */
    static void refreshAsync(final Context c) {
        Thread t = new Thread(() -> {
            try {
                Snap sn = read(c);
                cachedSnap = sn;
                cachedLine = line(c, sn);
                cachedAt = System.currentTimeMillis();
            } catch (RuntimeException ignored) {}
        }, "luxe-senses");
        t.setDaemon(true);
        t.start();
    }
}
