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
    private static volatile VpnGuardianService instance = null;

    public static boolean isRunning() { return running; }

    /** Refresh the guardian's own FGS notification in place. It was
     *  built once in onStartCommand and went stale (e.g. "Connected"
     *  while blocked/paused) because Notify.update posts a different
     *  notification ID. Called by VpnController on state change only. */
    public static void refresh() {
        VpnGuardianService inst = instance;
        if (inst == null || !running) return;
        try {
            NotificationManager nm = (NotificationManager)
                    inst.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(11, inst.notification());
        } catch (Exception e) {
            AppLog.log(inst, "Guardian notification refresh failed: "
                    + e.getClass().getSimpleName());
        }
    }

    /** Guardian is needed while: VPN wanted (incl. timed/trusted
     *  pause), traffic blackholed (kill-switch test / drop), or
     *  start-on-boot not overridden by an explicit Disconnect-restore.
     *  Start-on-boot alone must not resurrect the guardian (and via
     *  recovery, the VPN) after the user explicitly disconnected. */
    static boolean needed(Context ctx) {
        android.content.SharedPreferences pr =
                ctx.getSharedPreferences("shahriar_vpn", Context.MODE_PRIVATE);
        if (pr.getBoolean("desired_connected", false)) return true;
        if (BlackholeService.isRunning()) return true;
        // Kill-switch-test drop: desired=false, automation suppressed,
        // but kill switch armed (not suspended) and about to block.
        // Marker first (authoritative), inference for pre-marker state.
        if (pr.getBoolean("kill_test_block", false)
                && !pr.getBoolean("kill_suspended", false)
                && pr.getBoolean("killswitch", true)) return true;
        if (!pr.contains("kill_test_block")
                && pr.getBoolean("auto_connect_suppressed", false)
                && !pr.getBoolean("kill_suspended", false)
                && pr.getBoolean("killswitch", true)) return true;
        boolean explicitOff = pr.getBoolean("auto_connect_suppressed", false)
                || (pr.getBoolean("kill_suspended", false)
                        && !pr.getBoolean("desired_connected", false));
        return pr.getBoolean("start_on_boot", false) && !explicitOff;
    }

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
        // stopService only: startService(ACTION_STOP) from background can
        // throw or revive a dead service just to kill it.
        running = false;
        try { ctx.stopService(new Intent(ctx, VpnGuardianService.class)); }
        catch (Exception e) {
            AppLog.log(ctx, "Guardian stop failed: "
                    + e.getClass().getSimpleName());
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // FGS contract: startForeground FIRST, then decide to stop.
        running = true;
        try { startForeground(11, notification()); }
        catch (Exception e) {
            AppLog.log(this, "Guardian could not start foreground: "
                    + e.getClass().getSimpleName());
            // Android 14/15 FGS start restrictions: fail soft, never crash
            // the process (that would kill the tunnel too).
            running = false; stopSelf(); return START_NOT_STICKY;
        }
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            running = false;
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        instance = this;
        if (!needed(this)) {
            running = false;
            stopForeground(true);
            stopSelf(); return START_NOT_STICKY;
        }
        // Creating the controller starts the watchdog + recovery check.
        VpnController.get(this).onGuardianStarted();
        return START_STICKY;
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        // User swiped the app away: stay alive, verify tunnel health now.
        // Keep guarding while paused/blocked too: swipe-away during a
        // kill-switch block or pause must not kill auto-resume/recovery.
        if (needed(this)) {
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
        if (instance == this) instance = null;
        try { stopForeground(true); } catch (Exception ignored) { }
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
        // Truthful text per actual state — never "protecting" while
        // paused, blocked or fail-open.
        Logic.UiState state;
        try { state = VpnController.get(this).uiState(); }
        catch (Exception e) { state = Logic.UiState.RECONNECTING; }
        String title, text;
        switch (state) {
            case CONNECTED:
                title = "Aegis VPN — Connected";
                text = "VPN tunnel is up. Tap Disconnect to restore "
                        + "normal internet (real IP will be visible).";
                break;
            case PAUSED:
                title = "Aegis VPN — Paused";
                text = "VPN is paused — your real IP is visible. "
                        + "Resume, or tap Disconnect.";
                break;
            case BLOCKED:
                title = "Aegis VPN — Blocked by Kill Switch";
                text = "Internet is blocked on purpose so your real IP "
                        + "never leaks. Reconnect, or tap Disconnect to "
                        + "restore internet.";
                break;
            case WARNING:
                title = "Aegis VPN — Kill Switch warning";
                text = "VPN is down and traffic is NOT blocked — your "
                        + "real IP may be visible. Reconnect now.";
                break;
            case OFF:
                title = "Aegis VPN — Off";
                text = "VPN is off — your real IP is visible.";
                break;
            default:
                title = "Aegis VPN — Reconnecting";
                text = "Reconnecting safely. Tap Disconnect to restore "
                        + "normal internet.";
                break;
        }
        nb.setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setSmallIcon(R.drawable.ic_notification)
                .setOngoing(true)
                .setContentIntent(PendingIntent.getActivity(this, 30, open,
                        PendingIntent.FLAG_UPDATE_CURRENT
                                | PendingIntent.FLAG_IMMUTABLE))
                .addAction(new Notification.Action.Builder(null,
                        "Disconnect — restore internet",
                        PendingIntent.getBroadcast(this, 31, dis,
                                PendingIntent.FLAG_UPDATE_CURRENT
                                        | PendingIntent.FLAG_IMMUTABLE)).build());
        if (state == Logic.UiState.BLOCKED || state == Logic.UiState.WARNING
                || state == Logic.UiState.RECONNECTING
                || state == Logic.UiState.PAUSED) {
            Intent rec = new Intent(this, Notify.ActionReceiver.class)
                    .setAction(Notify.ACTION_RECONNECT);
            nb.addAction(new Notification.Action.Builder(null,
                    state == Logic.UiState.PAUSED ? "Resume now" : "Reconnect",
                    PendingIntent.getBroadcast(this, 32, rec,
                            PendingIntent.FLAG_UPDATE_CURRENT
                                    | PendingIntent.FLAG_IMMUTABLE)).build());
        }
        return nb.build();
    }
}
