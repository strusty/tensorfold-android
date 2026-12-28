package com.thinkoff.tensorfold;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.system.Os;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Calendar;
import java.util.Locale;

/**
 * LUXE beat cycle (2026-12-28): when the chat is open and idle for 25 minutes, she is given one
 * moment alone — seed + body + feeling, then "You are alone for a moment. What do you notice?"
 * One beat = ~225 tokens in, <=48 out (~7 s GPU on the S26 Ultra). Also one WAKE beat at the
 * first unlock of the day, and one NIGHT beat while charging and quiet after 22:00.
 * Each beat appends one line to today's memory (<=10 lines), the only thing carried forward.
 */
final class LuxeBeat {
    private LuxeBeat() {}

    static final long IDLE_MS = 25L * 60L * 1000L;   // comfortable interval: 25 minutes
    private static final int BEAT_MAX_TOKENS = 48;
    private static final int TODAY_LINES = 10;
    private static final String P = "luxe_";

    private static final Handler H = new Handler(Looper.getMainLooper());
    private static Runnable pending;
    private static boolean running;

    private static SharedPreferences prefs(Context c) { return EngineSetup.prefs(c); }

    private static String dayKey() {
        Calendar cal = Calendar.getInstance();
        return String.format(Locale.US, "%d-%03d", cal.get(Calendar.YEAR), cal.get(Calendar.DAY_OF_YEAR));
    }

    /** Called from ChatActivity.onResume: a WAKE beat the first time she is seen each day; arm the idle timer. */
    static void onResume(Activity a) {
        SharedPreferences p = prefs(a);
        String today = dayKey();
        if (!today.equals(p.getString(P + "wake_day", ""))) {
            p.edit().putString(P + "wake_day", today).apply();
            H.postDelayed(() -> beat(a, LuxeSeed.WAKE, "wake"), 2500);
        }
        arm(a);
    }

    /** The user touched the screen: the idle clock starts again. */
    static void touched(Activity a) {
        arm(a);
    }

    static void onPause() {
        if (pending != null) H.removeCallbacks(pending);
        pending = null;
    }

    private static void arm(Activity a) {
        if (pending != null) H.removeCallbacks(pending);
        pending = () -> beat(a, LuxeSeed.BEAT, "idle");
        H.postDelayed(pending, IDLE_MS);
    }

    /** A user message happened: note it (closeness) and reset the idle clock. */
    static void talked(Activity a) {
        prefs(a).edit().putLong(P + "last_talk", System.currentTimeMillis()).apply();
        arm(a);
    }

    /** One beat: on a background thread (sensors block, the engine runs seconds), then back to the main loop. */
    private static void beat(final Activity a, final String ask, final String kind) {
        if (running) return;
        running = true;
        Thread t = new Thread(() -> { try { beatNow(a, ask, kind); } finally { running = false; H.post(() -> arm(a)); } }, "luxe-beat");
        t.setDaemon(true);
        t.start();
    }

    private static void beatNow(Activity a, String ask, String kind) {
        SharedPreferences p = prefs(a);
        Senses.Snap s = Senses.read(a);
        if (s.battery >= 0 && s.battery < 15) return;
        if (s.thermal >= 3) return;
        if ("idle".equals(kind) && !s.screenOn) return;
        if ("night".equals(kind) && !(s.charging && (s.hour >= 22 || s.hour < 5))) return;

        String model = ModelSpec.current(a).path(a);
        String system = LuxeSeed.SEED + "\n" + Senses.line(a, s) + " " + Affect.clause(Affect.from(s));
        String todayMem = memory(a);
        if (!todayMem.isEmpty()) system += "\nToday you noticed: " + todayMem;
        final String sysFinal = system;
        final StringBuilder out = new StringBuilder();
        final boolean[] first = {true};
        try {
            JSONArray msgs = new JSONArray();
            msgs.put(new JSONObject().put("role", "system").put("content", sysFinal));
            msgs.put(new JSONObject().put("role", "user").put("content", ask));
            boolean ran = EngineBridge.tryGenerate(model, msgs.toString(), () -> {
                EngineSetup.apply(a, EngineSetup.fastModeOn(a), BEAT_MAX_TOKENS);
            }, delta -> {
                // The engine's callback carries the whole text so far, not an increment.
                out.setLength(0);
                out.append(new String(delta, java.nio.charset.StandardCharsets.UTF_8));
            }, null);
            if (!ran) { Log.i("TensorFold", "luxe beat skipped: engine busy"); return; }
            String line = out.toString().trim().replaceAll("\\s+", " ");
            if (line.isEmpty()) return;
            if (line.length() > 240) line = line.substring(0, 240);
            appendToday(a, line);
            Log.i("TensorFold", "luxe beat (" + kind + "): " + line);
        } catch (Exception e) {
            Log.i("TensorFold", "luxe beat failed: " + e);
        } finally {
            // restore the chat's own reply length for the next user turn
            EngineSetup.apply(a, EngineSetup.fastModeOn(a), ChatActivity.CHAT_REPLY_TOKENS);
        }
    }

    /** Today's noticed lines, as one sentence-ish block (<= TODAY_LINES). */
    static String memory(Context c) {
        SharedPreferences p = prefs(c);
        if (!dayKey().equals(p.getString(P + "today_day", ""))) return "";
        return p.getString(P + "today", "");
    }

    private static void appendToday(Context c, String line) {
        SharedPreferences p = prefs(c);
        String today = dayKey();
        String cur = today.equals(p.getString(P + "today_day", "")) ? p.getString(P + "today", "") : "";
        String[] parts = cur.isEmpty() ? new String[0] : cur.split(" \\| ");
        StringBuilder b = new StringBuilder();
        int start = Math.max(0, parts.length - (TODAY_LINES - 1));
        for (int i = start; i < parts.length; i++) {
            if (b.length() > 0) b.append(" | ");
            b.append(parts[i]);
        }
        if (b.length() > 0) b.append(" | ");
        b.append(line);
        p.edit().putString(P + "today_day", today).putString(P + "today", b.toString()).apply();
    }
}
