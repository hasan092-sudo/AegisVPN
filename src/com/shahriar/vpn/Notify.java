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
    private static final String CHANNEL = "vpn_status";
    private static final int ID = 42;

    public static void update(Context ctx, String title, String text, boolean up) {
        if (!ctx.getSharedPreferences("shahriar_vpn", Context.MODE_PRIVATE)
                .getBoolean("status_notification", true)) {
            cancel(ctx);
            return;
        }
        NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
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
        b.setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(up)
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(null,
                        up ? "Disconnect" : "Connect", togglePi).build())
                .addAction(new Notification.Action.Builder(null,
                        VpnController.get(ctx).pauseUntilMs() > System.currentTimeMillis()
                                ? "Resume now" : "Pause 15 min", pausePi).build());
        try { nm.notify(ID, b.build()); } catch (Exception ignored) { }
    }

    public static void cancel(Context ctx) {
        NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(ID);
    }

    public static final class ActionReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context ctx, Intent intent) {
            if (intent == null) return;
            VpnController ctl = VpnController.get(ctx);
            if (ACTION_PAUSE.equals(intent.getAction())) {
                if (ctl.pauseUntilMs() > System.currentTimeMillis()) ctl.resumeNow();
                else ctl.pauseTimed(15);
                return;
            }
            if (!ACTION_TOGGLE.equals(intent.getAction())) return;
            if (ctl.isTunnelUp()) {
                ctl.disconnect();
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
