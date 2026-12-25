package com.shahriar.vpn;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.Executors;

/**
 * Local connection-event log (connect/disconnect/block/test results).
 * Never logs traffic, destinations, keys or profile contents.
 * Writes run on a single background thread (callers include the UI and
 * watchdog); read() drains the queue first so it never misses lines.
 */
public final class AppLog {
    private static final int MAX_BYTES = 64 * 1024;
    private static final java.util.concurrent.ExecutorService EXEC =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "app-log");
                t.setDaemon(true);
                return t;
            });

    /** Device IDs (Aegis-XXXXXX / legacy ShahriarVPN-XXXX) are profile
     *  names and were logged verbatim ("Connected: Aegis-…"); Logic's
     *  redactor does not match them. Redact here, on write AND on read
     *  so lines already on disk are safe to share/export. */
    static String redact(String s) {
        if (s == null) return "";
        String out = s.replaceAll("(?i)\\b(?:Aegis|ShahriarVPN)-[A-Z0-9]{4,}\\b",
                "[device-id]");
        out = out.replaceAll("(?i)(device\\s*id\\s*[:=]\\s*)\\S+", "$1[device-id]");
        out = out.replaceAll("(?i)\\b[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+\\b", "[email]");
        return Logic.redactLog(out);
    }

    public static void log(Context ctx, String event) {
        final Context app = ctx.getApplicationContext();
        final String safeEvent = event == null ? "" : event;
        try {
            EXEC.execute(() -> writeLine(app, safeEvent));
        } catch (Exception ignored) { /* log must never crash the app */ }
    }

    private static synchronized void writeLine(Context ctx, String event) {
        try {
            File f = new File(ctx.getFilesDir(), "connection.log");
            String safe = redact(event).replace("\n", " ")
                    .replace("\r", " ");
            // UTF-8-safe truncation: cut on a code-point boundary and
            // drop a trailing partial surrogate.
            if (safe.length() > 300) {
                safe = safe.substring(0, 300);
                if (Character.isHighSurrogate(safe.charAt(safe.length() - 1)))
                    safe = safe.substring(0, safe.length() - 1);
            }
            String line = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                    .format(new Date()) + "  " + safe + "\n";
            try (FileOutputStream out = new FileOutputStream(f, true)) {
                out.write(line.getBytes(StandardCharsets.UTF_8));
            }
            if (f.length() > MAX_BYTES) {
                byte[] all = Files.readAllBytes(f.toPath());
                int start = all.length - MAX_BYTES / 2;
                // Advance to the next line boundary: never split a UTF-8
                // sequence or leave a half-line at the top.
                while (start < all.length && all[start] != (byte) '\n') start++;
                if (start < all.length) start++;
                try (FileOutputStream out = new FileOutputStream(f)) {
                    out.write(all, start, all.length - start);
                }
            }
        } catch (Exception ignored) { }
    }

    public static String read(Context ctx) {
        try {
            // Drain queued writes so the reader sees the latest events.
            EXEC.submit(() -> { }).get(2, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception ignored) { }
        synchronized (AppLog.class) {
            try {
                File f = new File(ctx.getFilesDir(), "connection.log");
                if (!f.exists()) return "(log is empty)";
                String s = new String(Files.readAllBytes(f.toPath()),
                        StandardCharsets.UTF_8);
                return s.isEmpty() ? "(log is empty)" : redact(s);
            } catch (Exception e) {
                return "Could not read log: " + e.getMessage();
            }
        }
    }

    public static void clear(Context ctx) {
        final Context app = ctx.getApplicationContext();
        try {
            EXEC.execute(() -> {
                synchronized (AppLog.class) {
                    new File(app.getFilesDir(), "connection.log").delete();
                }
            });
        } catch (Exception ignored) { }
    }
}
