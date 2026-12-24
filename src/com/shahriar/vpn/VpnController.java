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
    private volatile long lastReconnectMs = 0;
    private volatile long networkChangedMs = 0;
    private volatile int reconnectAttempt = 0;
    private volatile long nextAttemptMs = 0;
    private volatile boolean switching = false;
    private volatile long opGeneration = 0;
    private volatile boolean intentionalDown = false;
    private volatile String lastNotifiedKey = "";
    private volatile long lastNetRecoverMs = 0;
    private final java.util.concurrent.ExecutorService exec =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "vpn-ctl"); t.setDaemon(true); return t;
            });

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
    public void notifyState() {
        VpnWidget.refreshAll(app);
        try { android.service.quicksettings.TileService.requestListeningState(app,
                new android.content.ComponentName(app, VpnTileService.class)); }
        catch (Exception ignored) { }
        Logic.UiState s = uiState();
        // Do not re-post the notification every watchdog tick (CPU/battery
        // and notification shade churn); only on a real state change.
        String key = s + "|" + currentProfileName;
        if (key.equals(lastNotifiedKey)) return;
        lastNotifiedKey = key;
        Notify.update(app,
                s == Logic.UiState.CONNECTED ? "Aegis VPN — Connected"
                        : s == Logic.UiState.RECONNECTING ? "Aegis VPN — Reconnecting"
                        : s == Logic.UiState.BLOCKED ? "Aegis VPN — Blocked by Kill Switch"
                        : s == Logic.UiState.PAUSED ? "Aegis VPN — Paused"
                        : "Aegis VPN — Off",
                s == Logic.UiState.CONNECTED
                            ? currentProfileName + "  •  handshake " + handshakeAgeSec() + "s ago"
                        : s == Logic.UiState.RECONNECTING
                            ? "Server not answering — switching safely, no leak. "
                              + "Tap Disconnect to restore internet."
                        : s == Logic.UiState.BLOCKED
                            ? "Internet is blocked on purpose so your real IP never "
                              + "leaks. Reconnect, or tap Disconnect to restore internet."
                        : s == Logic.UiState.PAUSED
                            ? "Paused — real IP is visible. Resume, or tap Disconnect."
                        : "Tap Connect to protect your connection",
                s != Logic.UiState.OFF);
    }

    /** Single source of truth for UI/notification/widget/tile actions. */
    public Logic.UiState uiState() {
        if (pauseUntilMs() > System.currentTimeMillis()) return Logic.UiState.PAUSED;
        int h = health();
        if (h == HEALTH_CONNECTED) return Logic.UiState.CONNECTED;
        if (h == HEALTH_STALE || h == HEALTH_CONNECTING) return Logic.UiState.RECONNECTING;
        if (h == HEALTH_BLOCKED) return Logic.UiState.BLOCKED;
        return Logic.UiState.OFF;
    }

    public static final int HEALTH_OFF = 0, HEALTH_CONNECTED = 1,
            HEALTH_STALE = 2, HEALTH_BLOCKED = 3, HEALTH_CONNECTING = 4;

    /** Latest WireGuard handshake epoch millis, 0 if none. */
    public long handshakeEpochMs() {
        try {
            Statistics st = statistics();
            if (st == null) return 0;
            long hs = 0;
            for (com.wireguard.crypto.Key k : st.peers()) {
                Statistics.PeerStats ps = st.peer(k);
                if (ps != null) hs = Math.max(hs, ps.latestHandshakeEpochMillis());
            }
            return hs;
        } catch (Exception e) { return 0; }
    }

    public long handshakeAgeSec() {
        long hs = handshakeEpochMs();
        return hs <= 0 ? -1 : Math.max(0, (System.currentTimeMillis() - hs) / 1000);
    }

    /** Truthful status: Connected ONLY with a recent handshake. */
    public int health() {
        if (isBlocked() && !isTunnelUp()) return HEALTH_BLOCKED;
        if (!isTunnelUp()) return HEALTH_OFF;
        long age = handshakeAgeSec();
        long sessionAge = sessionStartMs > 0
                ? (System.currentTimeMillis() - sessionStartMs) / 1000 : 9999;
        if (age >= 0 && age <= 150) return HEALTH_CONNECTED;
        if (age < 0 && sessionAge <= 25) return HEALTH_CONNECTING; // never fake Connected
        return HEALTH_STALE;
    }

    public long lastReconnectMs() { return lastReconnectMs; }

    public String networkType() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                    app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return "Unknown";
            android.net.Network n = cm.getActiveNetwork();
            if (n == null) return "No network";
            android.net.NetworkCapabilities cap = cm.getNetworkCapabilities(n);
            if (cap == null) return "Unknown";
            if (cap.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) return "Wi-Fi";
            if (cap.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)) return "Mobile data";
            if (cap.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)) return "Ethernet";
            if (cap.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) return "VPN";
            return "Other";
        } catch (Exception e) { return "Unknown"; }
    }

    /** Background watchdog: stale handshake or dead tunnel -> failover/reconnect. */
    private void startWatchdog() {
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(15000);
                    long pauseUntil = prefs.getLong("pause_until", 0);
                    if (pauseUntil > 0 && System.currentTimeMillis() >= pauseUntil) {
                        prefs.edit().remove("pause_until")
                                .putBoolean("trusted_pause", false).apply();
                        trustedPause = false;
                        AppLog.log(app, "Pause timer ended — reconnecting");
                        if (prefs.getBoolean("desired_connected", false)) reconnectActive();
                    }
                    if (pauseUntil > System.currentTimeMillis()) continue;
                    // Data-usage alert (once per day)
                    try {
                        AppSettings as = new AppSettings(app);
                        long today = System.currentTimeMillis() / 86400000L;
                        long used = new Usage(app).bytesToday();
                        Statistics st = statistics();
                        if (st != null) used += st.totalRx() + st.totalTx();
                        if (Logic.dataAlertDue(used, as.dataAlertMb(),
                                prefs.getLong("data_alert_day", -1), today)) {
                            prefs.edit().putLong("data_alert_day", today).apply();
                            Notify.alert(app, "Aegis VPN — Data alert",
                                    "VPN data today passed " + as.dataAlertMb() + " MB ("
                                    + Logic.formatBytes(used) + ").");
                            AppLog.log(app, "Data alert: " + Logic.formatBytes(used));
                            if (as.dataLimitPause() && isTunnelUp()) {
                                AppLog.log(app, "Data limit reached — pausing 60 min");
                                pauseTimed(60);
                            }
                        }
                    } catch (Exception ignored) { }
                    if (!prefs.getBoolean("desired_connected", false) || trustedPause
                            || switching) continue;
                    if (System.currentTimeMillis() < nextAttemptMs) continue;
                    if (android.net.VpnService.prepare(app) != null) continue;
                    int h = health();
                    boolean netMoved = networkChangedMs > 0
                            && handshakeEpochMs() < networkChangedMs
                            && System.currentTimeMillis() - networkChangedMs > 45000
                            && isTunnelUp();
                    if (h == HEALTH_STALE || netMoved) {
                        AppLog.log(app, "Watchdog: handshake stale — failover");
                        failover();
                    } else if (h == HEALTH_BLOCKED) {
                        // Tunnel died and kill switch is holding traffic:
                        // recover by ourselves instead of leaving net blocked.
                        AppLog.log(app, "Watchdog: blocked — reconnecting/failover");
                        failover();
                    } else if (h == HEALTH_OFF && !isBlocked()) {
                        AppLog.log(app, "Watchdog: tunnel down — reconnecting");
                        reconnectActive();
                    } else if (h == HEALTH_CONNECTED) {
                        reconnectAttempt = 0;
                    }
                    notifyState();
                    notifyListener();
                } catch (Exception ignored) { }
            }
        }, "vpn-watchdog");
        t.setDaemon(true);
        t.start();
    }

    private void scheduleBackoff() {
        reconnectAttempt++;
        nextAttemptMs = System.currentTimeMillis()
                + Logic.backoffSeconds(reconnectAttempt) * 1000L;
    }

    private void reconnectActive() {
        String id = prefs.getString("active", null);
        ProfileStore.Profile p = new ProfileStore(app).byId(id);
        if (p == null) return;
        lastReconnectMs = System.currentTimeMillis();
        scheduleBackoff();
        connect(p);
    }

    /** Switch to next fastest saved profile; blackhole first if kill switch on. */
    public void failover() {
        synchronized (this) { if (switching) return; switching = true; }
        failoverLocked();
    }
    private void failoverLocked() {
        java.util.List<ProfileStore.Profile> all = new ProfileStore(app).list();
        if (all.isEmpty()) { switching = false; return; }
        ProfileStore.Profile next = null;
        long bestPing = Long.MAX_VALUE;
        // Failover pool: only profiles the user ticked (default all).
        java.util.List<ProfileStore.Profile> pool = new java.util.ArrayList<>();
        for (ProfileStore.Profile cand : all) if (cand.inPool) pool.add(cand);
        if (pool.isEmpty()) { switching = false; reconnectActive(); return; }
        long nowMs = System.currentTimeMillis();
        for (ProfileStore.Profile cand : pool) {
            if (cand.id.equals(currentProfileId) && pool.size() > 1) continue;
            long ping = prefs.getLong("ping_" + cand.id, -1);
            long pingAt = prefs.getLong("ping_at_" + cand.id, 0);
            long score = Logic.candidateScore(ping, nowMs - pingAt, cand.country);
            if (score < bestPing) { bestPing = score; next = cand; }
        }
        if (next == null) next = all.get(0);
        if (!new AppSettings(app).autoFailover() || next.id.equals(currentProfileId)) {
            switching = false;
            reconnectActive();
            return;
        }
        final ProfileStore.Profile target = next;
        AppLog.log(app, "Failover: switching to " + target.name);
        Notify.update(app, "Aegis VPN — Switching server",
                "Old server stopped answering. Moving to " + target.name
                        + " — traffic blocked during switch.", true);
        final long gen = opGeneration;
        exec.execute(() -> {
            try {
                // User disconnected/paused while failover was queued:
                // never resurrect the VPN behind their back.
                if (gen != opGeneration
                        || !prefs.getBoolean("desired_connected", false)) {
                    switching = false; return;
                }
                intentionalDown = true;
                recordSession();
                // Start blackhole FIRST: Android allows one VPN, so this
                // atomically replaces the dying tunnel with blocked
                // traffic. (Old order — tunnel down, then blackhole —
                // left a leak window with the real IP exposed.)
                if (isKillSwitchOn()) {
                    startBlackhole();
                    Thread.sleep(600);
                } else {
                    try { backend.setState(tunnel, Tunnel.State.DOWN, null); }
                    catch (Exception ignored) { }
                }
                tunnelUp = false;
                lastReconnectMs = System.currentTimeMillis();
                scheduleBackoff();
                switching = false;
                if (gen == opGeneration
                        && prefs.getBoolean("desired_connected", false))
                    connect(target);
            } catch (Exception e) {
                switching = false;
            }
        });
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
                            // The VPN network itself becoming "default" is
                            // not an underlying network change; treating it
                            // as one caused false stale/failover churn.
                            try {
                                android.net.ConnectivityManager cm2 =
                                        (android.net.ConnectivityManager) app
                                        .getSystemService(Context.CONNECTIVITY_SERVICE);
                                android.net.NetworkCapabilities cap = cm2 == null
                                        ? null : cm2.getNetworkCapabilities(network);
                                if (cap != null && cap.hasTransport(
                                        android.net.NetworkCapabilities.TRANSPORT_VPN))
                                    return;
                            } catch (Exception ignored) { }
                            networkChangedMs = System.currentTimeMillis();
                            // Auto-connect on mobile data if user enabled it
                            if (new AppSettings(app).autoMobile()
                                    && "Mobile data".equals(networkType())
                                    && !prefs.getBoolean("desired_connected", false)
                                    && !isTunnelUp()
                                    && android.net.VpnService.prepare(app) == null) {
                                ProfileStore.Profile mp = new ProfileStore(app)
                                        .byId(prefs.getString("active", null));
                                if (mp != null) { AppLog.log(app,"Auto-connect on mobile data"); connect(mp); }
                            }
                            // Network came back / changed: if user wanted VPN and
                            // tunnel is down (and not trusted-paused), reconnect.
                            if (prefs.getBoolean("desired_connected", false)
                                    && !trustedPause && !isTunnelUp()
                                    && System.currentTimeMillis() - lastNetRecoverMs > 10000
                                    && android.net.VpnService.prepare(app) == null) {
                                lastNetRecoverMs = System.currentTimeMillis();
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
        // Restore persisted session identity after process death
        // (swipe-away / OEM kill): status must not forget which server
        // was connected or when the session started.
        currentProfileId = prefs.getString("active", null);
        ProfileStore.Profile restored = new ProfileStore(app).byId(currentProfileId);
        if (restored != null) currentProfileName = restored.name;
        sessionStartMs = prefs.getLong("session_start", 0);
        trustedPause = prefs.getBoolean("trusted_pause", false);
        startWatchdog();
        GoBackend.setAlwaysOnCallback(() -> {
            // Android Always-on restarted our VPN service: reconnect last profile.
            String id = prefs.getString("active", null);
            ProfileStore.Profile p = new ProfileStore(app).byId(id);
            if (p != null) connect(p);
        });
        // Process (re)started while user wanted VPN: recover instead of
        // sitting broken until the app is opened.
        if (prefs.getBoolean("desired_connected", false)) {
            // Guardian even while paused: watchdog owns pause auto-resume,
            // so process death/boot during a pause must not lose it.
            VpnGuardianService.start(app);
            if (pauseUntilMs() <= System.currentTimeMillis()) {
                exec.execute(() -> {
                    try { Thread.sleep(2000); } catch (Exception ignored) { }
                    recoverIfNeeded("process restart");
                });
            }
        }
    }

    public void onGuardianStarted() {
        if (prefs.getBoolean("desired_connected", false))
            recoverIfNeeded("guardian start");
    }

    /** Verify tunnel truth; reconnect/failover if wanted but not healthy. */
    public void recoverIfNeeded(String why) {
        if (!prefs.getBoolean("desired_connected", false) || trustedPause
                || switching) return;
        if (pauseUntilMs() > System.currentTimeMillis()) return;
        if (android.net.VpnService.prepare(app) != null) return;
        int h = health();
        if (h == HEALTH_CONNECTED || h == HEALTH_CONNECTING) return;
        AppLog.log(app, "Recovery (" + why + "): health=" + h + " — reconnecting");
        if (h == HEALTH_STALE || h == HEALTH_BLOCKED) failover();
        else reconnectActive();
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

    /** Effective kill switch: armed setting and not suspended by an explicit
     *  user "Disconnect — restore internet" (re-arms on next connect). */
    public boolean isKillSwitchOn() {
        return prefs.getBoolean("killswitch", true)
                && !prefs.getBoolean("kill_suspended", false);
    }
    public boolean isBlocked() { return BlackholeService.isRunning(); }
    public String lastError() { return lastError; }
    public String currentProfileId() { return currentProfileId; }

    public void setKillSwitch(boolean on) {
        prefs.edit().putBoolean("killswitch", on)
                .putBoolean("kill_suspended", false).apply();
        if (!on) {
            // Explicit user disarm: the only way traffic is unblocked.
            stopBlackhole();
            prefs.edit().putBoolean("kill_revoked", false).apply();
        } else if (!isTunnelUp()) {
            startBlackhole();
        }
        notifyState();
        notifyListener();
    }

    public void connect(ProfileStore.Profile p) {
        // Desired state synchronously: a queued disconnect/pause after
        // this wins, and watchdog retries even if first attempt fails.
        prefs.edit().putBoolean("kill_suspended", false).remove("pause_until")
                .putBoolean("trusted_pause", false)
                .putString("active", p.id)
                .putBoolean("desired_connected", true).apply();
        trustedPause = false;
        final long gen = ++opGeneration;
        exec.execute(() -> {
            if (gen != opGeneration) return; // superseded by disconnect/pause
            try {
                lastError = null;
                currentProfileId = p.id;
                currentProfileName = p.name;
                // Do NOT stop the blackhole first: that opened a leak
                // window (real IP visible) on every reconnect. Bringing
                // the WireGuard TUN up replaces the blackhole atomically.
                String effective = new AppSettings(app).applyTo(p.conf);
                Config config = Config.parse(new ByteArrayInputStream(
                        effective.getBytes(StandardCharsets.UTF_8)));
                intentionalDown = false;
                backend.setState(tunnel, Tunnel.State.UP, config);
                tunnelUp = true;
                trustedPause = false;
                sessionStartMs = System.currentTimeMillis();
                prefs.edit().putLong("session_start", sessionStartMs).apply();
                stopBlackhole(); // TUN already replaced it; stop its service
                VpnGuardianService.start(app);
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

    /** Explicit user disconnect that ALWAYS restores internet immediately:
     *  tunnel down, blackhole stopped, desired-connected cleared, kill
     *  switch suspended until next connect. Never traps the user. */
    public void disconnectAndRestore() {
        opGeneration++;
        prefs.edit().putBoolean("desired_connected", false)
                .putBoolean("trusted_pause", false)
                .putBoolean("kill_suspended", true)
                .remove("pause_until").apply();
        trustedPause = false;
        switching = false;
        exec.execute(() -> {
            recordSession();
            intentionalDown = true;
            try { backend.setState(tunnel, Tunnel.State.DOWN, null); }
            catch (Exception ignored) { }
            tunnelUp = false;
            sessionStartMs = 0;
            prefs.edit().remove("session_start").apply();
            stopBlackhole();
            VpnGuardianService.stop(app);
            AppLog.log(app, "Disconnected by user — internet restored "
                    + "(real IP visible, kill switch re-arms on next connect)");
            notifyState();
            notifyListener();
        });
    }

    /** Reconnect the active profile now (from blocked/reconnecting/paused). */
    public void reconnectNow() {
        prefs.edit().putBoolean("kill_suspended", false).remove("pause_until")
                .putBoolean("trusted_pause", false).apply();
        trustedPause = false;
        nextAttemptMs = 0;
        reconnectAttempt = 0;
        ProfileStore.Profile p = new ProfileStore(app).byId(prefs.getString("active", null));
        if (p != null) connect(p);
        else notifyListener();
    }

    /** Simulated sudden drop (Kill Switch Test): with kill switch armed
     *  this BLOCKS traffic, exactly like a real unexpected drop. */
    public void simulateDrop() { disconnect(); }
    public void disconnect() {
        opGeneration++;
        exec.execute(() -> {
            recordSession();
            intentionalDown = false;
            try {
                backend.setState(tunnel, Tunnel.State.DOWN, null);
            } catch (Exception ignored) { }
            tunnelUp = false;
            sessionStartMs = 0;
            prefs.edit().remove("session_start").apply();
            AppLog.log(app, "Disconnected by user"
                    + (isKillSwitchOn() ? " (kill switch blocking)" : ""));
            prefs.edit().putBoolean("desired_connected", false).apply();
            if (Logic.killAction(isKillSwitchOn(), false, false)
                    == Logic.KillAction.BLOCK_TRAFFIC) startBlackhole();
            notifyState();
            notifyListener();
        });
    }

    /** Timed pause: tunnel down WITHOUT blackhole (user warned), auto-resume. */
    public void pauseTimed(int minutes) {
        opGeneration++;
        long until = System.currentTimeMillis() + minutes * 60000L;
        prefs.edit().putLong("pause_until", until)
                .putBoolean("trusted_pause", false).apply();
        trustedPause = true;
        exec.execute(() -> {
            recordSession();
            intentionalDown = true;
            try { backend.setState(tunnel, Tunnel.State.DOWN, null); }
            catch (Exception ignored) { }
            tunnelUp = false; sessionStartMs = 0;
            stopBlackhole();
            AppLog.log(app, "VPN paused for " + minutes + " min (kill switch NOT blocking)");
            notifyState();
            notifyListener();
        });
    }
    public long pauseUntilMs() { return prefs.getLong("pause_until", 0); }
    public void resumeNow() {
        prefs.edit().remove("pause_until").putBoolean("trusted_pause", false).apply();
        trustedPause = false;
        reconnectActive();
    }

    /** Trusted Wi-Fi pause: disconnect WITHOUT blackholing (user opted in). */
    public void pauseForTrustedWifi() {
        opGeneration++;
        trustedPause = true;
        prefs.edit().putBoolean("trusted_pause", true).apply();
        exec.execute(() -> {
            recordSession();
            intentionalDown = true;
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
        if (intentionalDown) { intentionalDown = false; return; }
        recordSession();
        sessionStartMs = 0;
        AppLog.log(app, "Tunnel dropped unexpectedly"
                + (isKillSwitchOn() ? " — kill switch blocking traffic" : ""));
        // Unexpected drop: fail closed immediately if kill switch is armed.
        if (!trustedPause && Logic.killAction(isKillSwitchOn(), false, false)
                == Logic.KillAction.BLOCK_TRAFFIC) startBlackhole();
        notifyState();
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
        } catch (Exception e) {
            // Fail-open must never be silent.
            prefs.edit().putBoolean("kill_revoked", true).apply();
            AppLog.log(app, "Kill switch could NOT start blocking: "
                    + e.getClass().getSimpleName());
            notifyState();
        }
    }

    public void stopBlackhole() {
        Intent i = new Intent(app, BlackholeService.class)
                .setAction(BlackholeService.ACTION_STOP);
        try { app.startService(i); } catch (Exception ignored) { }
        app.stopService(new Intent(app, BlackholeService.class));
    }
}
