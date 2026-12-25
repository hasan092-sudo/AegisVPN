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

    public static void refreshAll(Context ctx) {
        try {
            AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
            int[] ids = mgr.getAppWidgetIds(new ComponentName(ctx, VpnWidget.class));
            VpnWidget w = new VpnWidget();
            for (int id : ids) mgr.updateAppWidget(id, w.views(ctx));
        } catch (Exception e) {
            AppLog.log(ctx, "Widget refresh failed: "
                    + e.getClass().getSimpleName());
        }
    }

    @Override public void onUpdate(Context ctx, AppWidgetManager mgr, int[] ids) {
        for (int id : ids) mgr.updateAppWidget(id, views(ctx));
    }

    @Override public void onReceive(Context ctx, Intent intent) {
        super.onReceive(ctx, intent);
        if (intent != null && ACTION_TOGGLE.equals(intent.getAction())) {
            VpnController ctl = VpnController.get(ctx);
            if (ctl.uiState() == Logic.UiState.PAUSED) {
                // Paused tap resumes; consent revoked while paused
                // opens the app to re-grant it (resume would silently
                // fail to tunnel/blackhole). See VpnTileService.
                if (VpnService.prepare(ctx) != null) {
                    ctx.startActivity(new Intent(ctx, MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } else ctl.resumeNow();
            } else if (Logic.hasDisconnectRestore(ctl.uiState())) {
                ctl.disconnectAndRestore();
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
        Logic.UiState s = ctl.uiState();
        rv.setTextViewText(R.id.widget_status,
                s == Logic.UiState.PAUSED ? "Aegis VPN — Paused"
                   : s == Logic.UiState.CONNECTED ? "Aegis VPN — Connected"
                   : s == Logic.UiState.RECONNECTING ? "Aegis VPN — Reconnecting"
                   : s == Logic.UiState.WARNING
                        ? "Aegis VPN — Kill Switch warning"
                   : s == Logic.UiState.BLOCKED
                        ? "Aegis VPN — Blocked by Kill Switch"
                        : "Aegis VPN — Off");
        rv.setTextViewText(R.id.widget_button,
                s == Logic.UiState.PAUSED ? "Resume VPN"
                        : Logic.hasDisconnectRestore(s)
                        ? "Disconnect — restore internet" : "Connect");
        Intent toggle = new Intent(ctx, VpnWidget.class).setAction(ACTION_TOGGLE);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 0, toggle,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        rv.setOnClickPendingIntent(R.id.widget_button, pi);
        Intent open = new Intent(ctx, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        rv.setOnClickPendingIntent(R.id.widget_status, PendingIntent.getActivity(
                ctx, 1, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        return rv;
    }
}
