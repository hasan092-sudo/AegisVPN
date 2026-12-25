package com.shahriar.vpn;

import android.content.Intent;
import android.graphics.drawable.Icon;
import android.net.VpnService;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick Settings tile: tap to connect/disconnect. */
public final class VpnTileService extends TileService {
    @Override public void onStartListening() { updateTile(); }
    @Override public void onTileAdded() { updateTile(); }

    private void updateTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        VpnController ctl = VpnController.get(this);
        Logic.UiState state = ctl.uiState();
        boolean up = state == Logic.UiState.CONNECTED;
        tile.setState(state != Logic.UiState.OFF
                ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setLabel("Aegis VPN");
        if (Build.VERSION.SDK_INT >= 29)
            tile.setSubtitle(state == Logic.UiState.CONNECTED ? "Connected"
                    : state == Logic.UiState.RECONNECTING ? "Reconnecting"
                    : state == Logic.UiState.WARNING ? "Warning — not blocked"
                    : state == Logic.UiState.BLOCKED ? "Blocked — tap to restore"
                    : state == Logic.UiState.PAUSED ? "Paused — tap to resume" : "Off");
        try { tile.setIcon(Icon.createWithResource(this, R.drawable.ic_notification)); }
        catch (Exception ignored) { }
        tile.updateTile();
    }

    private void openApp() {
        Intent i = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (Build.VERSION.SDK_INT >= 34) {
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(
                    this, 0, i, android.app.PendingIntent.FLAG_IMMUTABLE);
            startActivityAndCollapse(pi);
        } else {
            startActivityAndCollapse(i);
        }
    }

    @Override public void onClick() {
        VpnController ctl = VpnController.get(this);
        // Paused: internet is already restored, so tap resumes (it used
        // to fully disconnect, losing desired/auto-resume). Disconnect
        // stays available in the notification/app while paused.
        // Consent revoked while paused: resume cannot tunnel or
        // blackhole, so open the app to re-grant it instead of
        // silently failing behind the tile.
        if (ctl.uiState() == Logic.UiState.PAUSED) {
            if (VpnService.prepare(this) != null) openApp();
            else ctl.resumeNow();
        } else if (Logic.hasDisconnectRestore(ctl.uiState())) {
            ctl.disconnectAndRestore();
        } else {
            ProfileStore store = new ProfileStore(this);
            ProfileStore.Profile p = store.byId(store.activeId());
            if (p == null || VpnService.prepare(this) != null) {
                openApp();
                return;
            }
            ctl.connect(p);
        }
        updateTile();
    }
}
