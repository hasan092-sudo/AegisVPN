package com.shahriar.vpn;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import java.io.FileInputStream;
import java.io.IOException;

/**
 * Kill-switch blackhole: routes ALL traffic into a dead TUN interface and
 * discards it. While this runs, no app can reach the internet, so the real
 * IP can never leak. Stopped only by explicit user action in the app.
 */
public final class BlackholeService extends VpnService {
    public static final String ACTION_START = "com.shahriar.vpn.BLACKHOLE_START";
    public static final String ACTION_STOP = "com.shahriar.vpn.BLACKHOLE_STOP";
    private static volatile boolean running = false;
    private ParcelFileDescriptor tun;
    private Thread drainer;

    public static boolean isRunning() { return running; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopBlackhole();
            stopSelf();
            return START_NOT_STICKY;
        }
        android.content.SharedPreferences pr =
                getSharedPreferences("shahriar_vpn", MODE_PRIVATE);
        if (pr.getBoolean("kill_suspended", false)
                || !pr.getBoolean("killswitch", true)) {
            // Sticky restart after explicit restore: do not re-block.
            stopSelf(); return START_NOT_STICKY;
        }
        try { startForeground(7, notification()); }
        catch (Exception e) {
            pr.edit().putBoolean("kill_revoked", true).apply();
            AppLog.log(this, "Kill switch foreground start failed: "
                    + e.getClass().getSimpleName());
            stopSelf(); return START_NOT_STICKY;
        }
        if (tun == null) {
            try {
                Builder b = new Builder()
                        .setSession("Shahriar VPN Kill Switch")
                        .setMtu(1500)
                        .addAddress("10.255.0.2", 32)
                        .addRoute("0.0.0.0", 0)
                        .addDnsServer("1.1.1.1")
                        .setBlocking(true);
                try {
                    b.addAddress("fd00:255::2", 128).addRoute("::", 0);
                } catch (Exception e) {
                    AppLog.log(this, "Kill switch IPv6 route failed — "
                            + "IPv6 may not be blocked");
                }
                tun = b.establish();
            } catch (Exception e) {
                tun = null;
            }
            if (tun == null) {
                // Consent revoked / another VPN owns the slot: traffic is
                // NOT blocked. Never claim kill-switch protection falsely.
                running = false;
                getSharedPreferences("shahriar_vpn", MODE_PRIVATE).edit()
                        .putBoolean("kill_revoked", true).apply();
                AppLog.log(this, "Kill switch could NOT block traffic "
                        + "(VPN consent unavailable) — real IP may be visible");
                stopForeground(true);
                stopSelf();
                return START_NOT_STICKY;
            }
            if (tun != null) {
                running = true;
                final ParcelFileDescriptor fd = tun;
                drainer = new Thread(() -> {
                    byte[] buf = new byte[32767];
                    try (FileInputStream in = new FileInputStream(fd.getFileDescriptor())) {
                        while (in.read(buf) >= 0) { /* discard everything */ }
                    } catch (IOException ignored) { }
                }, "blackhole-drain");
                drainer.setDaemon(true);
                drainer.start();
            }
        }
        return START_STICKY;
    }

    private Notification notification() {
        String ch = "killswitch";
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null && nm.getNotificationChannel(ch) == null)
                nm.createNotificationChannel(new NotificationChannel(
                        ch, "Kill Switch", NotificationManager.IMPORTANCE_LOW));
        }
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, ch) : new Notification.Builder(this);
        String text = "Internet is blocked on purpose because the VPN is down, "
                + "so your real IP never leaks. Tap Reconnect, or Disconnect "
                + "to restore internet (your real IP will then be visible).";
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Intent rec = new Intent(this, Notify.ActionReceiver.class)
                .setAction(Notify.ACTION_RECONNECT);
        Intent dis = new Intent(this, Notify.ActionReceiver.class)
                .setAction(Notify.ACTION_DISCONNECT);
        return nb.setContentTitle("Shahriar VPN — Internet blocked by Kill Switch")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setSmallIcon(R.mipmap.ic_launcher)
                .setOngoing(true)
                .setContentIntent(PendingIntent.getActivity(this, 20, open,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE))
                .addAction(new Notification.Action.Builder(null, "Reconnect",
                        PendingIntent.getBroadcast(this, 21, rec,
                                PendingIntent.FLAG_UPDATE_CURRENT
                                        | PendingIntent.FLAG_IMMUTABLE)).build())
                .addAction(new Notification.Action.Builder(null,
                        "Disconnect — restore internet",
                        PendingIntent.getBroadcast(this, 22, dis,
                                PendingIntent.FLAG_UPDATE_CURRENT
                                        | PendingIntent.FLAG_IMMUTABLE)).build())
                .build();
    }

    private void stopBlackhole() {
        running = false;
        if (tun != null) {
            try { tun.close(); } catch (IOException ignored) { }
            tun = null;
        }
    }

    @Override public void onRevoke() {
        // System revoked VPN consent (e.g. another VPN took over). We cannot
        // block anymore; record it so the UI warns instead of silently leaking.
        getSharedPreferences("shahriar_vpn", MODE_PRIVATE).edit()
                .putBoolean("kill_revoked", true).apply();
        stopBlackhole();
        try { stopForeground(true); } catch (Exception ignored) { }
        stopSelf();
        super.onRevoke();
    }

    @Override public void onDestroy() {
        stopBlackhole();
        super.onDestroy();
    }
}
