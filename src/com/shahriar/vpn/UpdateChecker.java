package com.shahriar.vpn;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Update system v1.9.2 (Shahriar's standing order): every installed phone
 * is told when a new version is published — big update box on launch,
 * daily background check posting a notification, in-app APK download with
 * progress + installer. Source: GitHub releases of hasan092-sudo/AegisVPN.
 * Honest limit: versions older than v1.9.2 have no checker, so they cannot
 * be notified; from v1.9.2 onward every phone is covered.
 *
 * Round-3 hardening: launch box evaluated from the cached release and
 * throttled by box-shown time; alarm due time preserved across
 * re-scheduling and wakes the device inexactly; .part resume bound to
 * tag/url/etag/size identity with Content-Range validation and
 * complete-part verify+rename; a SHA-256 labelled for the exact APK
 * filename is required (fail closed, warned in the box); per-download
 * cancel tokens; exported-activity extras guarded by a per-install token.
 *
 * Round2 hardening: release JSON and APK download are size-capped and
 * time-bounded (slow-drip included), HTTPS/GitHub URLs only, declared
 * APK size must be inside the cap or nothing downloads; fetch and
 * download are serialised so concurrent checks/downloads can never
 * race the cache or the .part file; a verified download is persisted
 * as pending-install so process death at the permission/installer
 * step does not lose it.
 */
public final class UpdateChecker {
    public static final String LATEST_URL =
            "https://api.github.com/repos/hasan092-sudo/AegisVPN/releases/latest";
    private static final String PREFS = "shahriar_vpn";
    private static final String CHANNEL = "app_updates";
    private static final int NOTIFY_ID = 44;
    /** Extra carrying the per-install token on internal intents that ask
     *  MainActivity (exported) to connect / show the update box. */
    public static final String EXTRA_TOKEN = "aegis_token";
    /** Serialises fetches: background + launch/manual checks must not
     *  interleave cache writes (older overwriting newer). */
    private static final ReentrantLock FETCH_LOCK = new ReentrantLock();
    /** Serialises downloads: two downloads sharing one .part/.meta/out
     *  file would corrupt each other. A second call queues, then finds
     *  the verified file (or resumes) instead of racing. */
    private static final ReentrantLock DOWNLOAD_LOCK = new ReentrantLock();
    /** Serialises the whole background check (fetch + notify-record). */
    private static final ReentrantLock BACKGROUND_LOCK = new ReentrantLock();
    private static final long DOWNLOAD_DEADLINE_MS = 20L * 60_000L;
    private static final long FETCH_DEADLINE_MS = 30_000L;

    public static final class Release {
        public String tag = "", name = "", body = "", pageUrl = "";
        public String apkName = "", apkUrl = "";
        public long apkSize = 0;
        public boolean hasApk() { return !apkUrl.isEmpty(); }
        public String version() { return tag.replaceFirst("^[vV]", ""); }
        /** SHA-256 labelled for this exact APK filename, or "". */
        public String sha256() { return Logic.extractSha256(body, apkName); }
        public boolean hasTiedSha() { return !sha256().isEmpty(); }
    }

    public interface Progress { void onProgress(long done, long total); }

    /** One token per download: cancelling an old download can never
     *  cancel (or be mistaken for) a newer one. */
    public static final class DownloadToken {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        // Live connection for this download, so cancel() can break a
        // blocking connect/read immediately instead of waiting out
        // the socket timeout while DOWNLOAD_LOCK is held.
        private final java.util.concurrent.atomic.AtomicReference<HttpURLConnection>
                activeConn = new java.util.concurrent.atomic.AtomicReference<>();
        public void cancel() {
            cancelled.set(true);
            HttpURLConnection c = activeConn.get();
            if (c != null) {
                try { c.disconnect(); } catch (Exception ignored) { }
            }
        }
        public boolean isCancelled() { return cancelled.get(); }
        void register(HttpURLConnection c) { activeConn.set(c); }
        void unregister(HttpURLConnection c) {
            activeConn.compareAndSet(c, null);
        }
    }

    /** Connect phase (DNS + TCP + TLS + response headers) on a daemon
     *  thread under a hard deadline. HttpURLConnection's connect
     *  timeout does NOT bound DNS resolution, so a hung resolver
     *  previously held FETCH_LOCK/DOWNLOAD_LOCK indefinitely and every
     *  later check/download queued behind it forever. On deadline or
     *  cancel the connection is disconnected and the worker marked
     *  abandoned: if it ever returns it disconnects and discards the
     *  result, so it can never write cache/.part state late. The
     *  caller (and its lock) is released at the deadline regardless.
     *  Returns the response code, or null on deadline/cancel. */
    private static Integer responseCodeTimed(HttpURLConnection conn,
            long timeoutMs, DownloadToken token) throws Exception {
        final java.util.concurrent.atomic.AtomicReference<Integer> result =
                new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.atomic.AtomicReference<Exception> error =
                new java.util.concurrent.atomic.AtomicReference<>();
        final AtomicBoolean abandoned = new AtomicBoolean(false);
        Thread t = new Thread(() -> {
            try {
                int code = conn.getResponseCode();
                if (abandoned.get()) {
                    try { conn.disconnect(); } catch (Exception ignored) { }
                } else result.set(code);
            } catch (Throwable e) {
                if (abandoned.get()) {
                    try { conn.disconnect(); } catch (Exception ignored) { }
                } else {
                    error.set(e instanceof Exception ? (Exception) e
                            : new java.io.IOException(
                                    "connect failed: "
                                    + e.getClass().getSimpleName()));
                }
            }
        }, "update-connect");
        t.setDaemon(true);
        t.start();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true) {
            if (result.get() != null) return result.get();
            if (error.get() != null) throw error.get();
            if (!t.isAlive()) return result.get(); // died: result or null
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0 || (token != null && token.isCancelled())) {
                abandoned.set(true);
                try { conn.disconnect(); } catch (Exception ignored) { }
                t.interrupt();
                return null;
            }
            try { t.join(Math.min(250L, remaining)); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                abandoned.set(true);
                try { conn.disconnect(); } catch (Exception ignored) { }
                return null;
            }
        }
    }
    public static DownloadToken newDownloadToken() { return new DownloadToken(); }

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

    /** Stable per-install token for internal MainActivity intents.
     *  Other apps cannot guess it, so forged connect/show_update
     *  extras are ignored; our notification/shortcut intents carry it. */
    public static String intentToken(Context c) {
        SharedPreferences p = prefs(c);
        String t = p.getString("intent_token", "");
        if (t == null || t.length() < 32) {
            byte[] b = new byte[24];
            new SecureRandom().nextBytes(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format("%02x", x));
            t = sb.toString();
            p.edit().putString("intent_token", t).commit();
        }
        return t;
    }
    public static boolean tokenOk(Context c, Intent intent) {
        return intent != null && Logic.tokenMatches(intentToken(c),
                intent.getStringExtra(EXTRA_TOKEN));
    }

    /** Blocking fetch; call off the main thread. Null on any failure.
     *  A successful fetch caches the whole release so the next launch
     *  can evaluate/show the box with no network. The JSON body is
     *  size-capped and deadline-bounded; an oversize/unknown-size or
     *  non-GitHub-HTTPS APK asset is dropped (release page remains). */
    public static Release fetch(Context c) {
        FETCH_LOCK.lock();
        try {
            return fetchLocked(c);
        } finally {
            FETCH_LOCK.unlock();
        }
    }
    private static Release fetchLocked(Context c) {
        HttpURLConnection conn = null;
        long fetchStartMs = System.currentTimeMillis();
        try {
            conn = (HttpURLConnection) new URL(LATEST_URL).openConnection();
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent", "AegisVPN/" + MainActivity.VERSION);
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setInstanceFollowRedirects(false);
            // DNS/connect/headers under a hard deadline (see
            // responseCodeTimed): FETCH_LOCK is never held by a hung
            // resolver. Body gets only the remaining overall budget.
            Integer code = responseCodeTimed(conn, 12_000L, null);
            if (code == null || code != 200) return null;
            long declared = conn.getContentLengthLong();
            if (declared > Logic.MAX_UPDATE_JSON_BYTES) return null;
            long remainingMs = FETCH_DEADLINE_MS
                    - (System.currentTimeMillis() - fetchStartMs);
            if (remainingMs <= 0) return null;
            String json;
            try (InputStream in = conn.getInputStream()) {
                json = Logic.readBoundedUtf8(in,
                        Logic.MAX_UPDATE_JSON_BYTES, remainingMs);
            }
            JSONObject o = new JSONObject(json);
            Release rel = new Release();
            rel.tag = cap(o.optString("tag_name", ""), 64);
            rel.name = cap(o.optString("name", rel.tag), 256);
            rel.body = cap(o.optString("body", ""), 256 * 1024);
            rel.pageUrl = cap(o.optString("html_url", ""), 2048);
            if (!Logic.isAllowedUpdateUrl(rel.pageUrl)) rel.pageUrl = "";
            JSONArray assets = o.optJSONArray("assets");
            if (assets != null) {
                int count = Math.min(assets.length(), 100);
                String[] names = new String[count];
                for (int i = 0; i < count; i++)
                    names[i] = assets.optJSONObject(i) == null ? ""
                            : assets.optJSONObject(i).optString("name", "");
                int pick = Logic.pickApkAsset(names);
                if (pick >= 0) {
                    JSONObject a = assets.optJSONObject(pick);
                    String apkName = cap(a.optString("name", ""), 256);
                    String apkUrl = cap(a.optString("browser_download_url", ""), 2048);
                    long apkSize = a.optLong("size", 0);
                    // Fail closed: only a bounded-size APK on GitHub
                    // HTTPS with a real .apk name is downloadable.
                    if (Logic.isApkFileName(apkName)
                            && Logic.isAllowedUpdateUrl(apkUrl)
                            && Logic.updateApkSizeOk(apkSize)) {
                        rel.apkName = apkName;
                        rel.apkUrl = apkUrl;
                        rel.apkSize = apkSize;
                    }
                }
            }
            prefs(c).edit()
                    .putLong("update_last_check_ms", System.currentTimeMillis())
                    .putString("update_cached_tag", rel.tag)
                    .putString("update_cached_name", rel.name)
                    .putString("update_cached_body", rel.body)
                    .putString("update_cached_page", rel.pageUrl)
                    .putString("update_cached_apk_name", rel.apkName)
                    .putString("update_cached_apk_url", rel.apkUrl)
                    .putLong("update_cached_apk_size", rel.apkSize)
                    .apply();
            return rel;
        } catch (Exception e) {
            return null; // offline/failure: silent, next check retries
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
    private static String cap(String v, int max) {
        if (v == null) return "";
        return v.length() <= max ? v : v.substring(0, max);
    }

    /** Last fetched release from cache, or null if none was ever cached.
     *  Old installs cached only the tag: then apk fields are empty and
     *  the box offers the release page instead of a download. */
    public static Release cachedRelease(Context c) {
        SharedPreferences p = prefs(c);
        String tag = p.getString("update_cached_tag", "");
        if (tag == null || tag.isEmpty()) return null;
        Release rel = new Release();
        rel.tag = tag;
        rel.name = p.getString("update_cached_name", tag);
        rel.body = p.getString("update_cached_body", "");
        rel.pageUrl = p.getString("update_cached_page", "");
        rel.apkName = p.getString("update_cached_apk_name", "");
        rel.apkUrl = p.getString("update_cached_apk_url", "");
        rel.apkSize = p.getLong("update_cached_apk_size", 0);
        if (!Logic.isApkFileName(rel.apkName)
                || !Logic.isAllowedUpdateUrl(rel.apkUrl)
                || !Logic.updateApkSizeOk(rel.apkSize)) {
            rel.apkName = ""; rel.apkUrl = ""; rel.apkSize = 0;
        }
        if (!Logic.isAllowedUpdateUrl(rel.pageUrl)) rel.pageUrl = "";
        return rel;
    }

    public static long lastCheckMs(Context c) {
        return prefs(c).getLong("update_last_check_ms", 0);
    }
    public static String boxShownTag(Context c) {
        return prefs(c).getString("update_box_shown_tag", "");
    }
    public static long boxShownMs(Context c) {
        return prefs(c).getLong("update_box_shown_ms", 0);
    }
    public static void recordBoxShown(Context c, String tag) {
        prefs(c).edit().putString("update_box_shown_tag", tag == null ? "" : tag)
                .putLong("update_box_shown_ms", System.currentTimeMillis())
                .apply();
    }

    /** Daily background check: inexact WAKEUP alarm (fires even if the
     *  phone is asleep, batched by Android). The next due time is
     *  preserved across re-scheduling — calling this on every launch,
     *  boot and toggle must not push the check a day into the future
     *  each time. First ever run ~15 min after scheduling so a fresh
     *  publish reaches phones the same day. */
    public static void schedule(Context c) {
        if (!notificationsOn(c)) return;
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        long now = System.currentTimeMillis();
        long due = Logic.nextUpdateAlarmDueMs(
                prefs(c).getLong("update_alarm_due_ms", 0), now);
        prefs(c).edit().putLong("update_alarm_due_ms", due).apply();
        long trigger = SystemClock.elapsedRealtime() + Math.max(0, due - now);
        try {
            am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    trigger, AlarmManager.INTERVAL_DAY, pendingIntent(c));
        } catch (Exception ignored) { }
    }
    public static void cancelSchedule(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am != null) am.cancel(pendingIntent(c));
        prefs(c).edit().remove("update_alarm_due_ms").apply();
    }
    private static PendingIntent pendingIntent(Context c) {
        Intent i = new Intent(c, UpdateReceiver.class)
                .setAction("com.shahriar.vpn.UPDATE_CHECK");
        return PendingIntent.getBroadcast(c, 21, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Background result: notify at most once per version per day. */
    public static void backgroundCheck(Context c) {
        BACKGROUND_LOCK.lock();
        try {
            backgroundCheckLocked(c);
        } finally {
            BACKGROUND_LOCK.unlock();
        }
    }
    private static void backgroundCheckLocked(Context c) {
        // Cadence advances even on fetch failure, so schedule() calls
        // preserve tomorrow's due time instead of re-firing soon.
        prefs(c).edit().putLong("update_alarm_due_ms",
                System.currentTimeMillis() + AlarmManager.INTERVAL_DAY).apply();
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
                .putExtra("show_update", true)
                .putExtra(EXTRA_TOKEN, intentToken(c));
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(c, CHANNEL)
                : new Notification.Builder(c);
        String text = "Aegis VPN " + rel.tag + " is available"
                + (rel.apkSize > 0 ? " (" + Logic.formatUpdateBytes(rel.apkSize) + ")" : "")
                + " — tap to update.";
        b.setSmallIcon(R.drawable.ic_notification)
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
        if (name.length() > 128) name = name.substring(0, 124) + ".apk";
        if (!Logic.isApkFileName(name)) name = "AegisVPN-update.apk";
        return new File(updateDir(c), name);
    }

    /** Blocking download with progress. Fail closed: without a SHA-256
     *  labelled for the exact APK filename in the release notes the
     *  download does not start (the box warns about this). Verifies
     *  size + hash before returning the file; null on failure/cancel
     *  (check token.isCancelled() to tell them apart). */
    public static java.io.File download(Context c, Release rel,
            Progress progress, DownloadToken token) {
        if (rel == null || !rel.hasApk() || !rel.hasTiedSha()
                || !Logic.isApkFileName(rel.apkName)
                || !Logic.isAllowedUpdateUrl(rel.apkUrl)
                || !Logic.updateApkSizeOk(rel.apkSize)) return null;
        DownloadToken t = token == null ? newDownloadToken() : token;
        // Cancel-aware lock wait: a queued download whose user tapped
        // Cancel must not sit uninterruptibly behind the running one.
        try {
            while (!DOWNLOAD_LOCK.tryLock(250,
                    java.util.concurrent.TimeUnit.MILLISECONDS)) {
                if (t.isCancelled()) return null;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
        try {
            for (int attempt = 0; attempt < 2; attempt++) {
                if (t.isCancelled()) return null;
                java.io.File f = downloadOnce(c, rel, progress, t);
                if (f != null) {
                    // Persist before returning: if the process dies at
                    // the permission/installer step, the verified APK
                    // is still findable (pendingInstallFile).
                    savePendingInstall(c, rel, f);
                    return f;
                }
                if (t.isCancelled()) return null;
                try { Thread.sleep(1200); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
            return null;
        } finally {
            DOWNLOAD_LOCK.unlock();
        }
    }

    private static File metaFile(File tmp) {
        return new File(tmp.getParent(), tmp.getName() + ".meta");
    }
    private static Properties readMeta(File tmp) {
        Properties p = new Properties();
        File m = metaFile(tmp);
        if (m.exists() && m.length() <= 16 * 1024) {
            try (InputStream in = new FileInputStream(m)) { p.load(in); }
            catch (Exception ignored) { }
        }
        return p;
    }
    private static void writeMeta(File tmp, Release rel, String etag) {
        Properties p = new Properties();
        p.setProperty("tag", cap(rel.tag, 64));
        p.setProperty("url", cap(rel.apkUrl, 2048));
        p.setProperty("etag", cap(etag == null ? "" : etag, 512));
        p.setProperty("size", String.valueOf(rel.apkSize));
        try (FileOutputStream out = new FileOutputStream(metaFile(tmp))) {
            p.store(out, "aegis update part identity");
        } catch (Exception ignored) { }
    }
    private static void deletePart(File tmp) {
        if (tmp.exists()) tmp.delete();
        File m = metaFile(tmp);
        if (m.exists()) m.delete();
    }

    private static File downloadOnce(Context c, Release rel, Progress progress,
                                     DownloadToken token) {
        File out = apkFile(c, rel);
        if (out.exists() && rel.apkSize > 0 && out.length() == rel.apkSize
                && hashOk(out, rel)) {
            if (progress != null) progress.onProgress(out.length(), out.length());
            return out;
        }
        File tmp = new File(out.getParent(), out.getName() + ".part");
        Properties meta = readMeta(tmp);
        long storedSize;
        try { storedSize = Long.parseLong(meta.getProperty("size", "-1")); }
        catch (Exception e) { storedSize = -1; }
        boolean identity = Logic.partIdentityMatches(
                meta.getProperty("tag"), meta.getProperty("url"),
                meta.getProperty("etag"), storedSize,
                rel.tag, rel.apkUrl, "", rel.apkSize);
        int action = Logic.partAction(tmp.exists() ? tmp.length() : 0,
                rel.apkSize, identity);
        if (action == Logic.PART_VERIFY_COMPLETE) {
            // Already fully downloaded earlier: verify + rename instead
            // of discarding and downloading the whole APK again.
            if (hashOk(tmp, rel)) {
                if (progress != null)
                    progress.onProgress(tmp.length(), tmp.length());
                if (out.exists()) out.delete();
                if (tmp.renameTo(out)) {
                    File m = metaFile(tmp);
                    if (m.exists()) m.delete();
                    return out;
                }
                return null;
            }
            deletePart(tmp); // complete but corrupt/wrong: start clean
            action = Logic.PART_FRESH;
        }
        long offset = action == Logic.PART_RESUME ? tmp.length() : 0;
        if (action == Logic.PART_FRESH && tmp.exists()) deletePart(tmp);
        String knownEtag = identity ? meta.getProperty("etag", "") : "";
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(rel.apkUrl).openConnection();
            token.register(conn); // cancel() disconnects this socket
            conn.setRequestProperty("User-Agent", "AegisVPN/" + MainActivity.VERSION);
            if (offset > 0) {
                conn.setRequestProperty("Range", "bytes=" + offset + "-");
                if (!knownEtag.isEmpty())
                    conn.setRequestProperty("If-Range", knownEtag);
            }
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(true);
            // DNS/connect/redirects/headers under a hard deadline and
            // the cancel token: neither a hung resolver nor a Cancel
            // tap can hold DOWNLOAD_LOCK indefinitely.
            Integer codeObj = responseCodeTimed(conn, 15_000L, token);
            if (codeObj == null) return null; // deadline or cancelled
            int code = codeObj;
            if (code / 100 != 2) { conn.disconnect(); return null; }
            boolean append = offset > 0 && code == 206;
            if (append && !Logic.contentRangeOk(
                    conn.getHeaderField("Content-Range"), offset, rel.apkSize)) {
                // Server resumed at the wrong place: the spliced file
                // would be corrupt. Discard; the retry starts fresh.
                deletePart(tmp);
                return null;
            }
            if (!append) offset = 0;
            // Declared length must match exactly what remains; a
            // server promising more/less than the release size is
            // never spliced into the .part.
            long declaredLen = conn.getContentLengthLong();
            if (declaredLen > Logic.MAX_UPDATE_APK_BYTES
                    || (declaredLen >= 0
                        && declaredLen != rel.apkSize - offset)) {
                conn.disconnect();
                deletePart(tmp);
                return null;
            }
            String etag = conn.getHeaderField("ETag");
            if (append && !knownEtag.isEmpty() && etag != null
                    && !etag.isEmpty() && !etag.equals(knownEtag)) {
                deletePart(tmp); // asset changed under us: never splice
                return null;
            }
            // Bind the part to this asset BEFORE writing bytes, so an
            // interrupted download resumes only against the same file.
            writeMeta(tmp, rel, etag != null && !etag.isEmpty()
                    ? etag : knownEtag);
            long total = rel.apkSize;
            long done = offset;
            long deadline = System.currentTimeMillis() + DOWNLOAD_DEADLINE_MS;
            if (progress != null && done > 0) progress.onProgress(done, total);
            try (InputStream in = conn.getInputStream();
                 FileOutputStream fos = new FileOutputStream(tmp, append)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (token.isCancelled()) return null; // .part kept
                    done += n;
                    if (done > total || done > Logic.MAX_UPDATE_APK_BYTES) {
                        // Oversize stream: corrupt/hostile, never kept.
                        fos.close();
                        deletePart(tmp);
                        return null;
                    }
                    if (System.currentTimeMillis() > deadline)
                        return null; // slow-drip: .part kept for resume
                    fos.write(buf, 0, n);
                    if (progress != null) progress.onProgress(done, total);
                }
            } finally {
                conn.disconnect();
            }
            if (token.isCancelled()) return null;
            if (rel.apkSize > 0 && tmp.length() != rel.apkSize) return null;
            if (!hashOk(tmp, rel)) { deletePart(tmp); return null; }
            if (out.exists()) out.delete();
            if (!tmp.renameTo(out)) return null;
            File m = metaFile(tmp);
            if (m.exists()) m.delete();
            return out;
        } catch (Exception e) {
            return null; // .part kept: next attempt resumes, not restarts
        } finally {
            if (conn != null) token.unregister(conn);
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
    public static String pendingFrom(Context c) {
        return prefs(c).getString("pending_update_from", "");
    }
    public static String pendingTo(Context c) {
        return prefs(c).getString("pending_update_to", "");
    }
    public static long pendingMs(Context c) {
        return prefs(c).getLong("pending_update_ms", 0);
    }
    /** Clears ALL pending keys together, restore_tab included, so no
     *  stale tab can hijack a later cold launch. */
    public static void clearPendingState(Context c) {
        // commit(), not apply(): process death right after clearing
        // must not resurrect a stale restore_tab on next launch.
        prefs(c).edit().remove("pending_update_from")
                .remove("pending_update_to").remove("pending_update_ms")
                .remove("restore_tab").commit();
    }
    // ---- pending install: verified download survives process death ----
    /** Persist a verified download (called by download() itself).
     *  commit() so death at the permission/installer step keeps it. */
    public static void savePendingInstall(Context c, Release rel, File apk) {
        if (rel == null || apk == null) return;
        prefs(c).edit()
                .putString("pending_install_tag", cap(rel.tag, 64))
                .putString("pending_install_name", cap(rel.name, 256))
                .putString("pending_install_body", cap(rel.body, 256 * 1024))
                .putString("pending_install_page", cap(rel.pageUrl, 2048))
                .putString("pending_install_apk_name", cap(rel.apkName, 256))
                .putString("pending_install_apk_url", cap(rel.apkUrl, 2048))
                .putLong("pending_install_apk_size", rel.apkSize)
                .putString("pending_install_file", apk.getName())
                .putLong("pending_install_ms", System.currentTimeMillis())
                .commit();
    }
    /** Release of the persisted pending install, or null if none /
     *  stale (>7 days) / no longer valid. Does not verify the file;
     *  use pendingInstallFile() for the installable file. */
    public static Release pendingInstallRelease(Context c) {
        SharedPreferences p = prefs(c);
        String tag = p.getString("pending_install_tag", "");
        long ms = p.getLong("pending_install_ms", 0);
        if (tag == null || tag.isEmpty() || ms <= 0
                || System.currentTimeMillis() - ms > 7L * 24 * 3600_000L)
            return null;
        Release rel = new Release();
        rel.tag = tag;
        rel.name = p.getString("pending_install_name", tag);
        rel.body = p.getString("pending_install_body", "");
        rel.pageUrl = p.getString("pending_install_page", "");
        rel.apkName = p.getString("pending_install_apk_name", "");
        rel.apkUrl = p.getString("pending_install_apk_url", "");
        rel.apkSize = p.getLong("pending_install_apk_size", 0);
        if (!Logic.isApkFileName(rel.apkName)
                || !Logic.isAllowedUpdateUrl(rel.apkUrl)
                || !Logic.updateApkSizeOk(rel.apkSize)
                || !rel.hasTiedSha()) return null;
        return rel;
    }
    /** The persisted verified APK file, re-verified (size + strict
     *  SHA-256) on every read; null if missing/stale/corrupt — a
     *  corrupt record is cleared so it cannot loop forever. */
    public static File pendingInstallFile(Context c) {
        Release rel = pendingInstallRelease(c);
        if (rel == null) return null;
        String name = prefs(c).getString("pending_install_file", "");
        if (name == null || !Logic.isApkFileName(name)
                || !name.equals(apkFile(c, rel).getName())) {
            clearPendingInstall(c);
            return null;
        }
        File f = new File(updateDir(c), name);
        if (!f.exists() || f.length() != rel.apkSize || !hashOk(f, rel)) {
            clearPendingInstall(c);
            return null;
        }
        return f;
    }
    public static void clearPendingInstall(Context c) {
        SharedPreferences.Editor e = prefs(c).edit();
        for (String k : new String[]{"pending_install_tag",
                "pending_install_name", "pending_install_body",
                "pending_install_page", "pending_install_apk_name",
                "pending_install_apk_url", "pending_install_apk_size",
                "pending_install_file", "pending_install_ms"})
            e.remove(k);
        e.commit();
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
        clearPendingInstall(c); // installed: record has done its job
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
                .putExtra("just_updated", true)
                .putExtra(EXTRA_TOKEN, intentToken(c));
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
            b.setSmallIcon(R.drawable.ic_notification)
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
        String want = rel.sha256();
        if (!Logic.isSha256Hex(want)) return false; // fail closed
        if (f == null || !f.exists()
                || f.length() > Logic.MAX_UPDATE_APK_BYTES) return false;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (InputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : md.digest()) hex.append(String.format("%02x", b));
            return Logic.sha256Matches(want, hex.toString());
        } catch (Exception e) {
            return false;
        }
    }

    /** Open the system installer for a downloaded APK (own provider URI). */
    public static Intent installIntent(Context c, File apk) {
        if (apk == null || !apk.exists() || !Logic.isApkFileName(apk.getName()))
            throw new IllegalArgumentException("no verified update APK");
        try {
            String dir = updateDir(c).getCanonicalPath();
            if (!dir.equals(apk.getCanonicalFile().getParent()))
                throw new IllegalArgumentException("update APK outside update dir");
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("update APK path unreadable");
        }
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
