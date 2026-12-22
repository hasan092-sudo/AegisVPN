package com.shahriar.vpn;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.VpnService;

/**
 * After reboot: if the kill switch was armed and the user had wanted the VPN
 * connected, block traffic immediately (fail-closed) until they open the app
 * and reconnect. Android Always-on VPN, when enabled by the user, restarts
 * the real tunnel itself via GoBackend's always-on callback.
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        SharedPreferences prefs = ctx.getSharedPreferences("shahriar_vpn", Context.MODE_PRIVATE);
        boolean kill = prefs.getBoolean("killswitch", true);
        boolean desired = prefs.getBoolean("desired_connected", false);
        if (kill && desired && VpnService.prepare(ctx) == null) {
            VpnController.get(ctx).startBlackhole();
        }
    }
}
