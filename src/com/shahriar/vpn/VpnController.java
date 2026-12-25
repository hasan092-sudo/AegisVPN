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

    private static volatile VpnController instance;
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
    // Atomic generation: every user/automation transition increments it
    // BEFORE writing prefs, under transitionLock, so a disconnect issued
    // during a connect always wins and the connect task can tell it was
    // superseded even after backend.setState returns.
    private final java.util.concurrent.atomic.AtomicLong opGeneration =
            new java.util.concurrent.atomic.AtomicLong(0);
    private final Object transitionLock = new Object();
    // Serialises backend UP/DOWN calls themselves: a generation check
    // alone cannot stop a queued down transition interleaving between
    // a newer connect's setState(UP) and its superseded-check, tearing
    // the new tunnel down (fail-open). Holding this across
    // check+setState makes each backend transition atomic vs the other.
    private final Object backendLock = new Object();
    private volatile long connectingGen = 0;
    private volatile Logic.UiState cachedUiState = null;
    private volatile long cachedUiAtMs = 0;
    private volatile boolean intentionalDown = false;
    private volatile String lastNotifiedKey = "";
    private volatile long lastNetRecoverMs = 0;
    private final java.util.concurrent.ExecutorService exec =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "vpn-ctl"); t.setDaemon(true); return t;
            });
    // Down transitions (disconnect/pause) run on their OWN executor:
    // queued behind a connect's endpoint DNS they could not restore
    // internet promptly. Generation checks stop a superseded connect
    // from resurrecting after a down transition interleaves with it.
    private final java.util.concurrent.ExecutorService downExec =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "vpn-down"); t.setDaemon(true); return t;
            });
    private final android.os.Handler handler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private volatile Thread watchdogThread = null;
    private volatile long switchingGen = 0;
    private volatile String failoverTargetId = null;
    private volatile Statistics cachedStats = null;
    private volatile long cachedStatsAtMs = 0;
    private volatile long lastDataCheckMs = 0;
    private volatile long trustedMonitorAbsentSinceMs = 0;
    private volatile int lastHealth = HEALTH_OFF;
    private volatile long lastNoProfileAlertMs = 0;
    private volatile long lastAutoMobileEvalMs = 0;

    /** For BlackholeService stale-start/revoke guards; -1 if no
     *  controller exists in this process yet. */
    public static long peekGeneration() {
        VpnController i = instance;
        return i == null ? -1 : i.opGeneration.get();
    }
    public static boolean peekTunnelUp() {
        VpnController i = instance;
        return i != null && i.isTunnelUp();
    }

    /** Explicit Disconnect-restore / kill-switch-test drop: automation
     *  (boot, auto-Wi-Fi, auto-mobile, always-on, failover/recovery)
     *  must not reconnect until a manual connect/resume or the user
     *  explicitly re-enables an automation feature. Distinct from
     *  userSuppressed(): simulate-drop still blackholes. */
    public boolean autoSuppressed() {
        return prefs.getBoolean("auto_connect_suppressed", false)
                || (prefs.getBoolean("kill_suspended", false)
                        && !prefs.getBoolean("desired_connected", false));
    }

    /** Current SSID if it is trusted-only (not always-protect) and the
     *  user has not explicitly resumed/connected on it, else null. */
    public String trustedSsidNow() {
        String ssid = WifiMonitorService.currentSsid(app);
        if (ssid == null) return null;
        AppSettings ws = new AppSettings(app);
        if (!Logic.isTrustedSsid(ssid, ws.trustedSsids())
                || Logic.isTrustedSsid(ssid, ws.alwaysSsids())) return null;
        if (ssid.equals(prefs.getString("trusted_override_ssid", null)))
            return null;
        return ssid;
    }

    private void wakeWatchdog() {
        Thread t = watchdogThread;
        if (t != null) t.interrupt();
    }

    /** Snapshot-and-clear atomically: counters/session start are captured
     *  and cleared under the lock first, so a profile switch, drop and
     *  disconnect racing each other record the session exactly once and
     *  never attribute old counters to the new profile. */
    private boolean isCurrent(long gen) { return gen == opGeneration.get(); }

    /** Run a destructive side effect (blackhole/guardian/prefs) only if
     *  gen is still the latest transition, atomically vs the next
     *  transition's generation increment (which takes transitionLock).
     *  A stale down transition must never stop a newer tunnel's
     *  blackhole/guardian or rewrite its prefs. */
    private boolean runIfCurrent(long gen, Runnable r) {
        synchronized (transitionLock) {
            if (!isCurrent(gen)) return false;
            r.run();
            return true;
        }
    }

    private void recordSession() { recordSession(-1); }

    /** expectedGen >= 0: record only if that transition is still the
     *  latest, checked inside the same lock as the snapshot, so a
     *  stale down task cannot snapshot-and-clear a newer session. */
    private void recordSession(long expectedGen) {
        long start; String name; long rx, tx;
        synchronized (transitionLock) {
            if (expectedGen >= 0 && !isCurrent(expectedGen)) return;
            start = sessionStartMs;
            if (start <= 0) return;
            sessionStartMs = 0;
            name = currentProfileName;
            rx = lastRx; tx = lastTx;
            lastRx = 0; lastTx = 0;
        }
        // Fresh counters only while still current: after a newer
        // connect they would be the NEW tunnel's bytes, misattributed
        // to the old session. The captured lastRx/lastTx stand instead.
        if (expectedGen < 0 || isCurrent(expectedGen)) {
            try {
                Statistics st = statisticsFresh();
                if (st != null) { rx = st.totalRx(); tx = st.totalTx(); }
            } catch (Exception ignored) { }
        }
        new Usage(app).record(start, System.currentTimeMillis(), rx, tx, name);
    }

    /** Backend DOWN only if gen is still latest, atomic vs a newer
     *  connect's UP via backendLock. Returns false when superseded:
     *  the newer tunnel must be left exactly as it is. */
    private boolean downIfCurrent(long gen, boolean intentional, String label) {
        synchronized (backendLock) {
            if (!isCurrent(gen)) {
                AppLog.log(app, label + " superseded by a newer "
                        + "transition — tunnel left untouched");
                return false;
            }
            intentionalDown = intentional;
            try { backend.setState(tunnel, Tunnel.State.DOWN, null); }
            catch (Exception e) {
                AppLog.log(app, label + " tunnel-down failed: "
                        + e.getClass().getSimpleName());
            }
            tunnelUp = false;
            return true;
        }
    }

    public boolean isConnecting() {
        return connectingGen != 0 && connectingGen == opGeneration.get();
    }
    private void invalidateUiCache() {
        cachedUiState = null; cachedUiAtMs = 0;
        cachedStats = null; cachedStatsAtMs = 0;
    }

    /** Shared explicit-off check for every automation path. */
    public boolean userSuppressed() {
        return Logic.userSuppressed(pauseUntilMs(), System.currentTimeMillis(),
                trustedPause || prefs.getBoolean("trusted_pause", false),
                prefs.getBoolean("kill_suspended", false),
                prefs.getBoolean("desired_connected", false));
    }
    public void notifyState() { notifyState(false); }

    /** Dedupe BEFORE widget/tile/notification churn (battery): an
     *  unchanged state costs one cached uiState() and nothing else.
     *  force=true after setting/permission changes. */
    public void notifyState(boolean force) {
        Logic.UiState s = uiState();
        String key = s + "|" + currentProfileName;
        if (!force && key.equals(lastNotifiedKey)) return;
        lastNotifiedKey = key;
        VpnGuardianService.refresh(); // FGS notification must not go stale
        VpnWidget.refreshAll(app);
        try { android.service.quicksettings.TileService.requestListeningState(app,
                new android.content.ComponentName(app, VpnTileService.class)); }
        catch (Exception e) {
            AppLog.log(app, "Tile refresh failed: " + e.getClass().getSimpleName());
        }
        Notify.update(app,
                s == Logic.UiState.CONNECTED ? "Aegis VPN — Connected"
                        : s == Logic.UiState.RECONNECTING ? "Aegis VPN — Reconnecting"
                        : s == Logic.UiState.BLOCKED ? "Aegis VPN — Blocked by Kill Switch"
                        : s == Logic.UiState.WARNING ? "Aegis VPN — Kill Switch warning"
                        : s == Logic.UiState.PAUSED ? "Aegis VPN — Paused"
                        : "Aegis VPN — Off",
                s == Logic.UiState.CONNECTED
                            ? currentProfileName + "  •  handshake " + handshakeAgeSec() + "s ago"
                        : s == Logic.UiState.RECONNECTING
                            ? "Connecting safely — no leak. "
                              + "Tap Disconnect to restore internet."
                        : s == Logic.UiState.BLOCKED
                            ? "Internet is blocked on purpose so your real IP never "
                              + "leaks. Reconnect, or tap Disconnect to restore internet."
                        : s == Logic.UiState.WARNING
                            ? "VPN is down and traffic is NOT blocked — your real "
                              + "IP may be visible. Reconnect now, or tap "
                              + "Disconnect to restore internet."
                        : s == Logic.UiState.PAUSED
                            ? "Paused — real IP is visible. Resume, or tap Disconnect."
                        : "Tap Connect to protect your connection",
                s != Logic.UiState.OFF);
    }

    /** Single source of truth for UI/notification/widget/tile actions. */
    public Logic.UiState uiState() {
        long now = System.currentTimeMillis();
        Logic.UiState cached = cachedUiState;
        if (cached != null && now - cachedUiAtMs < 750) return cached;
        Logic.UiState s = computeUiState(now);
        cachedUiState = s; cachedUiAtMs = now;
        return s;
    }

    private Logic.UiState computeUiState(long now) {
        if (pauseUntilMs() > now
                || trustedPause || prefs.getBoolean("trusted_pause", false))
            return Logic.UiState.PAUSED;
        // Synchronous connecting flag: the moment Connect is tapped the
        // state is RECONNECTING with Disconnect-restore, never stale Off.
        if (isConnecting() || switching) return Logic.UiState.RECONNECTING;
        int h = health();
        if (h == HEALTH_CONNECTED) return Logic.UiState.CONNECTED;
        if (h == HEALTH_STALE || h == HEALTH_CONNECTING) return Logic.UiState.RECONNECTING;
        if (h == HEALTH_BLOCKED) return Logic.UiState.BLOCKED;
        // Fail-open warning: armed + wanted + tunnel down + NOT blocked.
        if (Logic.killFailOpen(isKillSwitchOn(),
                prefs.getBoolean("desired_connected", false),
                prefs.getBoolean("kill_revoked", false),
                isTunnelUp(), isBlocked(), userSuppressed(), isConnecting()))
            return Logic.UiState.WARNING;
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

    /** Sleep length by state (battery): long when simply off, short
     *  only while a wanted tunnel needs stale/blocked detection.
     *  Transitions interrupt the sleep via wakeWatchdog(). */
    private long watchdogSleepMs() {
        long now = System.currentTimeMillis();
        long pauseUntil = prefs.getLong("pause_until", 0);
        if (pauseUntil > now)
            return Math.max(1000, Math.min(60000, pauseUntil - now));
        boolean desired = prefs.getBoolean("desired_connected", false);
        if (!desired && !isTunnelUp() && !isBlocked()) return 120000;
        if (!desired && isBlocked()) return 60000; // kill-test block: no recovery to poll for
        if (trustedPause || prefs.getBoolean("trusted_pause", false))
            return 30000; // Wi-Fi monitor is primary; this is backstop
        if (desired && lastHealth == HEALTH_CONNECTED) return 30000;
        return 15000;
    }

    /** Pause timer expired: convert to trusted pause if still on
     *  trusted Wi-Fi (never reconnect onto it just because a timed
     *  pause ended), else resume if wanted. Returns true if handled. */
    private boolean handleExpiredPause() {
        long pauseUntil = prefs.getLong("pause_until", 0);
        if (pauseUntil <= 0 || System.currentTimeMillis() < pauseUntil)
            return false;
        boolean desired = prefs.getBoolean("desired_connected", false);
        if (desired && trustedSsidNow() != null) {
            prefs.edit().remove("pause_until")
                    .putBoolean("trusted_pause", true).apply();
            trustedPause = true;
            WifiMonitorService.sync(app);
            VpnGuardianService.start(app);
            AppLog.log(app, "Pause timer ended on trusted Wi-Fi — "
                    + "staying paused");
            invalidateUiCache(); notifyState(true); notifyListener();
            return true;
        }
        prefs.edit().remove("pause_until")
                .putBoolean("trusted_pause", false).apply();
        trustedPause = false;
        AppLog.log(app, "Pause timer ended — reconnecting");
        if (desired && !autoSuppressed()) {
            nextAttemptMs = 0;
            reconnectActive();
        }
        return true;
    }

    /** Background watchdog: stale handshake or dead tunnel -> failover/reconnect. */
    private void startWatchdog() {
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(watchdogSleepMs());
                } catch (InterruptedException e) {
                    // Transition woke us: re-evaluate promptly below.
                }
                try {
                    handleExpiredPause();
                    if (pauseUntilMs() > System.currentTimeMillis()) continue;
                    // Cheap tick when off: no usage parse, no statistics,
                    // no notification churn while the user wants no VPN.
                    boolean desiredNow =
                            prefs.getBoolean("desired_connected", false);
                    if (!desiredNow && !isTunnelUp() && !isBlocked()) continue;
                    // Trusted-pause backstop: resume if the current SSID
                    // is known-untrusted / Wi-Fi is gone. Unknown SSID
                    // with Wi-Fi present and monitor running: wait for
                    // the monitor (permission flap must not unpause and
                    // re-pause in a loop). Monitor absent: re-sync it
                    // first, resume only after a grace period.
                    if ((trustedPause || prefs.getBoolean("trusted_pause", false))
                            && desiredNow) {
                        String ssid = WifiMonitorService.currentSsid(app);
                        boolean stillTrusted = trustedSsidNow() != null;
                        if (stillTrusted) {
                            trustedMonitorAbsentSinceMs = 0;
                            continue;
                        }
                        if (!WifiMonitorService.isRunning()) {
                            WifiMonitorService.sync(app);
                            long nowMs = System.currentTimeMillis();
                            if (trustedMonitorAbsentSinceMs == 0)
                                trustedMonitorAbsentSinceMs = nowMs;
                            if (nowMs - trustedMonitorAbsentSinceMs < 45000
                                    && ssid == null
                                    && WifiMonitorService.wifiPresent(app))
                                continue; // grace for monitor to return
                        } else if (ssid == null
                                && WifiMonitorService.wifiPresent(app)) {
                            continue; // unknown SSID: monitor decides
                        }
                        trustedMonitorAbsentSinceMs = 0;
                        AppLog.log(app, "Trusted pause ended — resuming VPN");
                        resumeNow();
                        continue;
                    }
                    // Data-usage alert (once per day), checked at most
                    // every 5 min: parsing usage + statistics every
                    // tick was pure battery cost.
                    if (System.currentTimeMillis() - lastDataCheckMs >= 300000) {
                        lastDataCheckMs = System.currentTimeMillis();
                        try {
                            AppSettings as = new AppSettings(app);
                            if (as.dataAlertMb() > 0) {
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
                                        continue;
                                    }
                                }
                            }
                        } catch (Exception e) {
                            AppLog.log(app, "Watchdog usage check failed: "
                                    + e.getClass().getSimpleName());
                        }
                    }
                    if (!desiredNow || userSuppressed() || autoSuppressed()
                            || switching) continue;
                    // On trusted Wi-Fi without a pause flag (flag lost,
                    // monitor dead): pause instead of reconnecting onto
                    // it — even mid-connect, superseding it.
                    if (trustedSsidNow() != null) {
                        AppLog.log(app, "On trusted Wi-Fi — pausing VPN");
                        pauseForTrustedWifi();
                        continue;
                    }
                    // A connect already in flight (DNS/setState) reads
                    // as health OFF/BLOCKED here: failover/reconnect
                    // now would start a duplicate connect racing it.
                    if (isConnecting()) continue;
                    if (System.currentTimeMillis() < nextAttemptMs) continue;
                    if (android.net.VpnService.prepare(app) != null) continue;
                    int h = health();
                    lastHealth = h;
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
                } catch (Exception e) {
                    AppLog.log(app, "Watchdog tick failed: "
                            + e.getClass().getSimpleName());
                }
            }
        }, "vpn-watchdog");
        t.setDaemon(true);
        watchdogThread = t;
        t.start();
    }

    private void scheduleBackoff() {
        reconnectAttempt++;
        nextAttemptMs = System.currentTimeMillis()
                + Logic.backoffMs(reconnectAttempt, Math.random());
    }

    /** Backoff gate shared by watchdog/recovery/failover/reconnect paths:
     *  none of them may hammer reconnects inside the backoff window. */
    private boolean backoffGateOpen(String why) {
        if (System.currentTimeMillis() < nextAttemptMs) {
            AppLog.log(app, "Reconnect held by backoff (" + why + ")");
            return false;
        }
        return true;
    }

    private void reconnectActive() {
        if (autoSuppressed()) {
            AppLog.log(app, "Reconnect suppressed by explicit disconnect");
            return;
        }
        if (trustedSsidNow() != null
                && prefs.getBoolean("desired_connected", false)) {
            pauseForTrustedWifi();
            return;
        }
        if (isConnecting()) {
            AppLog.log(app, "Reconnect skipped: connect already in progress");
            return;
        }
        if (!backoffGateOpen("reconnectActive")) return;
        String id = prefs.getString("active", null);
        ProfileStore.Profile p = new ProfileStore(app).byId(id);
        if (p == null) {
            // No profile to reconnect: back off (no hot loop) and tell
            // the user instead of silently sitting unprotected.
            scheduleBackoff();
            AppLog.log(app, "Reconnect impossible: no active profile saved");
            if (prefs.getBoolean("desired_connected", false)
                    && System.currentTimeMillis() - lastNoProfileAlertMs > 600000) {
                lastNoProfileAlertMs = System.currentTimeMillis();
                Notify.alert(app, "Aegis VPN — No server profile",
                        "VPN cannot reconnect because no server profile is "
                        + "saved. Open Aegis VPN and import a config.");
            }
            notifyState(true);
            return;
        }
        lastReconnectMs = System.currentTimeMillis();
        scheduleBackoff();
        connect(p);
    }

    /** Switch to next fastest saved profile; blackhole first if kill switch on. */
    public void failover() {
        if (isConnecting()) {
            AppLog.log(app, "Failover skipped: connect already in progress");
            return;
        }
        if (autoSuppressed() || userSuppressed()
                || !prefs.getBoolean("desired_connected", false)) return;
        if (!backoffGateOpen("failover")) return;
        // Capture generation BEFORE selection: a manual connect /
        // disconnect issued during selection must supersede failover,
        // not be captured as failover's own generation.
        final long gen = opGeneration.get();
        synchronized (transitionLock) {
            if (switching) return;
            switching = true;
            switchingGen = gen;
        }
        invalidateUiCache();
        failoverLocked(gen);
    }

    private void clearSwitching(long gen) {
        synchronized (transitionLock) {
            // Only the failover that owns the flag may clear it; a
            // superseded failover must not clear a newer one's flag.
            if (switchingGen == gen) {
                switching = false;
                failoverTargetId = null;
            }
        }
    }

    private void failoverLocked(final long gen) {
        java.util.List<ProfileStore.Profile> all = new ProfileStore(app).list();
        if (all.isEmpty()) {
            clearSwitching(gen);
            scheduleBackoff();
            AppLog.log(app, "Failover impossible: no profiles saved");
            if (prefs.getBoolean("desired_connected", false))
                Notify.alert(app, "Aegis VPN — No server profile",
                        "VPN cannot reconnect because no server profile is "
                        + "saved. Open Aegis VPN and import a config.");
            notifyState(true);
            return;
        }
        ProfileStore.Profile next = null;
        long bestPing = Long.MAX_VALUE;
        // Failover pool: only profiles the user ticked (default all).
        java.util.List<ProfileStore.Profile> pool = new java.util.ArrayList<>();
        for (ProfileStore.Profile cand : all) if (cand.inPool) pool.add(cand);
        if (pool.isEmpty()) { clearSwitching(gen); reconnectActive(); return; }
        long nowMs = System.currentTimeMillis();
        for (ProfileStore.Profile cand : pool) {
            if (cand.id.equals(currentProfileId) && pool.size() > 1) continue;
            long ping = prefs.getLong("ping_" + cand.id, -1);
            long pingAt = prefs.getLong("ping_at_" + cand.id, 0);
            long score = Logic.candidateScore(ping, nowMs - pingAt, cand.country);
            if (score < bestPing) { bestPing = score; next = cand; }
        }
        if (next == null) next = pool.get(0);
        if (!new AppSettings(app).autoFailover() || next.id.equals(currentProfileId)) {
            clearSwitching(gen);
            reconnectActive();
            return;
        }
        if (gen != opGeneration.get() || autoSuppressed()
                || userSuppressed()
                || !prefs.getBoolean("desired_connected", false)) {
            clearSwitching(gen);
            return;
        }
        final ProfileStore.Profile target = next;
        failoverTargetId = target.id;
        AppLog.log(app, "Failover: switching to " + target.name);
        Notify.update(app, "Aegis VPN — Switching server",
                "Old server stopped answering. Moving to " + target.name
                        + " — traffic blocked during switch.", true);
        exec.execute(() -> {
            try {
                // User disconnected/paused while failover was queued:
                // never resurrect the VPN behind their back.
                if (gen != opGeneration.get() || userSuppressed()
                        || autoSuppressed()
                        || !prefs.getBoolean("desired_connected", false)) {
                    clearSwitching(gen); return;
                }
                // Deleted-target race: profile deleted while queued.
                ProfileStore.Profile fresh =
                        new ProfileStore(app).byId(target.id);
                if (fresh == null) {
                    AppLog.log(app, "Failover target deleted — "
                            + "reconnecting active profile instead");
                    clearSwitching(gen);
                    nextAttemptMs = 0;
                    reconnectActive();
                    return;
                }
                recordSession(gen);
                // Tunnel profile becomes the target BEFORE blackhole, so
                // split-tunnel rules are the target's, not the old one's.
                // Guarded: a stale failover must not rewrite the tunnel
                // profile of a newer connect.
                if (!runIfCurrent(gen, () -> prefs.edit()
                        .putString("tunnel_profile", fresh.id).apply())) {
                    clearSwitching(gen); return;
                }
                // Start blackhole FIRST: Android allows one VPN, so this
                // atomically replaces the dying tunnel with blocked
                // traffic. (Old order — tunnel down, then blackhole —
                // left a leak window with the real IP exposed.)
                // Both branches generation-guarded: a manual connect
                // issued while failover queued must not be replaced /
                // torn down by this stale switch (fail-open).
                if (isKillSwitchOn()) {
                    if (!runIfCurrent(gen, () -> startBlackhole(true))) {
                        clearSwitching(gen); return;
                    }
                    Thread.sleep(600);
                } else if (!downIfCurrent(gen, true, "Failover")) {
                    clearSwitching(gen); return;
                }
                if (gen != opGeneration.get() || userSuppressed()
                        || autoSuppressed()
                        || !prefs.getBoolean("desired_connected", false)) {
                    clearSwitching(gen);
                    return;
                }
                tunnelUp = false;
                lastReconnectMs = System.currentTimeMillis();
                scheduleBackoff();
                clearSwitching(gen);
                // Re-check deletion after the blackhole wait; connect()
                // also verifies, but reconnecting active here recovers
                // instead of sitting blocked on a deleted target.
                ProfileStore.Profile fresh2 =
                        new ProfileStore(app).byId(target.id);
                if (fresh2 == null) {
                    AppLog.log(app, "Failover target deleted during switch");
                    nextAttemptMs = 0;
                    reconnectActive();
                    return;
                }
                connect(fresh2);
            } catch (Exception e) {
                clearSwitching(gen);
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
            if (tunnelUp) {
                // Real tunnel up: clear kill_revoked, but NOT
                // blackhole_superseded — the blackhole's onRevoke may
                // not have arrived yet, and clearing it first made a
                // normal reconnect flag a spurious kill_revoked.
                // BlackholeService's sequence check is authoritative.
                prefs.edit().putBoolean("kill_revoked", false).apply();
                lastHealth = HEALTH_CONNECTING;
            }
            invalidateUiCache();
            if (wasUp && !tunnelUp) onTunnelDropped();
            if (tunnelUp) {
                // UP transition refreshes widget+tile immediately, even
                // if notifyState dedupe would skip an unchanged key.
                VpnWidget.refreshAll(app);
                try {
                    android.service.quicksettings.TileService
                            .requestListeningState(app,
                            new android.content.ComponentName(app,
                                    VpnTileService.class));
                } catch (Exception e) {
                    AppLog.log(app, "Tile refresh on UP failed: "
                            + e.getClass().getSimpleName());
                }
            }
            notifyState();
            notifyListener();
        }
    };

    private VpnController(Context ctx) {
        app = ctx.getApplicationContext();
        backend = new GoBackend(app);
        prefs = app.getSharedPreferences("shahriar_vpn", Context.MODE_PRIVATE);
        // Publish BEFORE any callback/watchdog/handleExpiredPause work:
        // those paths call VpnController.get() re-entrantly (notify ->
        // Notify.update -> get, expired pause -> reconnect -> notify),
        // and with instance still null get() built a SECOND controller
        // whose constructor re-entered the same path — recursion /
        // double watchdog / double connect on the very first get()
        // after a pause expired while the process was dead. app,
        // backend, prefs and the executors are already initialised,
        // so re-entrant callers see a usable controller; get() clears
        // this again if construction below throws.
        instance = this;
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
                            } catch (Exception e) {
                                AppLog.log(app, "Network callback check failed: "
                                        + e.getClass().getSimpleName());
                            }
                            networkChangedMs = System.currentTimeMillis();
                            wakeWatchdog();
                            evaluateAutoMobile("network-available");
                            // Type may not have settled at onAvailable
                            // (still reads Wi-Fi): re-check shortly, or
                            // the Wi-Fi->mobile transition is missed.
                            handler.postDelayed(() ->
                                    evaluateAutoMobile("network-settled"), 2000);
                            // Network came back / changed: if user wanted VPN and
                            // tunnel is down (and not trusted-paused), reconnect.
                            if (prefs.getBoolean("desired_connected", false)
                                    && !userSuppressed() && !autoSuppressed()
                                    && !isConnecting()
                                    && trustedSsidNow() == null && !isTunnelUp()
                                    && backoffGateOpen("network-change")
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
                        @Override public void onCapabilitiesChanged(
                                android.net.Network network,
                                android.net.NetworkCapabilities caps) {
                            if (caps.hasTransport(android.net.NetworkCapabilities
                                    .TRANSPORT_VPN)) return;
                            // Validated/transport change can be the
                            // moment mobile becomes usable.
                            evaluateAutoMobile("capabilities");
                        }
                        @Override public void onLost(android.net.Network network) {
                            handler.postDelayed(() ->
                                    evaluateAutoMobile("network-lost"), 1500);
                            wakeWatchdog();
                        }
                    });
        } catch (Exception e) {
            AppLog.log(app, "Network callback registration failed: "
                    + e.getClass().getSimpleName());
        }
        // Restore persisted session identity after process death
        // (swipe-away / OEM kill): status must not forget which server
        // was connected or when the session started.
        currentProfileId = prefs.getString("tunnel_profile", null);
        if (currentProfileId == null)
            currentProfileId = prefs.getString("active", null);
        ProfileStore.Profile restored = new ProfileStore(app).byId(currentProfileId);
        if (restored != null) currentProfileName = restored.name;
        sessionStartMs = prefs.getLong("session_start", 0);
        trustedPause = prefs.getBoolean("trusted_pause", false);
        startWatchdog();
        GoBackend.setAlwaysOnCallback(() -> {
            // Android Always-on restarted our VPN service: reconnect last
            // profile — unless the user explicitly paused/disconnected
            // (incl. kill-switch-test drop) or is on trusted Wi-Fi.
            if (userSuppressed() || autoSuppressed()) {
                AppLog.log(app, "Always-on restart ignored: user paused/off");
                return;
            }
            if (trustedSsidNow() != null
                    && prefs.getBoolean("desired_connected", false)) {
                pauseForTrustedWifi();
                return;
            }
            if (isConnecting() || isTunnelUp()) return; // no duplicate
            String id = prefs.getString("active", null);
            ProfileStore.Profile p = new ProfileStore(app).byId(id);
            if (p != null) connect(p);
        });
        // Pause expired while process was dead: handle before recovery
        // so recovery cannot reconnect onto trusted Wi-Fi.
        handleExpiredPause();
        // Auto-mobile already on mobile at process start (no transition
        // will fire): evaluate once, delayed for network settling.
        handler.postDelayed(() -> evaluateAutoMobile("process-start"), 1500);
        // Process (re)started while user wanted VPN: recover instead of
        // sitting broken until the app is opened.
        if (prefs.getBoolean("desired_connected", false)
                || BlackholeService.isRunning()) {
            // Guardian even while paused/blocked: watchdog owns pause
            // auto-resume and blocked recovery.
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
        evaluateAutoMobile("guardian-start");
    }

    /** Auto-connect on mobile data. Evaluated on network available /
     *  capabilities / lost / Wi-Fi lost / process & guardian start, so
     *  no single missed transition leaves it dead. Never after an
     *  explicit Disconnect-restore or kill-switch-test drop, never
     *  while paused/trusted/blocked/connecting/desired. */
    public void evaluateAutoMobile(String why) {
        try {
            if (!new AppSettings(app).autoMobile()) return;
            long nowMs = System.currentTimeMillis();
            if (nowMs - lastAutoMobileEvalMs < 1000) return;
            lastAutoMobileEvalMs = nowMs;
            if (autoSuppressed() || userSuppressed()) return;
            if (prefs.getBoolean("desired_connected", false)) return;
            if (isTunnelUp() || isConnecting() || switching) return;
            if (!"Mobile data".equals(networkType())) return;
            if (trustedSsidNow() != null) return;
            if (android.net.VpnService.prepare(app) != null) return;
            ProfileStore.Profile mp = new ProfileStore(app)
                    .byId(prefs.getString("active", null));
            if (mp == null) return;
            AppLog.log(app, "Auto-connect on mobile data (" + why + ")");
            connect(mp);
        } catch (Exception e) {
            AppLog.log(app, "Auto-mobile check failed: "
                    + e.getClass().getSimpleName());
        }
    }

    /** Verify tunnel truth; reconnect/failover if wanted but not healthy. */
    public void recoverIfNeeded(String why) {
        if (!prefs.getBoolean("desired_connected", false) || userSuppressed()
                || autoSuppressed() || switching) return;
        if (trustedSsidNow() != null) {
            AppLog.log(app, "Recovery (" + why + "): on trusted Wi-Fi — pausing");
            pauseForTrustedWifi();
            return;
        }
        if (isConnecting()) return; // duplicate-connect guard
        if (android.net.VpnService.prepare(app) != null) {
            // Consent missing: cannot tunnel or blackhole. Keep guardian
            // alive, flag fail-open warning, never silently sit exposed.
            AppLog.log(app, "Recovery (" + why + "): VPN consent missing — "
                    + "cannot reconnect or block; open the app to grant it");
            if (isKillSwitchOn())
                prefs.edit().putBoolean("kill_revoked", true).apply();
            VpnGuardianService.start(app);
            notifyState(true);
            return;
        }
        if (!backoffGateOpen("recover:" + why)) return;
        int h = health();
        if (h == HEALTH_CONNECTED || h == HEALTH_CONNECTING) return;
        AppLog.log(app, "Recovery (" + why + "): health=" + h + " — reconnecting");
        if (h == HEALTH_STALE || h == HEALTH_BLOCKED) failover();
        else reconnectActive();
    }

    public static synchronized VpnController get(Context ctx) {
        if (instance == null) {
            try {
                // Constructor publishes itself early (re-entry guard);
                // this assignment covers the normal completion path.
                instance = new VpnController(ctx);
            } catch (RuntimeException e) {
                instance = null; // never hand out a half-built controller
                throw e;
            }
        }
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

    /** Raw kill-switch setting (export/backup), ignoring suspension. */
    public boolean killSwitchSetting() {
        return prefs.getBoolean("killswitch", true);
    }

    public void setKillSwitch(boolean on) {
        synchronized (transitionLock) {
            android.content.SharedPreferences.Editor e =
                    prefs.edit().putBoolean("killswitch", on);
            // Disarming ends any kill-switch-test block for good: a
            // later re-arm + reboot must not resurrect that old block.
            if (!on) e.putBoolean("kill_test_block", false);
            // Arming while explicitly off must not erase the explicit-off
            // suppression (automation would reconnect behind the user).
            if (on && prefs.getBoolean("desired_connected", false))
                e.putBoolean("kill_suspended", false);
            e.apply();
        }
        invalidateUiCache();
        if (!on) {
            // Explicit user disarm: the only way traffic is unblocked.
            stopBlackhole();
            prefs.edit().putBoolean("kill_revoked", false).apply();
        } else if (!isTunnelUp() && !isConnecting() && !switching
                && prefs.getBoolean("desired_connected", false)
                && !userSuppressed()) {
            // Block immediately only when a connection is actually wanted
            // and down. Paused/trusted/connecting/off: no blackhole now —
            // the watchdog arms it if the tunnel later drops while wanted.
            startBlackhole();
        } else if (isTunnelUp()) {
            prefs.edit().putBoolean("kill_revoked", false).apply();
        }
        if (on && prefs.getBoolean("desired_connected", false))
            VpnGuardianService.start(app);
        wakeWatchdog();
        Notify.forceRefresh(app);
        notifyState(true);
        notifyListener();
    }

    /**
     * Resolve hostname endpoints (EVERY peer, not just the first)
     * through the underlying (non-VPN) network before establish,
     * rewriting each Endpoint to its resolved IP for this connect only.
     * This is why the blackhole does NOT need to disallow our own
     * package: reconnect DNS works even while our own traffic is
     * blackholed, and an IP check while blocked stays truthfully
     * blocked. Hard overall deadline: getAllByName has no timeout and
     * previously hung the single connect executor indefinitely,
     * queueing disconnect behind it. Falls back per-peer to the
     * original hostname on failure/timeout.
     */
    private String resolveEndpointUnderlying(String conf, long gen) {
        if (!isBlocked() && !isTunnelUp()) return conf;
        try {
            // Collect peer endpoints in order.
            java.util.List<String> endpoints = new java.util.ArrayList<>();
            boolean inPeer = false;
            for (String raw : conf.split("\\R")) {
                String t = raw.trim();
                if (t.startsWith("[")) {
                    inPeer = t.equalsIgnoreCase("[Peer]");
                    continue;
                }
                if (!inPeer) continue;
                int eq = t.indexOf('=');
                if (eq > 0 && t.substring(0, eq).trim()
                        .equalsIgnoreCase("Endpoint"))
                    endpoints.add(t.substring(eq + 1).trim());
            }
            if (endpoints.isEmpty()) return conf;
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                    app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return conf;
            // Underlying networks, validated first.
            java.util.List<android.net.Network> nets = new java.util.ArrayList<>();
            for (android.net.Network n : cm.getAllNetworks()) {
                android.net.NetworkCapabilities cap = cm.getNetworkCapabilities(n);
                if (cap == null || cap.hasTransport(
                        android.net.NetworkCapabilities.TRANSPORT_VPN)
                        || !cap.hasCapability(
                                android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET))
                    continue;
                if (cap.hasCapability(android.net.NetworkCapabilities
                        .NET_CAPABILITY_VALIDATED)) nets.add(0, n);
                else nets.add(n);
            }
            if (nets.isEmpty()) return conf;
            long deadline = System.currentTimeMillis() + 5000;
            java.util.Map<String, String> resolved = new java.util.HashMap<>();
            for (String ep : endpoints) {
                if (gen != opGeneration.get()) return conf; // superseded
                String host = Logic.endpointHost(ep);
                int port = Logic.endpointPort(ep);
                if (host.isEmpty() || port < 0 || Logic.isIpAddress(host))
                    continue;
                if (resolved.containsKey(host)) continue;
                String ip = resolveHostTimed(nets, host, deadline, gen);
                if (ip != null) resolved.put(host, ip);
            }
            if (resolved.isEmpty()) return conf;
            // Rewrite each peer's Endpoint line with its own resolved IP.
            java.util.List<String> out = new java.util.ArrayList<>();
            inPeer = false;
            int peerIdx = -1;
            for (String raw : conf.split("\\R", -1)) {
                String t = raw.trim();
                if (t.startsWith("[")) {
                    inPeer = t.equalsIgnoreCase("[Peer]");
                    if (inPeer) peerIdx++;
                    out.add(raw);
                    continue;
                }
                int eq = t.indexOf('=');
                if (inPeer && eq > 0 && t.substring(0, eq).trim()
                        .equalsIgnoreCase("Endpoint")
                        && peerIdx >= 0 && peerIdx < endpoints.size()) {
                    String ep = endpoints.get(peerIdx);
                    String host = Logic.endpointHost(ep);
                    int port = Logic.endpointPort(ep);
                    String ip = resolved.get(host);
                    if (ip != null && port >= 0) {
                        String newEp = ip.contains(":")
                                ? "[" + ip + "]:" + port : ip + ":" + port;
                        out.add("Endpoint = " + newEp);
                        continue;
                    }
                }
                out.add(raw);
            }
            AppLog.log(app, "Endpoint(s) resolved via underlying network ("
                    + resolved.size() + " host(s))");
            return String.join("\n", out);
        } catch (Exception e) {
            AppLog.log(app, "Endpoint pre-resolve failed (using hostname): "
                    + e.getClass().getSimpleName());
            return conf;
        }
    }

    /** getAllByName on a daemon thread under the shared deadline; a
     *  hung resolver can no longer hang connect/disconnect. */
    private String resolveHostTimed(java.util.List<android.net.Network> nets,
            String host, long deadlineMs, long gen) {
        for (android.net.Network n : nets) {
            long remaining = deadlineMs - System.currentTimeMillis();
            if (remaining <= 250 || gen != opGeneration.get()) return null;
            final java.util.concurrent.atomic.AtomicReference<String> result =
                    new java.util.concurrent.atomic.AtomicReference<>();
            Thread t = new Thread(() -> {
                try {
                    java.net.InetAddress[] addrs = n.getAllByName(host);
                    java.net.InetAddress pick = null;
                    for (java.net.InetAddress a : addrs)
                        if (a instanceof java.net.Inet4Address) { pick = a; break; }
                    if (pick == null && addrs.length > 0) pick = addrs[0];
                    if (pick != null) result.set(pick.getHostAddress());
                } catch (Exception ignored) { }
            }, "endpoint-dns");
            t.setDaemon(true);
            t.start();
            try { t.join(remaining); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
            if (result.get() != null) return result.get();
            if (t.isAlive()) {
                AppLog.log(app, "Endpoint DNS timed out — using hostname");
                return null; // deadline spent; do not try more networks
            }
        }
        return null;
    }

    public void connect(ProfileStore.Profile p) {
        if (p == null || new ProfileStore(app).byId(p.id) == null) {
            // Deleted-target: never resurrect a deleted profile as
            // active/desired.
            AppLog.log(app, "Connect ignored: profile no longer exists");
            Notify.alert(app, "Aegis VPN — No server profile",
                    "That server profile was deleted. Open Aegis VPN "
                    + "and choose another server.");
            notifyState(true);
            notifyListener();
            return;
        }
        final long gen;
        synchronized (transitionLock) {
            // Generation increments BEFORE prefs: a disconnect issued
            // after this call always supersedes this connect.
            gen = opGeneration.incrementAndGet();
            connectingGen = gen;
            android.content.SharedPreferences.Editor e = prefs.edit()
                    .putBoolean("kill_suspended", false).remove("pause_until")
                    .putBoolean("trusted_pause", false)
                    .putBoolean("auto_connect_suppressed", false)
                    .putBoolean("kill_test_block", false)
                    .putString("active", p.id)
                    .putString("tunnel_profile", p.id)
                    .putBoolean("desired_connected", true);
            // Connecting while on trusted Wi-Fi is explicit intent for
            // this SSID: Wi-Fi monitor must not immediately re-pause.
            String ssid = WifiMonitorService.currentSsid(app);
            AppSettings ws = new AppSettings(app);
            if (ssid != null && Logic.isTrustedSsid(ssid, ws.trustedSsids())
                    && !Logic.isTrustedSsid(ssid, ws.alwaysSsids()))
                e.putString("trusted_override_ssid", ssid);
            else e.remove("trusted_override_ssid");
            e.apply();
            trustedPause = false;
        }
        // Guardian from connect START, not only success: a failed/
        // hanging connect still needs watchdog recovery coverage.
        VpnGuardianService.start(app);
        wakeWatchdog();
        invalidateUiCache();
        notifyState(true); // RECONNECTING synchronously, with Disconnect-restore
        notifyListener();
        exec.execute(() -> {
            if (gen != opGeneration.get()) return; // superseded
            try {
                if (isCurrent(gen)) lastError = null;
                // Profile switch while a session is live: record the old
                // session under the OLD profile before identity changes.
                // Generation-guarded: a superseded connect must not
                // snapshot-and-clear a newer session.
                if (sessionStartMs > 0) recordSession(gen);
                runIfCurrent(gen,
                        () -> prefs.edit().remove("session_start").apply());
                // Fresh copy: profile may have been edited/deleted
                // while this connect was queued behind another task.
                ProfileStore.Profile fresh = new ProfileStore(app).byId(p.id);
                if (fresh == null) {
                    AppLog.log(app, "Connect aborted: profile deleted");
                    runIfCurrent(gen, () -> {
                        prefs.edit().putBoolean("desired_connected", false)
                                .putBoolean("auto_connect_suppressed", true)
                                .apply();
                        stopBlackhole();
                        VpnGuardianService.stop(app);
                    });
                    return;
                }
                // Identity change only while still the latest
                // transition; a stale connect must not rename the
                // session a newer connect/disconnect owns.
                boolean identitySet;
                synchronized (transitionLock) {
                    identitySet = isCurrent(gen);
                    if (identitySet) {
                        currentProfileId = fresh.id;
                        currentProfileName = fresh.name;
                    }
                }
                if (!identitySet) return;
                // Do NOT stop the blackhole first: that opened a leak
                // window (real IP visible) on every reconnect. Bringing
                // the WireGuard TUN up replaces the blackhole atomically.
                String effective = resolveEndpointUnderlying(
                        new AppSettings(app).applyTo(fresh.conf), gen);
                Config config = Config.parse(new ByteArrayInputStream(
                        effective.getBytes(StandardCharsets.UTF_8)));
                if (gen != opGeneration.get()) return; // superseded pre-UP
                // UP + superseded-check + teardown atomic vs a queued
                // down transition (backendLock): without it, disconnect
                // then reconnect could interleave so the stale down
                // task tore the NEW tunnel down (fail-open), or this
                // teardown killed a newer connect's tunnel.
                boolean superseded;
                synchronized (backendLock) {
                    if (!isCurrent(gen)) return; // superseded pre-UP
                    // Mark blackhole replacement intentional so its
                    // onRevoke does not spuriously set kill_revoked.
                    prefs.edit().putBoolean("blackhole_superseded", true)
                            .apply();
                    intentionalDown = false;
                    backend.setState(tunnel, Tunnel.State.UP, config);
                    superseded = !isCurrent(gen);
                    if (superseded) {
                        // Disconnect/pause landed DURING setState: tear
                        // the tunnel back down, write no desired/session
                        // state. The queued disconnect task re-asserts
                        // desired=false. Still under backendLock, so no
                        // newer tunnel can exist yet to be torn down.
                        intentionalDown = true;
                        try {
                            backend.setState(tunnel, Tunnel.State.DOWN, null);
                        } catch (Exception e) {
                            AppLog.log(app, "Superseded connect teardown "
                                    + "failed: "
                                    + e.getClass().getSimpleName());
                        }
                        tunnelUp = false;
                    }
                }
                if (superseded) {
                    AppLog.log(app, "Connect superseded by user action — "
                            + "tunnel torn down, not resurrected");
                    return;
                }
                tunnelUp = true;
                // Session identity only while still latest: a stale
                // success must not overwrite a newer session's start.
                boolean sessionSet;
                synchronized (transitionLock) {
                    sessionSet = isCurrent(gen);
                    if (sessionSet) {
                        trustedPause = false;
                        sessionStartMs = System.currentTimeMillis();
                        lastRx = 0; lastTx = 0;
                        prefs.edit().putLong("session_start", sessionStartMs)
                                .apply();
                    }
                }
                if (!sessionSet) return;
                runIfCurrent(gen, () -> {
                    stopBlackhole(); // TUN replaced it; stop its service
                    VpnGuardianService.start(app);
                    AppLog.log(app, "Connected: " + fresh.name);
                    prefs.edit().putString("active", fresh.id)
                            .putString("tunnel_profile", fresh.id)
                            .putBoolean("desired_connected", true)
                            .putBoolean("kill_revoked", false).apply();
                });
                // blackhole_superseded deliberately not cleared here:
                // its onRevoke may still be in flight (sequence guard
                // in BlackholeService is authoritative).
            } catch (Exception e) {
                String err = e.getMessage() != null
                        ? e.getMessage() : e.toString();
                AppLog.log(app, "Connect failed: " + err);
                // Only the latest transition may clear tunnel state /
                // lastError or arm the blackhole: a stale failure must
                // not mark a newer tunnel down or blackhole over it.
                runIfCurrent(gen, () -> {
                    tunnelUp = false;
                    lastError = err;
                    if (!userSuppressed() && !autoSuppressed()
                            && Logic.killAction(isKillSwitchOn(), false, false)
                            == Logic.KillAction.BLOCK_TRAFFIC)
                        startBlackhole();
                });
            } finally {
                if (connectingGen == gen) connectingGen = 0;
                invalidateUiCache();
            }
            notifyState();
            notifyListener();
        });
    }

    /** Delete a profile safely: deleting the active/connecting profile
     *  disconnects-and-restores first, so no tunnel/blackhole is left
     *  pointing at a deleted profile. Returns true if deleted. */
    public boolean deleteProfile(ProfileStore.Profile p) {
        if (p == null) return false;
        boolean active = p.id.equals(currentProfileId)
                || p.id.equals(prefs.getString("active", null))
                || p.id.equals(prefs.getString("tunnel_profile", null));
        boolean failoverTarget = p.id.equals(failoverTargetId);
        if (failoverTarget && !active) {
            // Cancel the queued failover to this target (generation
            // bump); desired stays true so watchdog reconnects active.
            synchronized (transitionLock) {
                opGeneration.incrementAndGet();
                switching = false;
                failoverTargetId = null;
            }
            wakeWatchdog();
        }
        if (active && (isTunnelUp() || isBlocked() || isConnecting()
                || prefs.getBoolean("desired_connected", false)))
            disconnectAndRestore();
        new ProfileStore(app).delete(p);
        if (p.id.equals(currentProfileId)) {
            currentProfileId = prefs.getString("active", null);
            ProfileStore.Profile np =
                    new ProfileStore(app).byId(currentProfileId);
            currentProfileName = np == null ? "" : np.name;
        }
        AppLog.log(app, "Profile deleted: " + p.name);
        notifyState(true);
        notifyListener();
        return true;
    }

    /** Explicit user disconnect that ALWAYS restores internet immediately:
     *  tunnel down, blackhole stopped, desired-connected cleared, kill
     *  switch suspended until next connect. Never traps the user.
     *  Desired-clear and blackhole stop happen SYNCHRONOUSLY here, not
     *  only in the queued task. */
    public void disconnectAndRestore() {
        final long gen;
        synchronized (transitionLock) {
            gen = opGeneration.incrementAndGet();
            connectingGen = 0;
            prefs.edit().putBoolean("desired_connected", false)
                    .putBoolean("trusted_pause", false)
                    .putBoolean("kill_suspended", true)
                    .putBoolean("auto_connect_suppressed", true)
                    .putBoolean("kill_test_block", false)
                    .putBoolean("kill_revoked", false)
                    .remove("trusted_override_ssid")
                    .remove("pause_until").apply();
            trustedPause = false;
            switching = false;
            failoverTargetId = null;
        }
        // Synchronous, but generation-guarded: a reconnect on another
        // thread that already superseded this disconnect must not
        // have its blackhole/guardian stopped by the stale sync part.
        runIfCurrent(gen, () -> {
            stopBlackhole();
            // Guardian stops synchronously too: queued behind a
            // hanging connect it kept showing stale state after restore.
            VpnGuardianService.stop(app);
        });
        wakeWatchdog();
        invalidateUiCache();
        notifyState(true);
        notifyListener();
        downExec.execute(() -> {
            // Generation check before EVERY destructive step: if the
            // user reconnected after this disconnect was queued, this
            // task must not tear the new tunnel down, stop its
            // blackhole/guardian, or clear its session (fail-open).
            if (!isCurrent(gen)) return;
            recordSession(gen);
            if (!downIfCurrent(gen, true, "Disconnect")) return;
            boolean done = runIfCurrent(gen, () -> {
                prefs.edit().remove("session_start").apply();
                stopBlackhole();
                VpnGuardianService.stop(app);
                // Re-assert desired=false in case a connect task that
                // was already running wrote it back.
                prefs.edit().putBoolean("desired_connected", false)
                        .putBoolean("auto_connect_suppressed", true)
                        .putBoolean("kill_suspended", true).apply();
                AppLog.log(app, "Disconnected by user — internet restored "
                        + "(real IP visible, kill switch re-arms on next connect)");
            });
            if (!done) return;
            invalidateUiCache();
            notifyState(true);
            notifyListener();
        });
    }

    /** Reconnect the active profile now (from blocked/reconnecting/paused). */
    public void reconnectNow() {
        if (isConnecting()) {
            AppLog.log(app, "Reconnect skipped: connect already in progress");
            notifyState(true);
            notifyListener();
            return;
        }
        synchronized (transitionLock) {
            prefs.edit().putBoolean("kill_suspended", false).remove("pause_until")
                    .putBoolean("auto_connect_suppressed", false)
                    .putBoolean("kill_test_block", false)
                    .putBoolean("trusted_pause", false).apply();
            trustedPause = false;
        }
        VpnGuardianService.start(app);
        wakeWatchdog();
        nextAttemptMs = 0;
        reconnectAttempt = 0;
        ProfileStore.Profile p = new ProfileStore(app).byId(prefs.getString("active", null));
        if (p != null) connect(p);
        else {
            AppLog.log(app, "Reconnect impossible: no active profile saved");
            Notify.alert(app, "Aegis VPN — No server profile",
                    "VPN cannot reconnect because no server profile is "
                    + "saved. Open Aegis VPN and import a config.");
            notifyState(true);
            notifyListener();
        }
    }

    /** Simulated sudden drop (Kill Switch Test): with kill switch armed
     *  this BLOCKS traffic, exactly like a real unexpected drop. */
    public void simulateDrop() { disconnect(); }
    public void disconnect() {
        final long gen;
        synchronized (transitionLock) {
            gen = opGeneration.incrementAndGet();
            connectingGen = 0;
            // Kill-switch-test drop: automation (auto-mobile/Wi-Fi/
            // boot/always-on) must not reconnect and ruin the test or
            // resurrect after reboot. Blackhole still blocks.
            // kill_test_block distinguishes this from Disconnect-
            // restore (kill_suspended=true, marker=false) so
            // BootReceiver re-arms the block after reboot/update
            // instead of treating it as an explicit restore and
            // failing open. Only set when the kill switch is armed.
            prefs.edit().putBoolean("desired_connected", false)
                    .putBoolean("auto_connect_suppressed", true)
                    .putBoolean("kill_test_block", isKillSwitchOn()).apply();
            switching = false;
            failoverTargetId = null;
        }
        runIfCurrent(gen, () -> VpnGuardianService.start(app));
        wakeWatchdog();
        invalidateUiCache();
        downExec.execute(() -> {
            if (!isCurrent(gen)) return;
            recordSession(gen);
            // intentional=false: onTunnelDropped also arms the
            // blackhole, exactly like a real unexpected drop.
            if (!downIfCurrent(gen, false, "Disconnect")) return;
            boolean done = runIfCurrent(gen, () -> {
                prefs.edit().remove("session_start").apply();
                AppLog.log(app, "Disconnected by user"
                        + (isKillSwitchOn() ? " (kill switch blocking)" : ""));
                prefs.edit().putBoolean("desired_connected", false)
                        .putBoolean("auto_connect_suppressed", true).apply();
                if (Logic.killAction(isKillSwitchOn(), false, false)
                        == Logic.KillAction.BLOCK_TRAFFIC) startBlackhole();
            });
            if (!done) return;
            invalidateUiCache();
            notifyState(true);
            notifyListener();
        });
    }

    /** Timed pause: tunnel down WITHOUT blackhole (user warned), auto-resume. */
    public void pauseTimed(int minutes) {
        final long gen;
        long until = System.currentTimeMillis() + minutes * 60000L;
        synchronized (transitionLock) {
            gen = opGeneration.incrementAndGet();
            connectingGen = 0;
            prefs.edit().putLong("pause_until", until)
                    .putBoolean("trusted_pause", false)
                    .putBoolean("kill_test_block", false)
                    .remove("session_start").apply();
            trustedPause = false;
        }
        runIfCurrent(gen, () -> {
            stopBlackhole();
            VpnGuardianService.start(app); // auto-resume coverage
        });
        wakeWatchdog();
        invalidateUiCache();
        notifyState(true);
        downExec.execute(() -> {
            // Guard before backend DOWN / session / blackhole, not
            // just at task start: a reconnect landing between the
            // start check and setState(DOWN) must survive this pause.
            if (!isCurrent(gen)) return;
            recordSession(gen);
            if (!downIfCurrent(gen, true, "Pause")) return;
            boolean done = runIfCurrent(gen, () -> {
                prefs.edit().remove("session_start").apply();
                stopBlackhole();
                AppLog.log(app, "VPN paused for " + minutes
                        + " min (kill switch NOT blocking)");
            });
            if (!done) return;
            invalidateUiCache();
            notifyState(true);
            notifyListener();
        });
    }
    public long pauseUntilMs() { return prefs.getLong("pause_until", 0); }
    public void resumeNow() {
        synchronized (transitionLock) {
            android.content.SharedPreferences.Editor e = prefs.edit()
                    .remove("pause_until")
                    .putBoolean("auto_connect_suppressed", false)
                    .putBoolean("kill_test_block", false)
                    .putBoolean("trusted_pause", false);
            // Explicit resume on trusted Wi-Fi wins for this SSID.
            String ssid = WifiMonitorService.currentSsid(app);
            AppSettings ws = new AppSettings(app);
            if (ssid != null && Logic.isTrustedSsid(ssid, ws.trustedSsids())
                    && !Logic.isTrustedSsid(ssid, ws.alwaysSsids()))
                e.putString("trusted_override_ssid", ssid);
            e.apply();
            trustedPause = false;
        }
        nextAttemptMs = 0; // explicit resume is not held by backoff
        VpnGuardianService.start(app);
        wakeWatchdog();
        invalidateUiCache();
        reconnectActive();
    }

    /** Trusted Wi-Fi pause: disconnect WITHOUT blackholing (user opted in). */
    public void pauseForTrustedWifi() {
        final long gen;
        synchronized (transitionLock) {
            gen = opGeneration.incrementAndGet();
            connectingGen = 0;
            trustedPause = true;
            prefs.edit().putBoolean("trusted_pause", true)
                    .putBoolean("kill_test_block", false)
                    .remove("session_start").apply();
        }
        runIfCurrent(gen, () -> {
            stopBlackhole();
            VpnGuardianService.start(app); // trusted-resume coverage
        });
        wakeWatchdog();
        invalidateUiCache();
        notifyState(true);
        downExec.execute(() -> {
            if (!isCurrent(gen)) return;
            recordSession(gen);
            if (!downIfCurrent(gen, true, "Trusted pause")) return;
            boolean done = runIfCurrent(gen, () -> {
                prefs.edit().remove("session_start").apply();
                stopBlackhole();
                AppLog.log(app, "Paused on trusted Wi-Fi");
            });
            if (!done) return;
            invalidateUiCache();
            notifyState(true);
            notifyListener();
        });
    }
    public boolean isTrustedPause() {
        return trustedPause || prefs.getBoolean("trusted_pause", false);
    }
    public long sessionStartMs() { return sessionStartMs; }

    private void onTunnelDropped() {
        if (intentionalDown) { intentionalDown = false; return; }
        // Stale DOWN callback after a newer tunnel already came up:
        // backend truth wins — never record/clear the new session or
        // blackhole over the live tunnel.
        if (isTunnelUp()) return;
        recordSession();
        prefs.edit().remove("session_start").apply();
        AppLog.log(app, "Tunnel dropped unexpectedly"
                + (isKillSwitchOn() ? " — kill switch blocking traffic" : ""));
        // Unexpected drop: fail closed immediately if kill switch is armed
        // and the user has not explicitly paused/disconnected.
        if (!userSuppressed() && Logic.killAction(isKillSwitchOn(), false, false)
                == Logic.KillAction.BLOCK_TRAFFIC) startBlackhole();
        if (prefs.getBoolean("desired_connected", false) || isBlocked())
            VpnGuardianService.start(app);
        wakeWatchdog();
        invalidateUiCache();
        notifyState(true);
    }

    /** Cached 2s: UI/health/handshake polling called the backend
     *  several times per tick (battery). Transitions invalidate. */
    public Statistics statistics() {
        long now = System.currentTimeMillis();
        Statistics c = cachedStats;
        if (c != null && now - cachedStatsAtMs < 2000) return c;
        Statistics st = statisticsFresh();
        cachedStats = st;
        cachedStatsAtMs = now;
        return st;
    }
    public Statistics statisticsFresh() {
        try { return backend.getStatistics(tunnel); }
        catch (Exception e) { return null; }
    }

    public boolean isAlwaysOn() {
        try { return backend.isAlwaysOn(); } catch (Exception e) { return false; }
    }
    public boolean isLockdown() {
        try { return backend.isLockdownEnabled(); } catch (Exception e) { return false; }
    }

    public void startBlackhole() { startBlackhole(false); }

    /** replaceTunnel=true only for failover's blackhole-first switch.
     *  Generation + tunnel-profile extras let BlackholeService ignore
     *  stale starts and apply the correct split-tunnel rules. */
    public void startBlackhole(boolean replaceTunnel) {
        final long gen = opGeneration.get();
        final long epoch = prefs.getLong("blackhole_epoch", 0);
        String profileId = prefs.getString("tunnel_profile", null);
        if (profileId == null) profileId = currentProfileId;
        Intent i = new Intent(app, BlackholeService.class)
                .setAction(BlackholeService.ACTION_START)
                .putExtra("blackhole_epoch", epoch)
                .putExtra("replace_tunnel", replaceTunnel)
                .putExtra("profile_id", profileId);
        try {
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i);
            else app.startService(i);
        } catch (Exception e) {
            // Fail-open must never be silent — but a restore/pause or
            // live tunnel racing this failure must not leave a stale
            // kill_revoked WARNING behind.
            if (gen == opGeneration.get() && !userSuppressed()
                    && isKillSwitchOn() && !isTunnelUp())
                prefs.edit().putBoolean("kill_revoked", true).apply();
            AppLog.log(app, "Kill switch could NOT start blocking: "
                    + e.getClass().getSimpleName());
            notifyState();
        }
    }

    public void stopBlackhole() {
        // Intentional stop: mark superseded so onRevoke does not flag a
        // spurious kill_revoked, then stopService (onDestroy closes TUN).
        // startService(ACTION_STOP) from background could throw / revive
        // a dead service, so it is not used.
        prefs.edit().putBoolean("blackhole_superseded", true)
                .putLong("blackhole_epoch",
                        prefs.getLong("blackhole_epoch", 0) + 1).apply();
        BlackholeService.requestStop();
        try { app.stopService(new Intent(app, BlackholeService.class)); }
        catch (Exception e) {
            AppLog.log(app, "Blackhole stop failed: "
                    + e.getClass().getSimpleName());
        }
        invalidateUiCache();
    }
}
