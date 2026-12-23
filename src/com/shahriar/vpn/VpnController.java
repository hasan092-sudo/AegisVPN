package com.shahriar.vpn;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import com.wireguard.android.backend.GoBackend;
import com.wireguard.android.backend.Statistics;
import com.wireguard.android.backend.Tunnel;
import com.wireguard.config.Config;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;

/** Owns the WireGuard backend and the fail-closed kill-switch state machine. */
public final class VpnController {
    public interface Listener { void onChanged(); }

    private static VpnController instance;
    private final Context app;
    private final GoBackend backend;
    private final SharedPreferences prefs;
    private Listener listener;
    private String currentProfileId;
    private volatile boolean tunnelUp = false;
    private volatile String lastError = null;
    private volatile long sessionStartMs = 0;
    private volatile boolean trustedPause = false;
    private volatile String currentProfileName = "";
    private volatile long lastRx = 0, lastTx = 0;

    private void recordSession() {
        if (sessionStartMs > 0) {
            try {
                Statistics st = statistics();
                if (st != null) { lastRx = st.totalRx(); lastTx = st.totalTx(); }
            } catch (Exception ignored) { }
            new Usage(app).record(sessionStartMs, System.currentTimeMillis(),
                    lastRx, lastTx, currentProfileName);
        }
    }
    private void notifyState() {
        boolean up = tunnelUp;
        Notify.update(app,
                up ? "Shahriar VPN — Connected" : isBlocked()
                        ? "Shahriar VPN — Blocked by Kill Switch" : "Shahriar VPN — Off",
                up ? currentProfileName + "  •  tap to open"
                        : isBlocked() ? "Internet blocked so your real IP never leaks"
                        : "Tap Connect to protect your connection", up);
    }

    private final Tunnel tunnel = new Tunnel() {
        @Override public String getName() {
            return currentProfileId != null ? currentProfileId : "shahriar0";
        }
        @Override public void onStateChange(State newState) {
            boolean wasUp = tunnelUp;
            tunnelUp = newState == State.UP;
            if (wasUp && !tunnelUp) onTunnelDropped();
            notifyListener();
        }
    };

    private VpnController(Context ctx) {
        app = ctx.getApplicationContext();
        backend = new GoBackend(app);
        prefs = app.getSharedPreferences("shahriar_vpn", Context.MODE_PRIVATE);
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                    app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) cm.registerDefaultNetworkCallback(
                    new android.net.ConnectivityManager.NetworkCallback() {
                        @Override public void onAvailable(android.net.Network network) {
                            // Network came back / changed: if user wanted VPN and
                            // tunnel is down (and not trusted-paused), reconnect.
                            if (prefs.getBoolean("desired_connected", false)
                                    && !trustedPause && !isTunnelUp()
                                    && android.net.VpnService.prepare(app) == null) {
                                String id = prefs.getString("active", null);
                                ProfileStore.Profile p = new ProfileStore(app).byId(id);
                                if (p != null) {
                                    AppLog.log(app, "Network changed — auto-reconnecting");
                                    connect(p);
                                }
                            }
                        }
                    });
        } catch (Exception ignored) { }
        GoBackend.setAlwaysOnCallback(() -> {
            // Android Always-on restarted our VPN service: reconnect last profile.
            String id = prefs.getString("active", null);
            ProfileStore.Profile p = new ProfileStore(app).byId(id);
            if (p != null) connect(p);
        });
    }

    public static synchronized VpnController get(Context ctx) {
        if (instance == null) instance = new VpnController(ctx);
        return instance;
    }

    public void setListener(Listener l) { listener = l; }
    private void notifyListener() { if (listener != null) listener.onChanged(); }

    public boolean isTunnelUp() {
        try {
            tunnelUp = backend.getState(tunnel) == Tunnel.State.UP;
        } catch (Exception ignored) { }
        return tunnelUp;
    }

    public boolean isKillSwitchOn() { return prefs.getBoolean("killswitch", true); }
    public boolean isBlocked() { return BlackholeService.isRunning(); }
    public String lastError() { return lastError; }
    public String currentProfileId() { return currentProfileId; }

    public void setKillSwitch(boolean on) {
        prefs.edit().putBoolean("killswitch", on).apply();
        if (!on) {
            // Explicit user disarm: the only way traffic is unblocked.
            stopBlackhole();
            prefs.edit().putBoolean("kill_revoked", false).apply();
        } else if (!isTunnelUp()) {
            startBlackhole();
        }
        notifyListener();
    }

    public void connect(ProfileStore.Profile p) {
        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                lastError = null;
                currentProfileId = p.id;
                currentProfileName = p.name;
                stopBlackhole();
                Thread.sleep(350); // let the blackhole TUN release first
                String effective = new AppSettings(app).applyTo(p.conf);
                Config config = Config.parse(new ByteArrayInputStream(
                        effective.getBytes(StandardCharsets.UTF_8)));
                backend.setState(tunnel, Tunnel.State.UP, config);
                tunnelUp = true;
                trustedPause = false;
                sessionStartMs = System.currentTimeMillis();
                AppLog.log(app, "Connected: " + p.name);
                prefs.edit().putString("active", p.id)
                        .putBoolean("desired_connected", true)
                        .putBoolean("kill_revoked", false).apply();
            } catch (Exception e) {
                tunnelUp = false;
                lastError = e.getMessage() != null ? e.getMessage() : e.toString();
                AppLog.log(app, "Connect failed: " + lastError);
                if (Logic.killAction(isKillSwitchOn(), false, false)
                        == Logic.KillAction.BLOCK_TRAFFIC) startBlackhole();
            }
            notifyState();
            notifyListener();
        });
    }

    /** User pressed disconnect. With kill switch armed this BLOCKS traffic. */
    public void disconnect() {
        Executors.newSingleThreadExecutor().execute(() -> {
            recordSession();
            try {
                backend.setState(tunnel, Tunnel.State.DOWN, null);
            } catch (Exception ignored) { }
            tunnelUp = false;
            sessionStartMs = 0;
            AppLog.log(app, "Disconnected by user"
                    + (isKillSwitchOn() ? " (kill switch blocking)" : ""));
            prefs.edit().putBoolean("desired_connected", false).apply();
            if (Logic.killAction(isKillSwitchOn(), false, false)
                    == Logic.KillAction.BLOCK_TRAFFIC) startBlackhole();
            notifyState();
            notifyListener();
        });
    }

    /** Trusted Wi-Fi pause: disconnect WITHOUT blackholing (user opted in). */
    public void pauseForTrustedWifi() {
        trustedPause = true;
        Executors.newSingleThreadExecutor().execute(() -> {
            recordSession();
            try { backend.setState(tunnel, Tunnel.State.DOWN, null); }
            catch (Exception ignored) { }
            tunnelUp = false;
            sessionStartMs = 0;
            AppLog.log(app, "Paused on trusted Wi-Fi");
            notifyState();
            notifyListener();
        });
    }
    public boolean isTrustedPause() { return trustedPause; }
    public long sessionStartMs() { return sessionStartMs; }

    private void onTunnelDropped() {
        recordSession();
        sessionStartMs = 0;
        AppLog.log(app, "Tunnel dropped unexpectedly"
                + (isKillSwitchOn() ? " — kill switch blocking traffic" : ""));
        // Unexpected drop: fail closed immediately if kill switch is armed.
        if (!trustedPause && Logic.killAction(isKillSwitchOn(), false, false)
                == Logic.KillAction.BLOCK_TRAFFIC) startBlackhole();
    }

    public Statistics statistics() {
        try { return backend.getStatistics(tunnel); }
        catch (Exception e) { return null; }
    }

    public boolean isAlwaysOn() {
        try { return backend.isAlwaysOn(); } catch (Exception e) { return false; }
    }
    public boolean isLockdown() {
        try { return backend.isLockdownEnabled(); } catch (Exception e) { return false; }
    }

    public void startBlackhole() {
        Intent i = new Intent(app, BlackholeService.class)
                .setAction(BlackholeService.ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i);
            else app.startService(i);
        } catch (Exception ignored) { }
    }

    public void stopBlackhole() {
        Intent i = new Intent(app, BlackholeService.class)
                .setAction(BlackholeService.ACTION_STOP);
        try { app.startService(i); } catch (Exception ignored) { }
        app.stopService(new Intent(app, BlackholeService.class));
    }
}
