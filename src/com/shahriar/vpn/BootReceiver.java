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
        if (intent == null || !(Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction()))) return;
        boolean replaced = Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction());
        if (replaced) UpdateChecker.onPackageReplaced(ctx);
        WifiMonitorService.sync(ctx);
        UpdateChecker.schedule(ctx); // daily update notification check
        SharedPreferences prefs = ctx.getSharedPreferences("shahriar_vpn", Context.MODE_PRIVATE);
        boolean kill = prefs.getBoolean("killswitch", true)
                && !prefs.getBoolean("kill_suspended", false);
        boolean paused = prefs.getLong("pause_until", 0) > System.currentTimeMillis();
        boolean desired = prefs.getBoolean("desired_connected", false);
        boolean boot = prefs.getBoolean("start_on_boot", false);
        if (VpnService.prepare(ctx) != null) {
            if (desired || boot)
                AppLog.log(ctx, "Boot: VPN consent missing — cannot reconnect/block");
            return;
        }
        if (boot && !paused) {
            // Fail closed first, then connect last profile (kill switch respected).
            if (kill) VpnController.get(ctx).startBlackhole();
            ProfileStore store = new ProfileStore(ctx);
            ProfileStore.Profile p = store.byId(store.activeId());
            if (p != null) VpnController.get(ctx).connect(p);
            else if (kill) VpnController.get(ctx).stopBlackhole();
        } else if (kill && desired && !paused) {
            VpnController.get(ctx).startBlackhole();
        }
        // Guardian even while paused so pause auto-resume survives reboot.
        if (desired || boot) VpnGuardianService.start(ctx);
    }
}
