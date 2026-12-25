package com.shahriar.vpn;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.VpnService;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;

/**
 * Auto-connect on untrusted Wi-Fi, pause on trusted Wi-Fi.
 * Reading the SSID needs location permission on modern Android; without it
 * the SSID is unknown and we treat the network as untrusted (fail-safe:
 * VPN connects rather than staying off).
 */
public final class WifiMonitorService extends Service {
    private ConnectivityManager.NetworkCallback callback;
    private String lastSsid = null;
    private long lastEvalMs = 0;
    private boolean retryPending = false;
    private int registerAttempts = 0;
    private static volatile boolean running = false;
    public static boolean isRunning() { return running; }
    private final android.os.Handler handler =
            new android.os.Handler(android.os.Looper.getMainLooper());

    public static void sync(Context ctx) {
        Intent i = new Intent(ctx, WifiMonitorService.class);
        try {
            AppSettings settings = new AppSettings(ctx);
            // Always-protect list alone (auto-Wi-Fi off) still needs the
            // monitor, otherwise those SSIDs never trigger a connect.
            if (settings.autoWifi() || !settings.alwaysSsids().isEmpty()
                    || !settings.trustedSsids().isEmpty()) {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
                else ctx.startService(i);
            } else {
                // Monitor no longer needed (trusted list emptied etc.):
                // a trusted pause must not be stranded with nobody to
                // resume it. Timed pause is left alone.
                android.content.SharedPreferences pr = ctx
                        .getSharedPreferences("shahriar_vpn", Context.MODE_PRIVATE);
                if (pr.getBoolean("trusted_pause", false)
                        && pr.getBoolean("desired_connected", false)
                        && pr.getLong("pause_until", 0)
                                <= System.currentTimeMillis()) {
                    AppLog.log(ctx, "Wi-Fi monitor off — ending trusted pause");
                    VpnController.get(ctx).resumeNow();
                }
                ctx.stopService(i);
            }
        } catch (Exception e) {
            AppLog.log(ctx, "Wi-Fi monitor sync failed: "
                    + e.getClass().getSimpleName());
        }
    }

    public static String currentSsid(Context ctx) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return null;
            WifiInfo info = wm.getConnectionInfo();
            if (info == null) return null;
            String ssid = info.getSSID();
            if (ssid == null || ssid.contains("<unknown")) return null;
            String clean = ssid.replace("\"", "").trim();
            return clean.isEmpty() ? null : clean;
        } catch (Exception e) {
            return null;
        }
    }

    /** True only if a Wi-Fi network is actually present. Unknown SSID
     *  on mobile data (no Wi-Fi at all) must not auto-connect as if it
     *  were untrusted Wi-Fi. */
    public static boolean wifiPresent(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx
                    .getApplicationContext()
                    .getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities cap = cm.getNetworkCapabilities(n);
                if (cap != null && cap.hasTransport(
                        NetworkCapabilities.TRANSPORT_WIFI)) return true;
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // FGS contract: startForeground FIRST, then decide to stop.
        running = true;
        try { startForeground(9, notification()); }
        catch (Exception e) {
            AppLog.log(this, "Wi-Fi monitor could not start: "
                    + e.getClass().getSimpleName());
            running = false;
            stopSelf(); return START_NOT_STICKY;
        }
        AppSettings settings = new AppSettings(this);
        if (!settings.autoWifi() && settings.alwaysSsids().isEmpty()
                && settings.trustedSsids().isEmpty()) {
            running = false;
            stopForeground(true);
            stopSelf(); return START_NOT_STICKY;
        }
        if (callback == null) registerCallback();
        lastSsid = null; // settings may have changed for the same SSID
        lastEvalMs = 0;
        evaluate();
        return START_STICKY;
    }

    private void registerCallback() {
        ConnectivityManager cm = (ConnectivityManager)
                getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            AppLog.log(this, "Wi-Fi monitor: no ConnectivityManager");
            return;
        }
        callback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) { evaluate(); }
            @Override public void onCapabilitiesChanged(Network network,
                    NetworkCapabilities caps) { evaluate(); }
            @Override public void onLost(Network network) {
                // Check the CURRENT SSID first: losing some other network
                // while still on trusted Wi-Fi must not resume the VPN.
                AppSettings settings = new AppSettings(WifiMonitorService.this);
                String ssid = currentSsid(WifiMonitorService.this);
                if (Logic.isTrustedSsid(ssid, settings.trustedSsids())
                        && !Logic.isTrustedSsid(ssid, settings.alwaysSsids())) {
                    AppLog.log(WifiMonitorService.this,
                            "Network lost but still on trusted Wi-Fi — staying paused");
                    return;
                }
                lastSsid = null;
                lastEvalMs = 0;
                VpnController ctl = VpnController.get(WifiMonitorService.this);
                android.content.SharedPreferences pr =
                        getSharedPreferences("shahriar_vpn", MODE_PRIVATE);
                if (ctl.isTrustedPause()
                        && pr.getBoolean("desired_connected", false)
                        && pr.getLong("pause_until", 0) <= System.currentTimeMillis()) {
                    AppLog.log(WifiMonitorService.this,
                            "Left trusted Wi-Fi — resuming VPN");
                    ctl.resumeNow();
                } else {
                    // Wi-Fi lost to mobile data: auto-mobile transition
                    // is otherwise easily missed (default-network
                    // callback may fire before type settles).
                    handler.postDelayed(() -> ctl.evaluateAutoMobile(
                            "wifi-lost"), 1500);
                }
            }
        };
        try {
            cm.registerNetworkCallback(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback);
            registerAttempts = 0;
        } catch (Exception e) {
            AppLog.log(this, "Wi-Fi monitor callback registration failed: "
                    + e.getClass().getSimpleName());
            callback = null;
            if (++registerAttempts <= 3) {
                handler.postDelayed(this::registerCallback, 5000);
                AppLog.log(this, "Wi-Fi monitor registration retry scheduled");
            }
        }
    }

    private synchronized void evaluate() {
        AppSettings settings = new AppSettings(this);
        boolean alwaysList = !settings.alwaysSsids().isEmpty();
        boolean trustedList = !settings.trustedSsids().isEmpty();
        // Trusted-only (Auto-Wi-Fi off) must still work: previously
        // evaluate() returned here, so trusted pause never engaged and
        // an existing trusted pause never resumed on untrusted Wi-Fi.
        if (!settings.autoWifi() && !alwaysList && !trustedList) return;
        if (!wifiPresent(this)) {
            // Not on Wi-Fi at all (mobile/no network): unknown SSID is
            // not "untrusted Wi-Fi". Leaving trusted Wi-Fi is handled
            // by onLost/watchdog; do not auto-connect here.
            lastSsid = null;
            return;
        }
        // onCapabilitiesChanged fires in bursts; throttle hard.
        long now = System.currentTimeMillis();
        if (now - lastEvalMs < 5000) {
            // Burst-throttled: retry once after the window instead of
            // silently dropping this network change forever.
            if (!retryPending) {
                retryPending = true;
                handler.postDelayed(() -> { retryPending = false; evaluate(); }, 5100);
            }
            return;
        }
        lastEvalMs = now;
        // Never fight a timed pause the user chose; re-evaluate at
        // expiry (watchdog converts to trusted pause if still trusted).
        long pauseUntil = getSharedPreferences("shahriar_vpn", MODE_PRIVATE)
                .getLong("pause_until", 0);
        if (pauseUntil > now) {
            if (!retryPending) {
                retryPending = true;
                handler.postDelayed(() -> {
                    retryPending = false;
                    lastSsid = null; lastEvalMs = 0; evaluate();
                }, Math.min(pauseUntil - now + 600, 3600_000L));
            }
            return;
        }
        String ssid = currentSsid(this);
        // Dedupe key includes settings: editing trusted/always lists
        // for the current SSID must re-evaluate, not be deduped away.
        String key = (ssid == null ? "<unknown>" : ssid)
                + "|" + settings.autoWifi()
                + "|" + settings.trustedSsids().hashCode()
                + "|" + settings.alwaysSsids().hashCode();
        if (key.equals(lastSsid)) return;
        lastSsid = key;
        VpnController ctl = VpnController.get(this);
        boolean always = Logic.isTrustedSsid(ssid, settings.alwaysSsids());
        boolean trusted = !always
                && Logic.isTrustedSsid(ssid, settings.trustedSsids());
        android.content.SharedPreferences pr =
                getSharedPreferences("shahriar_vpn", MODE_PRIVATE);
        if (ssid == null || !ssid.equals(
                pr.getString("trusted_override_ssid", null)))
            pr.edit().remove("trusted_override_ssid").apply();
        if (trusted) {
            // Explicit resume/connect on this SSID wins until network
            // changes; otherwise evaluate would immediately re-pause.
            if (ssid != null && ssid.equals(
                    pr.getString("trusted_override_ssid", null))) return;
            // Pause even while connecting/desired-but-down: otherwise the
            // in-flight connect lands on trusted Wi-Fi and stays up
            // (evaluate race). Generation supersedes the connect.
            if (ctl.isTunnelUp() || ctl.isConnecting()
                    || pr.getBoolean("desired_connected", false)) {
                AppLog.log(this, "Trusted Wi-Fi — pausing VPN");
                ctl.pauseForTrustedWifi();
            }
        } else {
            // Left trusted Wi-Fi for an untrusted one: resume even when
            // Auto-Wi-Fi is off (trusted-only mode), else stuck paused.
            if (ctl.isTrustedPause()
                    && pr.getBoolean("desired_connected", false)) {
                AppLog.log(this, "Untrusted Wi-Fi — resuming from trusted pause");
                ctl.resumeNow();
                return;
            }
            if (!settings.autoWifi() && !always) return;
            boolean explicitlyOff = pr.getBoolean("auto_connect_suppressed", false)
                    || (pr.getBoolean("kill_suspended", false)
                            && !pr.getBoolean("desired_connected", false));
            if (explicitlyOff) {
                // User tapped Disconnect-restore (or kill-switch test):
                // auto Wi-Fi must not silently reconnect behind them.
                return;
            }
            if (ctl.isConnecting()) return;
            if (!ctl.isTunnelUp() && VpnService.prepare(this) == null) {
                ProfileStore store = new ProfileStore(this);
                ProfileStore.Profile p = store.byId(store.activeId());
                if (p != null) {
                    AppLog.log(this, always ? "Always-protect Wi-Fi — auto-connecting"
                            : "Untrusted Wi-Fi — auto-connecting");
                    ctl.connect(p);
                    // Re-evaluate after connect settles: SSID may have
                    // become readable / changed during connect, and a
                    // trusted network must then pause us.
                    handler.postDelayed(() -> {
                        lastSsid = null;
                        lastEvalMs = 0;
                        evaluate();
                    }, 8000);
                } else {
                    lastSsid = null; // retry when a profile exists
                }
            }
        }
    }

    private Notification notification() {
        String ch = "wifi_monitor";
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null && nm.getNotificationChannel(ch) == null)
                nm.createNotificationChannel(new NotificationChannel(
                        ch, "Auto Wi-Fi protection", NotificationManager.IMPORTANCE_LOW));
        }
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, ch) : new Notification.Builder(this);
        return nb.setContentTitle("Aegis VPN — Auto Wi-Fi protection")
                .setContentText("VPN auto-connects on untrusted Wi-Fi")
                .setSmallIcon(R.drawable.ic_notification)
                .setOngoing(true)
                .setContentIntent(android.app.PendingIntent.getActivity(this, 40,
                        new Intent(this, MainActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT
                                | android.app.PendingIntent.FLAG_IMMUTABLE))
                .build();
    }

    @Override public void onDestroy() {
        running = false;
        try { stopForeground(true); } catch (Exception ignored) { }
        handler.removeCallbacksAndMessages(null);
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null && callback != null) cm.unregisterNetworkCallback(callback);
        } catch (Exception e) {
            AppLog.log(this, "Wi-Fi monitor unregister failed: "
                    + e.getClass().getSimpleName());
        }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
