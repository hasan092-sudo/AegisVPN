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
    private final android.os.Handler handler =
            new android.os.Handler(android.os.Looper.getMainLooper());

    public static void sync(Context ctx) {
        Intent i = new Intent(ctx, WifiMonitorService.class);
        try {
            if (new AppSettings(ctx).autoWifi()) {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
                else ctx.startService(i);
            } else {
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

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!new AppSettings(this).autoWifi()) { stopSelf(); return START_NOT_STICKY; }
        try { startForeground(9, notification()); }
        catch (Exception e) {
            AppLog.log(this, "Wi-Fi monitor could not start: "
                    + e.getClass().getSimpleName());
            stopSelf(); return START_NOT_STICKY;
        }
        if (callback == null) {
            ConnectivityManager cm = (ConnectivityManager)
                    getSystemService(Context.CONNECTIVITY_SERVICE);
            callback = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) { evaluate(); }
                @Override public void onCapabilitiesChanged(Network network,
                        NetworkCapabilities caps) { evaluate(); }
                @Override public void onLost(Network network) {
                    lastSsid = null;
                    VpnController ctl = VpnController.get(WifiMonitorService.this);
                    android.content.SharedPreferences pr =
                            getSharedPreferences("shahriar_vpn", MODE_PRIVATE);
                    if (ctl.isTrustedPause()
                            && pr.getBoolean("desired_connected", false)
                            && pr.getLong("pause_until", 0) <= System.currentTimeMillis()) {
                        AppLog.log(WifiMonitorService.this,
                                "Left trusted Wi-Fi — resuming VPN");
                        ctl.resumeNow();
                    }
                }
            };
            try {
                cm.registerNetworkCallback(new NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback);
            } catch (Exception ignored) { }
        }
        evaluate();
        return START_STICKY;
    }

    private synchronized void evaluate() {
        AppSettings settings = new AppSettings(this);
        boolean alwaysList = !settings.alwaysSsids().isEmpty();
        if (!settings.autoWifi() && !alwaysList) return;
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
        // Never fight a timed pause the user chose.
        if (getSharedPreferences("shahriar_vpn", MODE_PRIVATE)
                .getLong("pause_until", 0) > now) return;
        String ssid = currentSsid(this);
        String key = ssid == null ? "<unknown>" : ssid;
        if (key.equals(lastSsid)) return;
        lastSsid = key;
        VpnController ctl = VpnController.get(this);
        boolean always = Logic.isTrustedSsid(ssid, settings.alwaysSsids());
        boolean trusted = !always
                && Logic.isTrustedSsid(ssid, settings.trustedSsids());
        if (trusted) {
            if (ctl.isTunnelUp()) {
                AppLog.log(this, "Trusted Wi-Fi — pausing VPN");
                ctl.pauseForTrustedWifi();
            }
        } else {
            if (!settings.autoWifi() && !always) return;
            boolean explicitlyOff = getSharedPreferences("shahriar_vpn", MODE_PRIVATE)
                    .getBoolean("kill_suspended", false)
                    && !getSharedPreferences("shahriar_vpn", MODE_PRIVATE)
                    .getBoolean("desired_connected", false);
            if (explicitlyOff) {
                // User tapped Disconnect-restore: auto Wi-Fi must not
                // silently reconnect behind their back.
                return;
            }
            if (!ctl.isTunnelUp() && VpnService.prepare(this) == null) {
                ProfileStore store = new ProfileStore(this);
                ProfileStore.Profile p = store.byId(store.activeId());
                if (p != null) {
                    AppLog.log(this, always ? "Always-protect Wi-Fi — auto-connecting"
                            : "Untrusted Wi-Fi — auto-connecting");
                    ctl.connect(p);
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
                .setSmallIcon(R.mipmap.ic_launcher)
                .setOngoing(true)
                .setContentIntent(android.app.PendingIntent.getActivity(this, 40,
                        new Intent(this, MainActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT
                                | android.app.PendingIntent.FLAG_IMMUTABLE))
                .build();
    }

    @Override public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null && callback != null) cm.unregisterNetworkCallback(callback);
        } catch (Exception ignored) { }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
