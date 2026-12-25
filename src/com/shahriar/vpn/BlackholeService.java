package com.shahriar.vpn;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import java.io.FileInputStream;
import java.io.IOException;

/**
 * Kill-switch blackhole: routes ALL traffic into a dead TUN interface and
 * discards it. While this runs, no app can reach the internet, so the real
 * IP can never leak. Stopped only by explicit user action in the app.
 */
public final class BlackholeService extends VpnService {
    public static final String ACTION_START = "com.shahriar.vpn.BLACKHOLE_START";
    public static final String ACTION_STOP = "com.shahriar.vpn.BLACKHOLE_STOP";
    private static volatile boolean running = false;
    private ParcelFileDescriptor tun;
    private Thread drainer;
    private volatile java.io.FileInputStream drainStream;
    // Generation identity for THIS blackhole TUN. The old boolean
    // "blackhole_superseded" pref raced: tunnel-UP cleared it before
    // onRevoke arrived, so a normal reconnect flagged kill_revoked;
    // and a stale onRevoke could close a newer blackhole TUN.
    private static final java.util.concurrent.atomic.AtomicLong SEQ =
            new java.util.concurrent.atomic.AtomicLong(0);
    private static volatile long currentSeq = 0;
    private static volatile long supersededSeq = -1;
    private volatile long mySeq = 0;
    private volatile String establishedProfileId = null;
    private volatile String establishedSplitKey = null;
    // False when the live TUN blocks IPv4 only (IPv6 address/route or
    // establish failed and the IPv4-only retry succeeded). Surfaced
    // loudly: IPv6 may leak, but IPv4 stays blocked (fail-closed for
    // the traffic we can block) instead of no block at all.
    private volatile boolean lastIpv6Blocked = true;

    public static boolean isRunning() { return running; }

    /** Intentional stop requested: state flips immediately (user restore
     *  must read as Off/Paused at once); onDestroy closes the TUN. The
     *  current TUN's sequence is marked superseded so its later
     *  onRevoke/drainer-exit never flags kill_revoked, even if a new
     *  tunnel/blackhole has since cleared the pref. */
    public static void requestStop() {
        supersededSeq = currentSeq;
        running = false;
    }

    private boolean suppressedNow(android.content.SharedPreferences pr) {
        return Logic.userSuppressed(
                pr.getLong("pause_until", 0), System.currentTimeMillis(),
                pr.getBoolean("trusted_pause", false),
                pr.getBoolean("kill_suspended", false),
                pr.getBoolean("desired_connected", false))
                || !pr.getBoolean("killswitch", true);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // FGS contract: startForeground FIRST, then decide to stop.
        // Deciding first (stopSelf before foreground) is what triggers
        // ForegroundServiceDidNotStartInTimeException crashes.
        android.content.SharedPreferences pr =
                getSharedPreferences("shahriar_vpn", MODE_PRIVATE);
        try { startForeground(7, notification()); }
        catch (Exception e) {
            if (!suppressedNow(pr) && !VpnController.peekTunnelUp())
                pr.edit().putBoolean("kill_revoked", true).apply();
            AppLog.log(this, "Kill switch foreground start failed: "
                    + e.getClass().getSimpleName());
            running = false;
            stopSelf(); return START_NOT_STICKY;
        }
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopBlackhole();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (suppressedNow(pr)) {
            // Sticky restart after explicit restore/pause/trusted pause:
            // do not re-block behind the user's back.
            running = false;
            stopForeground(true);
            stopSelf(); return START_NOT_STICKY;
        }
        // Stale start: queued before a disconnect/pause/stop that has
        // since superseded it (blackhole epoch moved on; connect does
        // NOT move it, so boot/failover blackhole-first still works
        // when delivery lands after the connect call). Establishing
        // now would re-block after restore or replace a live tunnel.
        if (intent != null && intent.hasExtra("blackhole_epoch")) {
            long epoch = intent.getLongExtra("blackhole_epoch", -1);
            if (epoch != pr.getLong("blackhole_epoch", 0)) {
                AppLog.log(this, "Kill switch start superseded — ignored");
                if (tun == null) { stopForeground(true); stopSelf(); }
                return tun == null ? START_NOT_STICKY : START_STICKY;
            }
        }
        // A live tunnel already protects traffic: a non-failover
        // blackhole start must not replace it. Failover passes
        // replace_tunnel=true (blackhole-first switch is intentional).
        boolean replaceTunnel = intent != null
                && intent.getBooleanExtra("replace_tunnel", false);
        if (!replaceTunnel && tun == null && VpnController.peekTunnelUp()) {
            AppLog.log(this, "Kill switch start ignored — tunnel already up");
            stopForeground(true);
            stopSelf(); return START_NOT_STICKY;
        }
        // Split-tunnel rules come from the TUNNEL profile (the one being
        // connected / failed over to), not the UI-selected "active"
        // profile, which the user may have changed without connecting.
        String profileId = intent != null
                ? intent.getStringExtra("profile_id") : null;
        if (profileId == null) profileId = pr.getString("tunnel_profile", null);
        if (profileId == null) profileId = pr.getString("active", null);
        String splitKey = splitKey(profileId);
        if (tun != null && tun.getFileDescriptor().valid()
                && java.util.Objects.equals(profileId, establishedProfileId)
                && java.util.Objects.equals(splitKey, establishedSplitKey)) {
            running = true;
            return START_STICKY; // already blocking with correct rules
        }
        ParcelFileDescriptor oldTun = tun;
        ParcelFileDescriptor newTun = establish(pr, profileId);
        if (newTun == null) {
            if (oldTun != null && oldTun.getFileDescriptor().valid()) {
                // Rebuild failed: keep the old TUN blocking (fail-closed)
                // rather than dropping to no protection.
                running = true;
                AppLog.log(this, "Kill switch rebuild failed — keeping "
                        + "previous blocking rules");
                return START_STICKY;
            }
            // Consent revoked / another VPN owns the slot / IPv6 route
            // failed: traffic is NOT (fully) blocked. Never claim
            // kill-switch protection falsely — WARNING state instead.
            // Only flag/alert if still wanted: a restore/pause or a live
            // tunnel racing this failure must not leave a stale warning.
            running = false;
            if (!suppressedNow(pr) && !VpnController.peekTunnelUp()) {
                pr.edit().putBoolean("kill_revoked", true).apply();
                AppLog.log(this, "Kill switch could NOT block traffic "
                        + "(VPN consent unavailable) "
                        + "— real IP may be visible");
                Notify.alert(this, "Aegis VPN — Kill Switch warning",
                        "VPN is down and traffic could not be blocked. "
                        + "Your real IP may be visible. Reconnect now.");
            }
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        // Swap first, close old after: no fail-open window on rebuild.
        tun = newTun;
        mySeq = SEQ.incrementAndGet();
        currentSeq = mySeq;
        establishedProfileId = profileId;
        establishedSplitKey = splitKey;
        running = true;
        pr.edit().putBoolean("blackhole_superseded", false)
                .putBoolean("kill_ipv6_unblocked", !lastIpv6Blocked).apply();
        if (!lastIpv6Blocked && !suppressedNow(pr)
                && !VpnController.peekTunnelUp()) {
            AppLog.log(this, "Kill switch blocking IPv4 only — IPv6 "
                    + "could not be routed into the blackhole");
            Notify.alert(this, "Aegis VPN — Kill Switch warning",
                    "Internet (IPv4) is blocked by Kill Switch, but IPv6 "
                    + "could not be blocked on this device and may leak. "
                    + "Reconnect now to stay protected.");
        }
        startDrainer(newTun);
        if (oldTun != null && oldTun != newTun) {
            try { oldTun.close(); } catch (IOException ignored) { }
        }
        return START_STICKY;
    }

    private String splitKey(String profileId) {
        try {
            ProfileStore.Profile p = new ProfileStore(this).byId(profileId);
            if (p == null || p.conf == null) return profileId + "|none";
            return profileId + "|" + Logic.includedApps(p.conf)
                    + "|" + Logic.excludedApps(p.conf);
        } catch (Exception e) {
            return profileId + "|err";
        }
    }

    /** Establish a blackhole TUN, or null. IPv6 failure must not
     *  prevent the IPv4 block: if the dual-stack attempt fails for
     *  any reason, retry once with a fresh IPv4-only builder and
     *  flag lastIpv6Blocked=false so the partial block is loud,
     *  never silently claimed as full protection. */
    private ParcelFileDescriptor establish(
            android.content.SharedPreferences pr, String profileId) {
        ParcelFileDescriptor fd = establishOnce(pr, profileId, true);
        if (fd != null) {
            lastIpv6Blocked = true;
            return fd;
        }
        fd = establishOnce(pr, profileId, false);
        lastIpv6Blocked = fd == null;
        if (fd != null)
            AppLog.log(this, "Kill switch IPv6 block failed — "
                    + "IPv4 traffic is still blocked");
        return fd;
    }

    private ParcelFileDescriptor establishOnce(
            android.content.SharedPreferences pr, String profileId,
            boolean includeIpv6) {
        try {
            Builder b = new Builder()
                    .setSession("Aegis VPN Kill Switch")
                    .setMtu(1500)
                    .addAddress("10.255.0.2", 32)
                    .addRoute("0.0.0.0", 0)
                    .addDnsServer("1.1.1.1");
            // Builder.setBlocking exists only from API 29; minSdk is
            // 26, so the unguarded call crashed the kill switch with
            // NoSuchMethodError (an Error, not an Exception) on
            // API 26-28 — exactly when traffic had to be blocked.
            if (Build.VERSION.SDK_INT >= 29) {
                try { b.setBlocking(true); }
                catch (Throwable e) {
                    AppLog.log(this, "Kill switch setBlocking failed: "
                            + e.getClass().getSimpleName());
                }
            }
            applySplitTunnel(b, pr, profileId);
            if (includeIpv6) {
                try {
                    b.addAddress("fd00:255::2", 128).addRoute("::", 0);
                } catch (Throwable e) {
                    AppLog.log(this, "Kill switch IPv6 route failed: "
                            + e.getClass().getSimpleName()
                            + " — retrying IPv4-only");
                    return null; // fresh builder for the IPv4 retry
                }
            }
            ParcelFileDescriptor fd = b.establish();
            if (fd != null && !fd.getFileDescriptor().valid()) {
                try { fd.close(); } catch (IOException ignored) { }
                return null;
            }
            return fd;
        } catch (Throwable e) {
            AppLog.log(this, "Kill switch establish failed: "
                    + e.getClass().getSimpleName());
            return null;
        }
    }

    private void startDrainer(final ParcelFileDescriptor fd) {
        final long seq = mySeq;
        drainer = new Thread(() -> {
            byte[] buf = new byte[32767];
            java.io.FileInputStream in =
                    new FileInputStream(fd.getFileDescriptor());
            drainStream = in;
            try {
                while (fd.getFileDescriptor().valid() && in.read(buf) >= 0) {
                    /* discard everything */
                }
            } catch (IOException e) {
                AppLog.log(BlackholeService.this,
                        "Kill switch drainer ended: "
                        + e.getClass().getSimpleName());
            } finally {
                try { in.close(); } catch (IOException ignored) { }
                if (drainStream == in) drainStream = null;
                // Drainer exit while this TUN is still ours means the
                // blackhole died: fail-open must be loud, not silent.
                // Superseded/replaced TUNs (seq moved on) stay silent.
                if (tun == fd && running && currentSeq == seq) {
                    running = false;
                    android.content.SharedPreferences p2 =
                            getSharedPreferences("shahriar_vpn", MODE_PRIVATE);
                    if (supersededSeq != seq
                            && !p2.getBoolean("blackhole_superseded", false)
                            && !suppressedNow(p2)) {
                        p2.edit().putBoolean("kill_revoked", true).apply();
                        AppLog.log(BlackholeService.this,
                                "Kill switch stopped unexpectedly — "
                                + "traffic may no longer be blocked");
                        Notify.alert(BlackholeService.this,
                                "Aegis VPN — Kill Switch warning",
                                "Kill Switch stopped unexpectedly. "
                                + "Reconnect now to stay protected.");
                    }
                    try { stopForeground(true); } catch (Exception ignored) { }
                    stopSelf();
                }
            }
        }, "blackhole-drain");
        drainer.setDaemon(true);
        drainer.start();
    }

    /** Blackhole respects the tunnel profile's split-tunnel choice:
     *  excluded apps stay unblocked (as they bypass the VPN), and in
     *  included-only mode only the chosen apps are blocked. Our OWN
     *  package is always blocked: split-tunnel must not let Aegis
     *  itself bypass the blackhole (IP check / NetCheck would show the
     *  real IP while "blocked"). Reconnect endpoint DNS is resolved via
     *  the underlying network in VpnController, so this is safe. */
    private void applySplitTunnel(Builder b,
            android.content.SharedPreferences pr, String profileId) {
        String own = getPackageName();
        try {
            ProfileStore.Profile p = new ProfileStore(this).byId(profileId);
            if (p == null || p.conf == null) {
                // Unknown/deleted tunnel profile: block everything
                // (fail-closed) rather than guessing split rules.
                AppLog.log(this, "Kill switch: tunnel profile unknown — "
                        + "blocking all traffic");
                return;
            }
            java.util.List<String> included = Logic.includedApps(p.conf);
            java.util.List<String> excluded = Logic.excludedApps(p.conf);
            if (!included.isEmpty()) {
                int added = 0;
                try { b.addAllowedApplication(own); added++; }
                catch (Exception ignored) { }
                for (String pkg : included) {
                    if (own.equals(pkg)) continue;
                    try { b.addAllowedApplication(pkg); added++; }
                    catch (Exception e) {
                        AppLog.log(this, "Kill switch split-tunnel: unknown "
                                + "included app skipped");
                    }
                }
                if (added <= 1) {
                    // Every included app is unknown/uninstalled: with no
                    // allowed app the builder would block ALL traffic.
                    // Those apps were never in the VPN, so block only
                    // ourselves (added above) — not the whole phone.
                    AppLog.log(this, "Kill switch split-tunnel: no valid "
                            + "included apps — blocking only Aegis itself");
                }
            } else {
                for (String pkg : excluded) {
                    if (own.equals(pkg)) continue; // own package never bypasses
                    try { b.addDisallowedApplication(pkg); }
                    catch (Exception e) {
                        AppLog.log(this, "Kill switch split-tunnel: unknown "
                                + "excluded app skipped");
                    }
                }
            }
        } catch (Exception e) {
            AppLog.log(this, "Kill switch split-tunnel apply failed: "
                    + e.getClass().getSimpleName());
        }
    }

    private Notification notification() {
        String ch = "killswitch";
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null && nm.getNotificationChannel(ch) == null)
                nm.createNotificationChannel(new NotificationChannel(
                        ch, "Kill Switch", NotificationManager.IMPORTANCE_LOW));
        }
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, ch) : new Notification.Builder(this);
        String text = "Internet is blocked on purpose because the VPN is down, "
                + "so your real IP never leaks. Tap Reconnect, or Disconnect "
                + "to restore internet (your real IP will then be visible).";
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Intent rec = new Intent(this, Notify.ActionReceiver.class)
                .setAction(Notify.ACTION_RECONNECT);
        Intent dis = new Intent(this, Notify.ActionReceiver.class)
                .setAction(Notify.ACTION_DISCONNECT);
        return nb.setContentTitle("Aegis VPN — Internet blocked by Kill Switch")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setSmallIcon(R.drawable.ic_notification)
                .setOngoing(true)
                .setContentIntent(PendingIntent.getActivity(this, 20, open,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE))
                .addAction(new Notification.Action.Builder(null, "Reconnect",
                        PendingIntent.getBroadcast(this, 21, rec,
                                PendingIntent.FLAG_UPDATE_CURRENT
                                        | PendingIntent.FLAG_IMMUTABLE)).build())
                .addAction(new Notification.Action.Builder(null,
                        "Disconnect — restore internet",
                        PendingIntent.getBroadcast(this, 22, dis,
                                PendingIntent.FLAG_UPDATE_CURRENT
                                        | PendingIntent.FLAG_IMMUTABLE)).build())
                .build();
    }

    private void stopBlackhole() {
        running = false;
        java.io.FileInputStream in = drainStream;
        drainStream = null;
        if (in != null) {
            try { in.close(); } catch (IOException ignored) { }
        }
        if (tun != null) {
            try { tun.close(); } catch (IOException ignored) { }
            tun = null;
        }
    }

    @Override public void onRevoke() {
        android.content.SharedPreferences pr =
                getSharedPreferences("shahriar_vpn", MODE_PRIVATE);
        if (mySeq != 0 && currentSeq != mySeq) {
            // Stale revoke for a replaced blackhole: closing/stopping
            // now would kill the newer TUN/service.
            AppLog.log(this, "Stale kill-switch revoke ignored");
            super.onRevoke();
            return;
        }
        // System revoked VPN consent (e.g. another VPN took over). If our
        // own tunnel superseded the blackhole (normal reconnect), this is
        // expected — no spurious kill_revoked. Sequence check first: it
        // survives the pref being cleared by tunnel-UP/connect success.
        if ((supersededSeq == mySeq && mySeq != 0)
                || pr.getBoolean("blackhole_superseded", false)) {
            pr.edit().putBoolean("blackhole_superseded", false).apply();
            AppLog.log(this, "Kill switch replaced by VPN tunnel (normal)");
        } else if (suppressedNow(pr)) {
            // Explicit restore/pause/disarm raced the revoke: the user
            // already chose unblocked — no stale WARNING afterwards.
            AppLog.log(this, "Kill switch revoked after user restore/pause");
        } else {
            pr.edit().putBoolean("kill_revoked", true).apply();
            AppLog.log(this, "Kill switch revoked by system — "
                    + "traffic may no longer be blocked");
            Notify.alert(this, "Aegis VPN — Kill Switch warning",
                    "Kill Switch was revoked by Android. Reconnect now "
                    + "to stay protected.");
        }
        stopBlackhole();
        try { stopForeground(true); } catch (Exception ignored) { }
        stopSelf();
        super.onRevoke();
    }

    @Override public void onDestroy() {
        stopBlackhole();
        try { stopForeground(true); } catch (Exception ignored) { }
        super.onDestroy();
    }
}
