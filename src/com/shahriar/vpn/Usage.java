package com.shahriar.vpn;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Local-only session/data-usage history. Never leaves the phone. */
public final class Usage {
    public static final class Session {
        public long startMs, endMs, rx, tx;
        public String profile = "";
    }

    private static final Object LOCK = new Object();
    private final SharedPreferences prefs;
    public Usage(Context ctx) {
        prefs = ctx.getSharedPreferences("shahriar_vpn", Context.MODE_PRIVATE);
    }

    public void record(long startMs, long endMs, long rx, long tx, String profile) {
      synchronized (LOCK) {
        if (startMs <= 0 || endMs <= startMs) return;
        List<Session> all = sessions();
        // Double-record guard: drop + disconnect paths could both record
        // the same session (usage inflated).
        for (Session x : all)
            if (x.startMs == startMs && Math.abs(x.endMs - endMs) < 5000) return;
        Session s = new Session();
        s.startMs = startMs; s.endMs = endMs;
        s.rx = Math.max(0, rx); s.tx = Math.max(0, tx);
        s.profile = profile == null ? "" : profile.replace("|", " ").replace("\n", " ");
        all.add(s);
        while (all.size() > 200) all.remove(0);
        StringBuilder sb = new StringBuilder();
        for (Session x : all)
            sb.append(x.startMs).append('|').append(x.endMs).append('|')
              .append(x.rx).append('|').append(x.tx).append('|')
              .append(x.profile).append('\n');
        prefs.edit().putString("usage_sessions", sb.toString()).apply();
      }
    }

    public List<Session> sessions() {
        List<Session> out = new ArrayList<>();
        String raw = prefs.getString("usage_sessions", "");
        if (raw == null || raw.isEmpty()) return out;
        for (String line : raw.split("\n")) {
            String[] f = line.split("\\|", 5);
            if (f.length < 4) continue;
            try {
                Session s = new Session();
                s.startMs = Long.parseLong(f[0]); s.endMs = Long.parseLong(f[1]);
                s.rx = Long.parseLong(f[2]); s.tx = Long.parseLong(f[3]);
                s.profile = f.length > 4 ? f[4] : "";
                out.add(s);
            } catch (Exception ignored) { }
        }
        return out;
    }

    /** Last 7 days totals (rx+tx) with weekday labels, oldest first. */
    public long[] last7Days(String[] labelsOut) {
        long[] days = new long[7];
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0);
        long today = cal.getTimeInMillis();
        SimpleDateFormat df = new SimpleDateFormat("EEE", Locale.US);
        for (int i = 0; i < 7; i++) {
            long dayStart = today - (6 - i) * 86400000L;
            labelsOut[i] = df.format(new Date(dayStart));
        }
        for (Session s : sessions()) {
            // Proportional attribution: a session spanning midnight is
            // split across days instead of dumping everything on day 1.
            for (int i = 0; i < 7; i++) {
                long dayStart = today - (6 - i) * 86400000L;
                days[i] += Logic.sessionBytesInWindow(s.rx + s.tx,
                        s.startMs, s.endMs, dayStart, dayStart + 86400000L);
            }
        }
        return days;
    }

    private static long startOfDay(long ms) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ms);
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    /** Bytes recorded today only (data alert must not use all-time total). */
    public long bytesToday() {
        long today = startOfDay(System.currentTimeMillis());
        long t = 0;
        for (Session s : sessions())
            t += Logic.sessionBytesInWindow(s.rx + s.tx, s.startMs, s.endMs,
                    today, today + 86400000L);
        return t;
    }
    public long totalBytes() {
        long t = 0;
        for (Session s : sessions()) t += s.rx + s.tx;
        return t;
    }
    public void clear() {
        synchronized (LOCK) { prefs.edit().remove("usage_sessions").commit(); }
    }
}
