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
        tile.setLabel("Shahriar VPN");
        if (Build.VERSION.SDK_INT >= 29)
            tile.setSubtitle(state == Logic.UiState.CONNECTED ? "Connected"
                    : state == Logic.UiState.RECONNECTING ? "Reconnecting"
                    : state == Logic.UiState.BLOCKED ? "Blocked — tap to restore"
                    : state == Logic.UiState.PAUSED ? "Paused" : "Off");
        try { tile.setIcon(Icon.createWithResource(this, R.mipmap.ic_launcher)); }
        catch (Exception ignored) { }
        tile.updateTile();
    }

    @Override public void onClick() {
        VpnController ctl = VpnController.get(this);
        if (Logic.hasDisconnectRestore(ctl.uiState())) {
            ctl.disconnectAndRestore();
        } else {
            ProfileStore store = new ProfileStore(this);
            ProfileStore.Profile p = store.byId(store.activeId());
            if (p == null || VpnService.prepare(this) != null) {
                Intent i = new Intent(this, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (Build.VERSION.SDK_INT >= 34) {
                    android.app.PendingIntent pi = android.app.PendingIntent.getActivity(
                            this, 0, i, android.app.PendingIntent.FLAG_IMMUTABLE);
                    startActivityAndCollapse(pi);
                } else {
                    startActivityAndCollapse(i);
                }
                return;
            }
            ctl.connect(p);
        }
        updateTile();
    }
}
