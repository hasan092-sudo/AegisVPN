package com.shahriar.vpn;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Update system v1.9.2 (Shahriar's standing order): every installed phone
 * is told when a new version is published — big update box on launch,
 * daily background check posting a notification, in-app APK download with
 * progress + installer. Source: GitHub releases of hasan092-sudo/AegisVPN.
 * Honest limit: versions older than v1.9.2 have no checker, so they cannot
 * be notified; from v1.9.2 onward every phone is covered.
 */
public final class UpdateChecker {
    public static final String LATEST_URL =
            "https://api.github.com/repos/hasan092-sudo/AegisVPN/releases/latest";
    private static final String PREFS = "shahriar_vpn";
    private static final String CHANNEL = "app_updates";
    private static final int NOTIFY_ID = 44;

    public static final class Release {
        public String tag = "", name = "", body = "", pageUrl = "";
        public String apkName = "", apkUrl = "";
        public long apkSize = 0;
        public boolean hasApk() { return !apkUrl.isEmpty(); }
        public String version() { return tag.replaceFirst("^[vV]", ""); }
    }

    public interface Progress { void onProgress(long done, long total); }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
    public static boolean notificationsOn(Context c) {
        return prefs(c).getBoolean("update_notifications", true);
    }
    public static void setNotificationsOn(Context c, boolean on) {
        prefs(c).edit().putBoolean("update_notifications", on).apply();
        if (on) schedule(c); else cancelSchedule(c);
    }
    public static String skippedTag(Context c) {
        return prefs(c).getString("update_skipped_tag", "");
    }
    public static void skip(Context c, String tag) {
        prefs(c).edit().putString("update_skipped_tag", tag == null ? "" : tag).apply();
    }

    /** Blocking fetch; call off the main thread. Null on any failure. */
    public static Release fetch(Context c) {
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(LATEST_URL).openConnection();
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent", "AegisVPN/" + MainActivity.VERSION);
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            if (conn.getResponseCode() != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(
                    conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
            }
            JSONObject o = new JSONObject(sb.toString());
            Release rel = new Release();
            rel.tag = o.optString("tag_name", "");
            rel.name = o.optString("name", rel.tag);
            rel.body = o.optString("body", "");
            rel.pageUrl = o.optString("html_url", "");
            JSONArray assets = o.optJSONArray("assets");
            if (assets != null) {
                String[] names = new String[assets.length()];
                for (int i = 0; i < assets.length(); i++)
                    names[i] = assets.optJSONObject(i) == null ? ""
                            : assets.optJSONObject(i).optString("name", "");
                int pick = Logic.pickApkAsset(names);
                if (pick >= 0) {
                    JSONObject a = assets.optJSONObject(pick);
                    rel.apkName = a.optString("name", "");
                    rel.apkUrl = a.optString("browser_download_url", "");
                    rel.apkSize = a.optLong("size", 0);
                }
            }
            prefs(c).edit()
                    .putLong("update_last_check_ms", System.currentTimeMillis())
                    .putString("update_cached_tag", rel.tag)
                    .apply();
            return rel;
        } catch (Exception e) {
            return null; // offline/failure: silent, next check retries
        }
    }

    public static long lastCheckMs(Context c) {
        return prefs(c).getLong("update_last_check_ms", 0);
    }

    /** Daily background check (battery-safe inexact alarm, no wakeup lock
     *  beyond the alarm itself). First run ~15 min after scheduling so a
     *  fresh publish reaches phones the same day. */
    public static void schedule(Context c) {
        if (!notificationsOn(c)) return;
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pi = pendingIntent(c);
        long first = SystemClock.elapsedRealtime() + 15 * 60_000L;
        try {
            am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME, first,
                    AlarmManager.INTERVAL_DAY, pi);
        } catch (Exception ignored) { }
    }
    public static void cancelSchedule(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am != null) am.cancel(pendingIntent(c));
    }
    private static PendingIntent pendingIntent(Context c) {
        Intent i = new Intent(c, UpdateReceiver.class)
                .setAction("com.shahriar.vpn.UPDATE_CHECK");
        return PendingIntent.getBroadcast(c, 21, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Background result: notify at most once per version per day. */
    public static void backgroundCheck(Context c) {
        if (!notificationsOn(c)) return;
        Release rel = fetch(c);
        if (rel == null) return;
        SharedPreferences p = prefs(c);
        int decision = Logic.updateDecision(MainActivity.VERSION, rel.tag,
                skippedTag(c), p.getString("update_notified_tag", ""),
                p.getLong("update_notified_ms", 0),
                System.currentTimeMillis(), false, true);
        if (decision != Logic.UPDATE_NOTIFY) return;
        NotificationManager nm = (NotificationManager)
                c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 24 && !nm.areNotificationsEnabled()) return;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL,
                    "App updates", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("Tells you when a new Aegis VPN version is published");
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(c, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("show_update", true);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(c, CHANNEL)
                : new Notification.Builder(c);
        String text = "Aegis VPN " + rel.tag + " is available"
                + (rel.apkSize > 0 ? " (" + Logic.formatUpdateBytes(rel.apkSize) + ")" : "")
                + " — tap to update.";
        b.setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("Aegis VPN update available")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(c, 22, open,
                        PendingIntent.FLAG_UPDATE_CURRENT
                                | PendingIntent.FLAG_IMMUTABLE));
        try {
            nm.notify(NOTIFY_ID, b.build());
            p.edit().putString("update_notified_tag", rel.tag)
                    .putLong("update_notified_ms", System.currentTimeMillis())
                    .apply();
        } catch (Exception ignored) { }
    }

    public static File updateDir(Context c) {
        File d = new File(c.getCacheDir(), "updates");
        if (!d.exists()) d.mkdirs();
        return d;
    }
    public static File apkFile(Context c, Release rel) {
        String name = rel.apkName.isEmpty()
                ? "AegisVPN-" + rel.tag + ".apk" : rel.apkName;
        name = name.replaceAll("[^A-Za-z0-9._-]", "_");
        return new File(updateDir(c), name);
    }

    private static volatile boolean downloadCancelled = false;
    public static void cancelDownload() { downloadCancelled = true; }

    /** Blocking download with progress; verifies size and, when the release
     *  notes carry a SHA-256, the hash. Returns file or null. */
    public static File download(Context c, Release rel, Progress progress) {
        downloadCancelled = false;
        for (int attempt = 0; attempt < 2; attempt++) {
            File f = downloadOnce(c, rel, progress);
            if (f != null || downloadCancelled) return f;
            try { Thread.sleep(1200); } catch (InterruptedException e) { return null; }
        }
        return null;
    }
    private static File downloadOnce(Context c, Release rel, Progress progress) {
        File out = apkFile(c, rel);
        if (out.exists() && rel.apkSize > 0 && out.length() == rel.apkSize
                && hashOk(out, rel)) {
            if (progress != null) progress.onProgress(out.length(), out.length());
            return out;
        }
        File tmp = new File(out.getParent(), out.getName() + ".part");
        // Resume: keep the .part file across cancel/failure and ask the
        // server for only the missing bytes (Range). GitHub serves 206;
        // a 200 answer means restart from zero, handled below.
        long offset = Logic.resumeOffset(tmp.exists() ? tmp.length() : 0,
                rel.apkSize);
        if (offset == 0 && tmp.exists()) tmp.delete();
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(rel.apkUrl).openConnection();
            conn.setRequestProperty("User-Agent", "AegisVPN/" + MainActivity.VERSION);
            if (offset > 0) conn.setRequestProperty("Range", "bytes=" + offset + "-");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(true);
            int code = conn.getResponseCode();
            if (code / 100 != 2) return null; // .part kept for next resume
            boolean append = offset > 0 && code == 206;
            if (!append) offset = 0;
            long total = rel.apkSize > 0 ? rel.apkSize
                    : offset + Math.max(0, conn.getContentLengthLong());
            long done = offset;
            if (progress != null && done > 0) progress.onProgress(done, total);
            try (InputStream in = conn.getInputStream();
                 FileOutputStream fos = new FileOutputStream(tmp, append)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (downloadCancelled) return null; // .part kept, resumable
                    fos.write(buf, 0, n);
                    done += n;
                    if (progress != null) progress.onProgress(done, total);
                }
            }
            if (rel.apkSize > 0 && tmp.length() != rel.apkSize) return null;
            if (!hashOk(tmp, rel)) { tmp.delete(); return null; }
            if (out.exists()) out.delete();
            if (!tmp.renameTo(out)) return null;
            return out;
        } catch (Exception e) {
            return null; // .part kept: next attempt resumes, not restarts
        }
    }

    // ---- seamless update state: survive install, reopen as new ----
    public static void savePendingState(Context c, String from, String to, int tab) {
        prefs(c).edit()
                .putString("pending_update_from", from == null ? "" : from)
                .putString("pending_update_to", to == null ? "" : to)
                .putInt("restore_tab", Math.max(0, Math.min(3, tab)))
                .putLong("pending_update_ms", System.currentTimeMillis())
                .commit();
    }
    public static String pendingTo(Context c) {
        return prefs(c).getString("pending_update_to", "");
    }
    public static void clearPendingState(Context c) {
        prefs(c).edit().remove("pending_update_from")
                .remove("pending_update_to").remove("pending_update_ms").apply();
    }
    /** One-time prefs migration; never removes or rewrites user data. */
    public static void migrate(Context c) {
        SharedPreferences p = prefs(c);
        if (p.getInt("prefs_schema", 0) >= Logic.PREFS_SCHEMA) return;
        java.util.Map<String, Object> migrated = Logic.migratePrefs(p.getAll());
        SharedPreferences.Editor e = p.edit();
        for (java.util.Map.Entry<String, Object> en : migrated.entrySet()) {
            if (p.contains(en.getKey()) && !"prefs_schema".equals(en.getKey()))
                continue; // existing value wins, untouched
            Object v = en.getValue();
            if (v instanceof Boolean) e.putBoolean(en.getKey(), (Boolean) v);
            else if (v instanceof Integer) e.putInt(en.getKey(), (Integer) v);
            else if (v instanceof Long) e.putLong(en.getKey(), (Long) v);
            else if (v instanceof String) e.putString(en.getKey(), (String) v);
        }
        e.apply();
    }
    /** After MY_PACKAGE_REPLACED: refresh widget/tile (new name/logo),
     *  try to reopen the app as the new version, and post a tap-to-open
     *  notification as the guaranteed path (Android may block background
     *  activity starts). */
    public static void onPackageReplaced(Context c) {
        migrate(c);
        VpnWidget.refreshAll(c);
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                android.service.quicksettings.TileService.requestListeningState(c,
                        new android.content.ComponentName(c, VpnTileService.class));
            } catch (Exception ignored) { }
        }
        Intent open = new Intent(c, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("just_updated", true);
        NotificationManager nm = (NotificationManager)
                c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && (Build.VERSION.SDK_INT < 24 || nm.areNotificationsEnabled())) {
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CHANNEL,
                        "App updates", NotificationManager.IMPORTANCE_DEFAULT);
                ch.setDescription("Tells you when a new Aegis VPN version is published");
                nm.createNotificationChannel(ch);
            }
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(c, CHANNEL)
                    : new Notification.Builder(c);
            String text = "Aegis VPN updated to v" + MainActivity.VERSION
                    + " — profiles and settings kept. Tap to open.";
            b.setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("Aegis VPN updated")
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setAutoCancel(true)
                    .setContentIntent(PendingIntent.getActivity(c, 23, open,
                            PendingIntent.FLAG_UPDATE_CURRENT
                                    | PendingIntent.FLAG_IMMUTABLE));
            try { nm.notify(NOTIFY_ID + 1, b.build()); } catch (Exception ignored) { }
        }
        try { c.startActivity(open); } catch (Exception ignored) { }
    }

    private static boolean hashOk(File f, Release rel) {
        String want = Logic.extractSha256(rel.body);
        if (want.isEmpty()) return true; // no hash published: size check only
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (InputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : md.digest()) hex.append(String.format("%02x", b));
            return want.equals(hex.toString());
        } catch (Exception e) {
            return false;
        }
    }

    /** Open the system installer for a downloaded APK (own provider URI). */
    public static Intent installIntent(Context c, File apk) {
        Uri uri = Uri.parse("content://com.shahriar.vpn.updatefiles/"
                + Uri.encode(apk.getName()));
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return i;
    }
    public static boolean canInstall(Context c) {
        return Build.VERSION.SDK_INT < 26
                || c.getPackageManager().canRequestPackageInstalls();
    }
    public static Intent installPermissionIntent(Context c) {
        return new Intent(android.provider.Settings
                .ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + c.getPackageName()))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }
}
