package com.shahriar.vpn;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.widget.RemoteViews;

/** Home-screen widget: status + tap to toggle. */
public final class VpnWidget extends AppWidgetProvider {
    public static final String ACTION_TOGGLE = "com.shahriar.vpn.WIDGET_TOGGLE";

    @Override public void onUpdate(Context ctx, AppWidgetManager mgr, int[] ids) {
        for (int id : ids) mgr.updateAppWidget(id, views(ctx));
    }

    @Override public void onReceive(Context ctx, Intent intent) {
        super.onReceive(ctx, intent);
        if (intent != null && ACTION_TOGGLE.equals(intent.getAction())) {
            VpnController ctl = VpnController.get(ctx);
            if (ctl.isTunnelUp()) {
                ctl.disconnect();
            } else {
                ProfileStore store = new ProfileStore(ctx);
                ProfileStore.Profile p = store.byId(store.activeId());
                if (p != null && VpnService.prepare(ctx) == null) ctl.connect(p);
                else {
                    Intent i = new Intent(ctx, MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(i);
                }
            }
            AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
            int[] ids = mgr.getAppWidgetIds(new ComponentName(ctx, VpnWidget.class));
            for (int id : ids) mgr.updateAppWidget(id, views(ctx));
        }
    }

    private RemoteViews views(Context ctx) {
        RemoteViews rv = new RemoteViews(ctx.getPackageName(), R.layout.widget_vpn);
        VpnController ctl = VpnController.get(ctx);
        boolean up = ctl.isTunnelUp();
        boolean paused = ctl.pauseUntilMs() > System.currentTimeMillis();
        rv.setTextViewText(R.id.widget_status,
                paused ? "Shahriar VPN — Paused"
                   : up ? "Shahriar VPN — Connected"
                   : ctl.isBlocked() ? "Shahriar VPN — Blocked" : "Shahriar VPN — Off");
        rv.setTextViewText(R.id.widget_button, up ? "Disconnect" : "Connect");
        Intent toggle = new Intent(ctx, VpnWidget.class).setAction(ACTION_TOGGLE);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 0, toggle,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        rv.setOnClickPendingIntent(R.id.widget_button, pi);
        Intent open = new Intent(ctx, MainActivity.class);
        rv.setOnClickPendingIntent(R.id.widget_status, PendingIntent.getActivity(
                ctx, 1, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        return rv;
    }
}
