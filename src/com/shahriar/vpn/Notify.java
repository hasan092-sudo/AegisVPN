package com.shahriar.vpn;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;

/** Persistent status notification with real connect/disconnect actions. */
public final class Notify {
    public static final String ACTION_TOGGLE = "com.shahriar.vpn.NOTIFY_TOGGLE";
    public static final String ACTION_PAUSE = "com.shahriar.vpn.NOTIFY_PAUSE";
    public static final String ACTION_DISCONNECT = "com.shahriar.vpn.NOTIFY_DISCONNECT";
    public static final String ACTION_RECONNECT = "com.shahriar.vpn.NOTIFY_RECONNECT";
    private static final String CHANNEL = "vpn_status";
    private static final int ID = 42;
    private static String lastKey = "";

    /** Force the next update() to re-post even for an unchanged state
     *  (setting toggled, notification permission granted). */
    public static synchronized void forceRefresh(Context ctx) {
        lastKey = "";
    }

    public static synchronized void update(Context ctx, String title, String text, boolean up) {
        Logic.UiState state0 = VpnController.get(ctx).uiState();
        String cacheKey = title + "|" + text + "|" + up + "|" + state0;
        if (cacheKey.equals(lastKey)) return;
        if (!ctx.getSharedPreferences("shahriar_vpn", Context.MODE_PRIVATE)
                .getBoolean("status_notification", true)) {
            cancel(ctx); // also clears lastKey: re-enabling re-posts
            return;
        }
        NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) { lastKey = ""; return; }
        // Do not poison the cache when permission is denied: granting it
        // later must re-post the same state.
        if (Build.VERSION.SDK_INT >= 24 && !nm.areNotificationsEnabled()) {
            lastKey = "";
            return;
        }
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL,
                    "VPN status", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Connection status with connect/disconnect actions");
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(ctx, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent openPi = PendingIntent.getActivity(ctx, 10, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent toggle = new Intent(ctx, ActionReceiver.class).setAction(ACTION_TOGGLE);
        PendingIntent togglePi = PendingIntent.getBroadcast(ctx, 11, toggle,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(ctx, CHANNEL)
                : new Notification.Builder(ctx);
        Intent pause = new Intent(ctx, ActionReceiver.class).setAction(ACTION_PAUSE);
        PendingIntent pausePi = PendingIntent.getBroadcast(ctx, 12, pause,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        // Disconnect/restore exists in EVERY non-off state (connected,
        // reconnecting, blocked, paused) — the user can never be trapped.
        Logic.UiState state = state0;
        boolean canDisconnect = Logic.hasDisconnectRestore(state);
        b.setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setOngoing(up || canDisconnect)
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(null,
                        canDisconnect ? "Disconnect — restore internet" : "Connect",
                        togglePi).build());
        if (state == Logic.UiState.BLOCKED || state == Logic.UiState.WARNING
                || state == Logic.UiState.RECONNECTING) {
            Intent rec = new Intent(ctx, ActionReceiver.class).setAction(ACTION_RECONNECT);
            b.addAction(new Notification.Action.Builder(null, "Reconnect",
                    PendingIntent.getBroadcast(ctx, 13, rec,
                            PendingIntent.FLAG_UPDATE_CURRENT
                                    | PendingIntent.FLAG_IMMUTABLE)).build());
        } else if (state == Logic.UiState.CONNECTED || state == Logic.UiState.PAUSED) {
            b.addAction(new Notification.Action.Builder(null,
                    state == Logic.UiState.PAUSED ? "Resume now" : "Pause 15 min",
                    pausePi).build());
        }
        try {
            nm.notify(ID, b.build());
            // Cache key is recorded only AFTER a successful post, so a
            // failed/denied post never suppresses the next attempt.
            lastKey = cacheKey;
        } catch (Exception e) {
            lastKey = "";
            AppLog.log(ctx, "Status notification post failed: "
                    + e.getClass().getSimpleName());
        }
    }

    /** Separate ID: data alert must not overwrite the status
     *  notification (with its Disconnect action) or poison its cache. */
    public static void alert(Context ctx, String title, String text) {
        NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(new NotificationChannel(CHANNEL,
                    "VPN status", NotificationManager.IMPORTANCE_LOW));
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(ctx, CHANNEL)
                : new Notification.Builder(ctx);
        Intent open = new Intent(ctx, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        b.setSmallIcon(R.drawable.ic_notification).setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(PendingIntent.getActivity(ctx, 14, open,
                        PendingIntent.FLAG_UPDATE_CURRENT
                                | PendingIntent.FLAG_IMMUTABLE));
        // Obvious restore/reconnect on warnings too, not only in app:
        // a kill-switch alert with no way out traps the user.
        if (VpnController.get(ctx).uiState() != Logic.UiState.OFF) {
            Intent rec = new Intent(ctx, ActionReceiver.class)
                    .setAction(ACTION_RECONNECT);
            Intent dis = new Intent(ctx, ActionReceiver.class)
                    .setAction(ACTION_DISCONNECT);
            b.addAction(new Notification.Action.Builder(null, "Reconnect",
                    PendingIntent.getBroadcast(ctx, 15, rec,
                            PendingIntent.FLAG_UPDATE_CURRENT
                                    | PendingIntent.FLAG_IMMUTABLE)).build());
            b.addAction(new Notification.Action.Builder(null,
                    "Disconnect — restore internet",
                    PendingIntent.getBroadcast(ctx, 16, dis,
                            PendingIntent.FLAG_UPDATE_CURRENT
                                    | PendingIntent.FLAG_IMMUTABLE)).build());
        }
        try { nm.notify(43, b.build()); }
        catch (Exception e) {
            AppLog.log(ctx, "Alert notification post failed: "
                    + e.getClass().getSimpleName());
        }
    }

    public static synchronized void cancel(Context ctx) {
        lastKey = "";
        NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(ID);
    }

    public static final class ActionReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context ctx, Intent intent) {
            if (intent == null) return;
            VpnController ctl = VpnController.get(ctx);
            if (ACTION_PAUSE.equals(intent.getAction())) {
                if (ctl.pauseUntilMs() > System.currentTimeMillis()
                        || ctl.isTrustedPause()) {
                    // Resume from paused: consent revoked meanwhile
                    // opens the app to re-grant it instead of silently
                    // failing to tunnel/blackhole.
                    if (VpnService.prepare(ctx) == null) ctl.resumeNow();
                    else ctx.startActivity(new Intent(ctx, MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                }
                else if (ctl.isTunnelUp()) ctl.pauseTimed(15);
                else if (VpnService.prepare(ctx) == null) ctl.reconnectNow();
                else ctx.startActivity(new Intent(ctx, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            }
            if (ACTION_DISCONNECT.equals(intent.getAction())) {
                ctl.disconnectAndRestore();
                return;
            }
            if (ACTION_RECONNECT.equals(intent.getAction())) {
                if (VpnService.prepare(ctx) == null) ctl.reconnectNow();
                else ctx.startActivity(new Intent(ctx, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            }
            if (!ACTION_TOGGLE.equals(intent.getAction())) return;
            if (Logic.hasDisconnectRestore(ctl.uiState())) {
                ctl.disconnectAndRestore();
            } else {
                ProfileStore store = new ProfileStore(ctx);
                ProfileStore.Profile p = store.byId(store.activeId());
                if (p != null && VpnService.prepare(ctx) == null) ctl.connect(p);
                else ctx.startActivity(new Intent(ctx, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
        }
    }
}
