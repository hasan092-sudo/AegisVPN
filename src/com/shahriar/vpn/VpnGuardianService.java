package com.shahriar.vpn;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

/**
 * Foreground guardian: keeps the app process (and therefore the watchdog
 * thread that recovers a dropped tunnel) alive after the user swipes the
 * app away from Recents. Without this, swipe-away on aggressive OEM
 * battery managers (iQOO/vivo) killed the watchdog, so a dropped tunnel
 * stayed broken/blocked until the app was reopened.
 *
 * Started only while the user wants the VPN connected (incl. pause);
 * stopped on explicit Disconnect/restore. onTaskRemoved re-arms itself
 * and asks the controller to verify/recover the tunnel.
 */
public final class VpnGuardianService extends Service {
    public static final String ACTION_START = "com.shahriar.vpn.GUARDIAN_START";
    public static final String ACTION_STOP = "com.shahriar.vpn.GUARDIAN_STOP";
    private static volatile boolean running = false;

    public static boolean isRunning() { return running; }

    public static void start(Context ctx) {
        Intent i = new Intent(ctx, VpnGuardianService.class).setAction(ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Exception e) {
            AppLog.log(ctx, "Guardian start failed: " + e.getClass().getSimpleName());
        }
    }

    public static void stop(Context ctx) {
        try {
            ctx.startService(new Intent(ctx, VpnGuardianService.class)
                    .setAction(ACTION_STOP));
        } catch (Exception ignored) { }
        try { ctx.stopService(new Intent(ctx, VpnGuardianService.class)); }
        catch (Exception ignored) { }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            running = false;
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!getSharedPreferences("shahriar_vpn", MODE_PRIVATE)
                .getBoolean("desired_connected", false)
                && !getSharedPreferences("shahriar_vpn", MODE_PRIVATE)
                .getBoolean("start_on_boot", false)) {
            running = false; stopSelf(); return START_NOT_STICKY;
        }
        running = true;
        try { startForeground(11, notification()); }
        catch (Exception e) {
            AppLog.log(this, "Guardian could not start foreground: "
                    + e.getClass().getSimpleName());
            // Android 14/15 FGS start restrictions: fail soft, never crash
            // the process (that would kill the tunnel too).
            running = false; stopSelf(); return START_NOT_STICKY;
        }
        // Creating the controller starts the watchdog + recovery check.
        VpnController.get(this).onGuardianStarted();
        return START_STICKY;
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        // User swiped the app away: stay alive, verify tunnel health now.
        boolean desired = getSharedPreferences("shahriar_vpn", MODE_PRIVATE)
                .getBoolean("desired_connected", false);
        if (desired) {
            AppLog.log(this, "App swiped away — guardian keeping VPN alive");
            start(this);
            VpnController.get(this).recoverIfNeeded("swipe-away");
        } else {
            running = false;
            stopForeground(true);
            stopSelf();
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override public void onDestroy() {
        running = false;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private Notification notification() {
        String ch = "vpn_guardian";
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null && nm.getNotificationChannel(ch) == null)
                nm.createNotificationChannel(new NotificationChannel(
                        ch, "VPN protection", NotificationManager.IMPORTANCE_LOW));
        }
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, ch) : new Notification.Builder(this);
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Intent dis = new Intent(this, Notify.ActionReceiver.class)
                .setAction(Notify.ACTION_DISCONNECT);
        return nb.setContentTitle("Shahriar VPN — protecting your connection")
                .setContentText("Keeping the VPN connected in the background. "
                        + "Tap Disconnect to restore normal internet.")
                .setSmallIcon(R.mipmap.ic_launcher)
                .setOngoing(true)
                .setContentIntent(PendingIntent.getActivity(this, 30, open,
                        PendingIntent.FLAG_UPDATE_CURRENT
                                | PendingIntent.FLAG_IMMUTABLE))
                .addAction(new Notification.Action.Builder(null,
                        "Disconnect — restore internet",
                        PendingIntent.getBroadcast(this, 31, dis,
                                PendingIntent.FLAG_UPDATE_CURRENT
                                        | PendingIntent.FLAG_IMMUTABLE)).build())
                .build();
    }
}
