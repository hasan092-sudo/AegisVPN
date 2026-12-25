package com.shahriar.vpn;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.VpnService;

/**
 * After reboot / app update: if the kill switch was armed and the user had
 * wanted the VPN connected, block traffic immediately (fail-closed) until
 * reconnect. Android Always-on VPN, when enabled by the user, restarts the
 * real tunnel itself via GoBackend's always-on callback.
 *
 * An explicit Disconnect-restore (or kill-switch-test drop) wins over
 * start-on-boot: boot/update must never resurrect the VPN behind the
 * user's back. Enabling start-on-boot/auto-connect afterwards clears
 * that suppression in AppSettings.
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
        long now = System.currentTimeMillis();
        boolean paused = prefs.getLong("pause_until", 0) > now;
        // Trusted-Wi-Fi pause survives reboot exactly like a timed pause:
        // no blackhole, no connect; watchdog resumes if SSID untrusted.
        boolean trustedPause = prefs.getBoolean("trusted_pause", false);
        boolean desired = prefs.getBoolean("desired_connected", false);
        boolean boot = prefs.getBoolean("start_on_boot", false);
        boolean autoSuppressed =
                prefs.getBoolean("auto_connect_suppressed", false);
        boolean killSuspended = prefs.getBoolean("kill_suspended", false);
        boolean explicitOff = autoSuppressed || (killSuspended && !desired);
        // Kill-switch-test drop vs Disconnect-restore: the test drop
        // leaves the kill switch ARMED (kill_suspended=false) with
        // traffic blackholed on purpose; restore suspends it. The
        // marker is authoritative; the inference covers a test block
        // that was live across the update to this version (old builds
        // set no marker) — armed + automation-suppressed + a real
        // active profile + not desired. Either way the block must be
        // re-armed after reboot/update, never silently dropped
        // (fail-open), and automation must still not reconnect.
        boolean killTestBlock = !desired
                && prefs.getBoolean("killswitch", true) && !killSuspended
                && (prefs.getBoolean("kill_test_block", false)
                    || (!prefs.contains("kill_test_block") && autoSuppressed
                        && new ProfileStore(ctx).byId(
                                prefs.getString("active", null)) != null));
        if (explicitOff && !desired && !killTestBlock) {
            // Disconnect-restore before reboot/update: no connect,
            // no blackhole, no guardian resurrection.
            AppLog.log(ctx, "Boot: explicit disconnect respected — "
                    + "not auto-connecting");
            return;
        }
        // Pause timer expired while powered off / updating: clear it now
        // (converting to trusted pause if still on trusted Wi-Fi) so the
        // watchdog does not later clear a trusted pause and reconnect
        // onto trusted Wi-Fi, or double-connect.
        if (!paused && prefs.getLong("pause_until", 0) > 0) {
            AppSettings settings = new AppSettings(ctx);
            String ssid = WifiMonitorService.currentSsid(ctx);
            boolean onTrusted = Logic.isTrustedSsid(ssid, settings.trustedSsids())
                    && !Logic.isTrustedSsid(ssid, settings.alwaysSsids());
            prefs.edit().remove("pause_until")
                    .putBoolean("trusted_pause", onTrusted && desired).apply();
            trustedPause = onTrusted && desired;
            if (trustedPause)
                AppLog.log(ctx, "Boot: pause expired on trusted Wi-Fi — "
                        + "staying paused");
        }
        if (killTestBlock) {
            // Re-arm the kill-switch-test block: blackhole + guardian,
            // but NO connect (start-on-boot must not resurrect the
            // tunnel and ruin the test / fight the explicit drop).
            if (paused || trustedPause) {
                // A pause the user chose wins over the test block;
                // guardian keeps pause auto-resume coverage.
                AppLog.log(ctx, "Boot: kill-switch-test block held by pause");
                VpnGuardianService.start(ctx);
                return;
            }
            if (VpnService.prepare(ctx) != null) {
                AppLog.log(ctx, "Boot: VPN consent missing — kill-switch-"
                        + "test block cannot be re-armed; open the app");
                prefs.edit().putBoolean("kill_revoked", true).apply();
                Notify.alert(ctx, "Aegis VPN — Kill Switch warning",
                        "VPN consent is missing after reboot, so the "
                        + "Kill Switch block cannot be restored. "
                        + "Open Aegis VPN.");
                VpnGuardianService.start(ctx);
                return;
            }
            AppLog.log(ctx, "Boot: re-arming kill-switch-test block "
                    + "(traffic stays blocked, no auto-connect)");
            VpnController.get(ctx).startBlackhole();
            VpnGuardianService.start(ctx);
            return;
        }
        // On trusted Wi-Fi at boot (flag lost / first boot there): pause
        // instead of connecting, unless the user explicitly resumed on
        // this SSID (trusted override).
        if (!paused && !trustedPause && (desired || boot)) {
            AppSettings settings = new AppSettings(ctx);
            String ssid = WifiMonitorService.currentSsid(ctx);
            boolean onTrusted = Logic.isTrustedSsid(ssid, settings.trustedSsids())
                    && !Logic.isTrustedSsid(ssid, settings.alwaysSsids())
                    && !ssid.equals(prefs.getString("trusted_override_ssid", null));
            if (onTrusted) {
                prefs.edit().putBoolean("desired_connected", true)
                        .putBoolean("trusted_pause", true).apply();
                desired = true;
                trustedPause = true;
                AppLog.log(ctx, "Boot: on trusted Wi-Fi — VPN paused");
            }
        }
        boolean suppressed = paused || trustedPause;
        if (VpnService.prepare(ctx) != null) {
            if (desired || boot) {
                AppLog.log(ctx, "Boot: VPN consent missing — cannot "
                        + "reconnect/block; open the app to grant it");
                if (kill && desired)
                    prefs.edit().putBoolean("kill_revoked", true).apply();
                Notify.alert(ctx, "Aegis VPN — Kill Switch warning",
                        "VPN consent is missing after reboot, so traffic "
                        + "cannot be protected or blocked. Open Aegis VPN.");
                VpnGuardianService.start(ctx);
            }
            return;
        }
        if (boot && !suppressed) {
            // Controller construction may already have started a
            // connect (expired-pause resume): never duplicate it, and
            // never blackhole over the in-flight connect.
            if (VpnController.get(ctx).isConnecting()) {
                AppLog.log(ctx, "Boot: connect already in progress");
            } else {
            // Fail closed first, then connect last profile (kill switch respected).
            if (kill) VpnController.get(ctx).startBlackhole();
            ProfileStore store = new ProfileStore(ctx);
            ProfileStore.Profile p = store.byId(store.activeId());
            if (p != null) {
                VpnController.get(ctx).connect(p);
            } else if (kill) {
                // No profile: do NOT fail open by stopping the blackhole.
                // Stay blocked + warn; Disconnect-restore is in the
                // blackhole notification if the user wants internet.
                AppLog.log(ctx, "Boot: no profile saved — staying blocked "
                        + "by Kill Switch instead of failing open");
                Notify.alert(ctx, "Aegis VPN — No server profile",
                        "Start-on-boot is on but no server profile is "
                        + "saved. Internet stays blocked by Kill Switch; "
                        + "import a config or tap Disconnect to restore.");
            }
            }
        } else if (kill && desired && !suppressed) {
            VpnController.get(ctx).startBlackhole();
        }
        // Guardian even while paused/trusted so pause auto-resume and the
        // trusted-pause backstop survive reboot.
        if (desired || boot) VpnGuardianService.start(ctx);
    }
}
