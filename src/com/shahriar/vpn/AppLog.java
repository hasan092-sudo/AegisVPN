package com.shahriar.vpn;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Local connection-event log (connect/disconnect/block/test results).
 * Never logs traffic, destinations, keys or profile contents.
 */
public final class AppLog {
    private static final int MAX_BYTES = 64 * 1024;

    public static synchronized void log(Context ctx, String event) {
        try {
            File f = new File(ctx.getFilesDir(), "connection.log");
            String safe = Logic.redactLog(event == null ? "" : event).replace("\n", " ")
                    .replace("\r", " ");
            if (safe.length() > 300) safe = safe.substring(0, 300);
            String line = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                    .format(new Date()) + "  " + safe + "\n";
            try (FileOutputStream out = new FileOutputStream(f, true)) {
                out.write(line.getBytes(StandardCharsets.UTF_8));
            }
            if (f.length() > MAX_BYTES) {
                String all = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                String tail = all.substring(all.length() - MAX_BYTES / 2);
                try (FileOutputStream out = new FileOutputStream(f)) {
                    out.write(tail.getBytes(StandardCharsets.UTF_8));
                }
            }
        } catch (Exception ignored) { }
    }

    public static synchronized String read(Context ctx) {
        try {
            File f = new File(ctx.getFilesDir(), "connection.log");
            if (!f.exists()) return "(log is empty)";
            String s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            return s.isEmpty() ? "(log is empty)" : s;
        } catch (Exception e) {
            return "Could not read log: " + e.getMessage();
        }
    }

    public static synchronized void clear(Context ctx) {
        new File(ctx.getFilesDir(), "connection.log").delete();
    }
}
