package com.shahriar.vpn;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Pure logic, unit-tested on the JVM. No Android imports here. */
public final class Logic {
    private Logic() {}

    public enum KillAction { NONE, BLOCK_TRAFFIC, UNBLOCK }

    /** Every state the user can be in. Disconnect/restore must exist in all
     *  of them except OFF, so the kill switch can never trap the user. */
    public enum UiState { OFF, CONNECTED, RECONNECTING, BLOCKED, PAUSED, WARNING }
    public enum UiAction { CONNECT, RECONNECT, RESUME, PAUSE, DISCONNECT_RESTORE }

    public static List<UiAction> actionsFor(UiState s) {
        List<UiAction> a = new ArrayList<>();
        switch (s) {
            case OFF: a.add(UiAction.CONNECT); break;
            case CONNECTED:
                a.add(UiAction.PAUSE); a.add(UiAction.DISCONNECT_RESTORE); break;
            case RECONNECTING:
            case BLOCKED:
            case WARNING:
                a.add(UiAction.RECONNECT); a.add(UiAction.DISCONNECT_RESTORE); break;
            case PAUSED:
                a.add(UiAction.RESUME); a.add(UiAction.DISCONNECT_RESTORE); break;
        }
        return a;
    }
    public static boolean hasDisconnectRestore(UiState s) {
        return actionsFor(s).contains(UiAction.DISCONNECT_RESTORE);
    }
    public static String actionLabel(UiAction a) {
        switch (a) {
            case CONNECT: return "Connect";
            case RECONNECT: return "Reconnect";
            case RESUME: return "Resume VPN";
            case PAUSE: return "Pause VPN";
            default: return "Disconnect — restore internet";
        }
    }

    /**
     * Kill-switch decision. Fail-closed: whenever the kill switch is armed and
     * the real tunnel is not up, traffic must be blackholed. Only an explicit
     * user action (turning the kill switch off) unblocks.
     */
    public static KillAction killAction(boolean killSwitchOn, boolean tunnelUp,
                                        boolean userExplicitlyDisarmed) {
        if (userExplicitlyDisarmed) return KillAction.UNBLOCK;
        if (killSwitchOn && !tunnelUp) return KillAction.BLOCK_TRAFFIC;
        return KillAction.NONE;
    }

    /** Shared explicit-off suppression: timed pause, trusted-Wi-Fi pause,
     *  or Disconnect-restore (kill_suspended with no desired connection).
     *  Automation (network callback, auto-mobile, always-on, Wi-Fi monitor,
     *  boot, watchdog) must never fight any of these. */
    public static boolean userSuppressed(long pauseUntilMs, long nowMs,
            boolean trustedPause, boolean killSuspended, boolean desired) {
        return pauseUntilMs > nowMs || trustedPause
                || (killSuspended && !desired);
    }
    /** Kill switch armed and wanted, tunnel down, but traffic NOT actually
     *  blackholed (and not merely connecting): fail-open WARNING state,
     *  never silently shown as plain Off. */
    public static boolean killFailOpen(boolean armed, boolean desired,
            boolean revoked, boolean tunnelUp, boolean blackhole,
            boolean suppressed, boolean connecting) {
        return armed && (desired || revoked) && !tunnelUp && !blackhole
                && !suppressed && !connecting;
    }
    /** Jittered backoff so many devices / repeated failures do not retry
     *  in lockstep. fraction is a caller-supplied random in [0,1). */
    public static long backoffMs(int attempt, double fraction) {
        double f = Math.max(0.0, Math.min(0.999, fraction));
        return backoffSeconds(attempt) * 1000L + (long) (f * 2000.0);
    }
    /** Proportional share of a session's bytes inside a time window
     *  (day attribution for sessions spanning midnight). */
    public static long sessionBytesInWindow(long bytes, long startMs,
            long endMs, long winStartMs, long winEndMs) {
        if (bytes <= 0 || endMs <= startMs) return 0;
        long overlap = Math.min(endMs, winEndMs) - Math.max(startMs, winStartMs);
        if (overlap <= 0) return 0;
        if (overlap >= endMs - startMs) return bytes;
        return Math.round(bytes * (double) overlap / (double) (endMs - startMs));
    }

    static boolean isSection(String line, String name) {
        String t = line.replace("\uFEFF", "").trim();
        return t.equalsIgnoreCase("[" + name + "]")
                || t.toLowerCase(Locale.ROOT).startsWith(
                        "[" + name.toLowerCase(Locale.ROOT) + "]");
    }
    static String sectionValue(String conf, String section, String key) {
        if (conf == null) return null;
        boolean in = false;
        for (String raw : conf.split("\\R")) {
            String t = raw.replace("\uFEFF", "").trim();
            if (t.startsWith("[")) { in = isSection(t, section); continue; }
            if (!in || t.startsWith("#")) continue;
            int eq = t.indexOf('=');
            if (eq > 0 && t.substring(0, eq).trim().equalsIgnoreCase(key)) {
                String v = t.substring(eq + 1).trim();
                int hash = v.indexOf('#');
                if (hash >= 0) v = v.substring(0, hash).trim();
                return v;
            }
        }
        return null;
    }

    /** Extract a value from a wg-quick style config, case-insensitive key. */
    public static String configValue(String conf, String key) {
        if (conf == null) return null;
        for (String raw : conf.split("\\R")) {
            String line = raw.trim();
            if (line.startsWith("#") || line.startsWith("[")) continue;
            int eq = line.indexOf('=');
            if (eq < 0) continue;
            if (line.substring(0, eq).trim().equalsIgnoreCase(key)) {
                String v = line.substring(eq + 1).trim();
                int hash = v.indexOf('#');
                if (hash >= 0) v = v.substring(0, hash).trim();
                return v;
            }
        }
        return null;
    }

    public static boolean looksLikeWireGuardConfig(String conf) {
        if (conf == null) return false;
        String c = conf.toLowerCase(Locale.ROOT);
        return c.contains("[interface]") && c.contains("[peer]")
                && configValue(conf, "PrivateKey") != null
                && configValue(conf, "PublicKey") != null;
    }

    /** Replace or insert ExcludedApplications in the [Interface] section. */
    public static String withExcludedApps(String conf, List<String> packages) {
        List<String> out = new ArrayList<>();
        boolean inInterface = false, inserted = false;
        for (String raw : conf.split("\\R", -1)) {
            String t = raw.trim();
            if (isSection(t, "Interface")) inInterface = true;
            else if (t.startsWith("[")) {
                if (inInterface && !inserted && !packages.isEmpty()) {
                    out.add("ExcludedApplications = " + join(packages));
                    inserted = true;
                }
                inInterface = false;
            }
            if (t.toLowerCase(Locale.ROOT).startsWith("excludedapplications")
                    || t.toLowerCase(Locale.ROOT).startsWith("includedapplications")) continue;
            out.add(raw);
        }
        if (inInterface && !inserted && !packages.isEmpty())
            out.add("ExcludedApplications = " + join(packages));
        return String.join("\n", out);
    }

    public static List<String> excludedApps(String conf) {
        List<String> list = new ArrayList<>();
        String v = configValue(conf, "ExcludedApplications");
        if (v != null) for (String p : v.split(",")) {
            p = p.trim(); if (!p.isEmpty()) list.add(p);
        }
        return list;
    }

    /** Split-tunnel inverse: ONLY these apps use the VPN. */
    public static String withIncludedApps(String conf, List<String> packages) {
        String base = withExcludedApps(conf, new ArrayList<>());
        if (packages.isEmpty()) return base;
        List<String> out = new ArrayList<>();
        boolean inInterface = false, inserted = false;
        for (String raw : base.split("\\R", -1)) {
            String t = raw.trim();
            if (isSection(t, "Interface")) inInterface = true;
            else if (t.startsWith("[")) {
                if (inInterface && !inserted) {
                    out.add("IncludedApplications = " + join(packages));
                    inserted = true;
                }
                inInterface = false;
            }
            out.add(raw);
        }
        if (inInterface && !inserted)
            out.add("IncludedApplications = " + join(packages));
        return String.join("\n", out);
    }
    public static List<String> includedApps(String conf) {
        List<String> list = new ArrayList<>();
        String v = configValue(conf, "IncludedApplications");
        if (v != null) for (String p : v.split(",")) {
            p = p.trim(); if (!p.isEmpty()) list.add(p);
        }
        return list;
    }
    /** Ping history stored as comma list, newest last, capped. */
    public static String appendPingHistory(String old, long pingMs, int cap) {
        List<String> parts = new ArrayList<>();
        if (old != null && !old.isEmpty())
            for (String x : old.split(",")) if (!x.trim().isEmpty()) parts.add(x.trim());
        if (pingMs >= 0) parts.add(String.valueOf(pingMs));
        while (parts.size() > Math.max(1, cap)) parts.remove(0);
        return String.join(",", parts);
    }
    public static long[] parsePingHistory(String s) {
        if (s == null || s.isEmpty()) return new long[0];
        List<Long> out = new ArrayList<>();
        for (String x : s.split(",")) {
            try { out.add(Long.parseLong(x.trim())); } catch (Exception ignored) { }
        }
        long[] r = new long[out.size()];
        for (int i = 0; i < r.length; i++) r[i] = out.get(i);
        return r;
    }
    /** ZIP entry safe to import as a config? (.conf only, no path tricks) */
    public static boolean zipEntryIsConf(String name) {
        if (name == null) return false;
        String n = name.replace('\\', '/');
        if (n.contains("../") || n.startsWith("/") || n.endsWith("/")) return false;
        return n.toLowerCase(Locale.ROOT).endsWith(".conf");
    }
    // Password-encrypted settings backup: PBKDF2 + AES-GCM, Base64 payload.
    // v2 carries its iteration count (600k, OWASP 2023 for PBKDF2-HMAC-SHA256);
    // v1 (120k, fixed) backups still decrypt.
    public static final int BACKUP_PBKDF2_ITERATIONS = 600_000;
    /** Backup size caps: settings backups are a few KB. A crafted or
     *  corrupt multi-MB payload must fail fast, never OOM/hang the phone
     *  in Base64 decode or PBKDF2. */
    public static final int MAX_BACKUP_PLAIN_BYTES = 4 * 1024 * 1024;
    public static final int MAX_BACKUP_PAYLOAD_CHARS = 8 * 1024 * 1024;
    public static String encryptBackup(String plain, String password) throws Exception {
        if (plain == null) throw new IllegalArgumentException("empty backup");
        if (password == null || password.isEmpty())
            throw new IllegalArgumentException("backup password required");
        if (plain.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                > MAX_BACKUP_PLAIN_BYTES)
            throw new IllegalArgumentException("backup too large");
        byte[] salt = new byte[16], iv = new byte[12];
        java.security.SecureRandom rnd = new java.security.SecureRandom();
        rnd.nextBytes(salt); rnd.nextBytes(iv);
        byte[] plainBytes = plain.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try {
            javax.crypto.SecretKey key = backupKey(password, salt,
                    BACKUP_PBKDF2_ITERATIONS);
            javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
            c.init(javax.crypto.Cipher.ENCRYPT_MODE, key,
                    new javax.crypto.spec.GCMParameterSpec(128, iv));
            byte[] ct = c.doFinal(plainBytes);
            java.util.Base64.Encoder e = java.util.Base64.getEncoder();
            return "AEGIS-ENC-2\n" + BACKUP_PBKDF2_ITERATIONS + "\n"
                    + e.encodeToString(salt) + "\n"
                    + e.encodeToString(iv) + "\n" + e.encodeToString(ct);
        } finally { java.util.Arrays.fill(plainBytes, (byte) 0); }
    }
    public static String decryptBackup(String payload, String password) throws Exception {
        if (payload == null) throw new IllegalArgumentException("empty backup");
        if (password == null || password.isEmpty())
            throw new IllegalArgumentException("backup password required");
        if (payload.length() > MAX_BACKUP_PAYLOAD_CHARS)
            throw new IllegalArgumentException("backup too large");
        String[] parts = payload.trim().split("\\R");
        int iterations; String saltB64, ivB64, ctB64;
        if (parts.length == 5 && "AEGIS-ENC-2".equals(parts[0].trim())) {
            try { iterations = Integer.parseInt(parts[1].trim()); }
            catch (Exception e) {
                throw new IllegalArgumentException("bad backup parameters");
            }
            // Bound work factor: a crafted file must not hang the phone,
            // and a weakened file must not silently downgrade security.
            if (iterations < 100_000 || iterations > 2_000_000)
                throw new IllegalArgumentException("bad backup parameters");
            saltB64 = parts[2]; ivB64 = parts[3]; ctB64 = parts[4];
        } else if (parts.length == 4 && "AEGIS-ENC-1".equals(parts[0].trim())) {
            iterations = 120_000;
            saltB64 = parts[1]; ivB64 = parts[2]; ctB64 = parts[3];
        } else {
            throw new IllegalArgumentException("not an encrypted Aegis backup");
        }
        java.util.Base64.Decoder d = java.util.Base64.getDecoder();
        byte[] salt = d.decode(saltB64.trim()), iv = d.decode(ivB64.trim());
        byte[] ct = d.decode(ctB64.trim());
        try {
            if (salt.length < 16 || salt.length > 32 || iv.length != 12
                    || ct.length < 16
                    || ct.length > MAX_BACKUP_PLAIN_BYTES + 16)
                throw new IllegalArgumentException("bad backup parameters");
            javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
            c.init(javax.crypto.Cipher.DECRYPT_MODE,
                    backupKey(password, salt, iterations),
                    new javax.crypto.spec.GCMParameterSpec(128, iv));
            byte[] plain = c.doFinal(ct);
            try {
                return new String(plain, java.nio.charset.StandardCharsets.UTF_8);
            } finally { java.util.Arrays.fill(plain, (byte) 0); }
        } finally {
            java.util.Arrays.fill(salt, (byte) 0);
            java.util.Arrays.fill(iv, (byte) 0);
            java.util.Arrays.fill(ct, (byte) 0);
        }
    }
    private static javax.crypto.SecretKey backupKey(String password, byte[] salt,
            int iterations) throws Exception {
        javax.crypto.SecretKeyFactory f =
                javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        char[] pw = password == null ? new char[0] : password.toCharArray();
        javax.crypto.spec.PBEKeySpec spec = new javax.crypto.spec.PBEKeySpec(
                pw, salt, iterations, 256);
        try {
            byte[] encoded = f.generateSecret(spec).getEncoded();
            try {
                return new javax.crypto.spec.SecretKeySpec(encoded, "AES");
            } finally { java.util.Arrays.fill(encoded, (byte) 0); }
        } finally {
            spec.clearPassword();
            java.util.Arrays.fill(pw, '\0');
        }
    }

    private static String join(List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        String[] units = {"KB", "MB", "GB", "TB"};
        double v = bytes;
        int u = -1;
        while (v >= 1024 && u < units.length - 1) { v /= 1024; u++; }
        return String.format(Locale.US, "%.1f %s", v, units[u]);
    }

    /** Bengali "x seconds/minutes ago" for handshake age. */
    public static String handshakeAge(long handshakeEpochMillis, long nowMillis) {
        if (handshakeEpochMillis <= 0) return "no handshake yet";
        long sec = Math.max(0, (nowMillis - handshakeEpochMillis) / 1000);
        if (sec < 5) return "just now";
        if (sec < 60) return sec + " seconds ago";
        if (sec < 3600) return (sec / 60) + " minutes ago";
        return (sec / 3600) + " hours ago";
    }

    /** Tunnel names must match WireGuard's pattern; we use internal ids. */
    public static String tunnelId(int n) { return "shahriar" + n; }

    public static String guessCountry(String nameOrEndpoint) {
        if (nameOrEndpoint == null) return "";
        Detected d = detectServer("Endpoint = " + nameOrEndpoint + "\n", nameOrEndpoint);
        return d.country;
    }

    /** Replace/insert a key in a named section of a wg-quick config. */
    public static String setConfigValue(String conf, String section, String key, String value) {
        java.util.List<String> out = new ArrayList<>();
        boolean inSection = false, done = false;
        for (String raw : conf.split("\\R", -1)) {
            String t = raw.trim();
            if (t.startsWith("[")) {
                if (inSection && !done && value != null) { out.add(key + " = " + value); done = true; }
                inSection = isSection(t, section);
                out.add(raw); continue;
            }
            int eq = t.indexOf('=');
            if (inSection && eq > 0 && t.substring(0, eq).trim().equalsIgnoreCase(key)) {
                if (!done && value != null) { out.add(key + " = " + value); done = true; }
                continue;
            }
            out.add(raw);
        }
        if (inSection && !done && value != null) out.add(key + " = " + value);
        return String.join("\n", out);
    }

    // Routes covering all IPv4 except private LAN ranges (10/8, 172.16/12, 192.168/16).
    public static final String LAN_BYPASS_ALLOWED_IPS =
        "0.0.0.0/5, 8.0.0.0/7, 11.0.0.0/8, 12.0.0.0/6, 16.0.0.0/4, 32.0.0.0/3, "
        + "64.0.0.0/2, 128.0.0.0/3, 160.0.0.0/5, 168.0.0.0/6, 172.0.0.0/12, "
        + "172.32.0.0/11, 172.64.0.0/10, 172.128.0.0/9, 173.0.0.0/8, 174.0.0.0/7, "
        + "176.0.0.0/4, 192.0.0.0/9, 192.128.0.0/11, 192.160.0.0/13, 192.169.0.0/16, "
        + "192.170.0.0/15, 192.172.0.0/14, 192.176.0.0/12, 192.192.0.0/10, "
        + "193.0.0.0/8, 194.0.0.0/7, 196.0.0.0/6, 200.0.0.0/5, 208.0.0.0/4, 224.0.0.0/3";

    /**
     * Apply user settings to a profile config at connect time.
     * dns/mtu/keepalive null or <=0 means "keep profile value".
     */
    /** AdGuard DNS pair used when ad-blocking is on. */
    public static final String ADGUARD_DNS = "94.140.14.14, 94.140.15.15";
    public static final String ADGUARD_FAMILY_DNS = "94.140.14.15, 94.140.15.16";

    /** True when every resolver in the list is an AdGuard ad-blocking
     *  resolver. A mixed list (AdGuard + Cloudflare) lets the system
     *  ask the non-blocking resolver, so ads slip through: not safe. */
    public static boolean isAdBlockingDns(String dns) {
        if (dns == null || dns.trim().isEmpty()) return false;
        for (String part : dns.split(",")) {
            String ip = part.trim();
            if (!ip.equals("94.140.14.14") && !ip.equals("94.140.15.15")
                    && !ip.equals("94.140.14.15") && !ip.equals("94.140.15.16"))
                return false;
        }
        return true;
    }

    /** DNS that must reach the tunnel. Ad-block ON (the default)
     *  forces AdGuard over profile/preset/custom non-blocking DNS —
     *  previously the default was the profile/Cloudflare DNS, so
     *  in-app ads were never blocked unless AdGuard was hand-picked. */
    public static String effectiveDns(boolean adBlock, String chosenDns,
                                      String profileDns) {
        String dns = chosenDns == null ? "" : chosenDns.trim();
        if (adBlock)
            return isAdBlockingDns(dns) ? dns : ADGUARD_DNS;
        if (!dns.isEmpty()) return dns;
        if (profileDns != null && !profileDns.trim().isEmpty())
            return profileDns.trim();
        return "1.1.1.1, 1.0.0.1";
    }

    public static String applySettings(String conf, String dns, int mtu, int keepalive,
                                       boolean lanBypass, boolean blockIpv6) {
        String out = conf;
        if (dns != null && !dns.isEmpty())
            out = setConfigValue(out, "Interface", "DNS", dns);
        if (mtu > 0)
            out = setConfigValue(out, "Interface", "MTU", String.valueOf(mtu));
        // Apply to EVERY [Peer] section: multi-peer configs previously
        // kept keepalive/LAN/IPv6 settings on peer 2+ untouched (leak).
        if (keepalive > 0)
            out = setConfigValueAllPeers(out, "PersistentKeepalive",
                    String.valueOf(keepalive));
        if (lanBypass) {
            // ::/0 stays tunnelled even when blockIpv6 is off: LAN bypass
            // replaces AllowedIPs, so omitting it would leak all IPv6
            // outside the tunnel instead of merely not blocking it.
            String v = LAN_BYPASS_ALLOWED_IPS + ", ::/0";
            out = setConfigValueAllPeers(out, "AllowedIPs", v);
        } else if (blockIpv6) {
            out = appendIpv6ToAllPeers(out);
        }
        return out;
    }

    /** Set key in every [Peer] section (insert if missing). */
    public static String setConfigValueAllPeers(String conf, String key, String value) {
        java.util.List<String> out = new ArrayList<>();
        boolean inPeer = false, doneInSection = false;
        for (String raw : conf.split("\\R", -1)) {
            String t = raw.trim();
            if (t.startsWith("[")) {
                if (inPeer && !doneInSection) out.add(key + " = " + value);
                inPeer = isSection(t, "Peer");
                doneInSection = false;
                out.add(raw); continue;
            }
            int eq = t.indexOf('=');
            if (inPeer && eq > 0 && t.substring(0, eq).trim().equalsIgnoreCase(key)) {
                if (!doneInSection) { out.add(key + " = " + value); doneInSection = true; }
                continue;
            }
            out.add(raw);
        }
        if (inPeer && !doneInSection) out.add(key + " = " + value);
        return String.join("\n", out);
    }

    /** Append ::/0 to every peer's AllowedIPs (insert full-tunnel if missing). */
    public static String appendIpv6ToAllPeers(String conf) {
        java.util.List<String> out = new ArrayList<>();
        boolean inPeer = false, sawAllowed = false;
        for (String raw : conf.split("\\R", -1)) {
            String t = raw.trim();
            if (t.startsWith("[")) {
                if (inPeer && !sawAllowed) out.add("AllowedIPs = 0.0.0.0/0, ::/0");
                inPeer = isSection(t, "Peer");
                sawAllowed = false;
                out.add(raw); continue;
            }
            int eq = t.indexOf('=');
            if (inPeer && eq > 0 && t.substring(0, eq).trim().equalsIgnoreCase("AllowedIPs")) {
                sawAllowed = true;
                String v = t.substring(eq + 1).trim();
                // Comment-safe: "::/0" inside a # comment does not count,
                // and the appended route must land before the comment.
                String comment = "";
                int hash = v.indexOf('#');
                if (hash >= 0) { comment = " " + v.substring(hash); v = v.substring(0, hash).trim(); }
                boolean hasV6 = false;
                for (String tok : v.split(",")) {
                    String x = tok.trim().toLowerCase(Locale.ROOT);
                    if (x.equals("::/0") || x.equals("0::/0")) hasV6 = true;
                }
                if (!hasV6) raw = "AllowedIPs = " + v + ", ::/0" + comment;
            }
            out.add(raw);
        }
        if (inPeer && !sawAllowed) out.add("AllowedIPs = 0.0.0.0/0, ::/0");
        return String.join("\n", out);
    }

    /** True when every [Peer] section carries key (keepalive respect). */
    public static boolean allPeersHave(String conf, String key) {
        if (conf == null) return false;
        boolean inPeer = false, anyPeer = false, has = false;
        for (String raw : conf.split("\\R")) {
            String t = raw.trim();
            if (t.startsWith("[")) {
                if (inPeer && !has) return false;
                inPeer = isSection(t, "Peer");
                if (inPeer) { anyPeer = true; has = false; }
                continue;
            }
            int eq = t.indexOf('=');
            if (inPeer && eq > 0
                    && t.substring(0, eq).trim().equalsIgnoreCase(key)) has = true;
        }
        return anyPeer && has;
    }

    /** WireGuard key: base64 decoding to exactly 32 bytes. */
    public static boolean validWireGuardKey(String v) {
        if (v == null) return false;
        String x = v.trim();
        int hash = x.indexOf('#');
        if (hash >= 0) x = x.substring(0, hash).trim();
        if (x.length() != 44) return false;
        try { return java.util.Base64.getDecoder().decode(x).length == 32; }
        catch (Exception e) { return false; }
    }

    public static boolean validIpv4(String v) {
        if (v == null) return false;
        String[] o = v.trim().split("\\.", -1);
        if (o.length != 4) return false;
        for (String x : o) {
            if (x.isEmpty() || x.length() > 3) return false;
            if (x.length() > 1 && x.charAt(0) == '0') return false;
            for (char c : x.toCharArray()) if (!Character.isDigit(c)) return false;
            if (Integer.parseInt(x) > 255) return false;
        }
        return true;
    }

    /** Strict IPv6 literal (no DNS lookup, zone ids rejected). */
    public static boolean validIpv6(String v) {
        if (v == null) return false;
        String x = v.trim();
        if (!x.contains(":") || x.contains("%")) return false;
        int dc = x.indexOf("::");
        if (dc >= 0 && x.indexOf("::", dc + 2) >= 0) return false;
        String[] sides = dc >= 0
                ? new String[]{x.substring(0, dc), x.substring(dc + 2)}
                : new String[]{x};
        int groups = 0;
        for (String side : sides) {
            if (side.isEmpty()) continue;
            for (String g : side.split(":", -1)) {
                if (g.isEmpty()) return false;
                if (g.contains(".")) { // embedded IPv4 tail counts as 2 groups
                    if (!validIpv4(g)) return false;
                    groups += 2;
                } else {
                    if (g.length() > 4) return false;
                    for (char c : g.toCharArray())
                        if (Character.digit(c, 16) < 0) return false;
                    groups++;
                }
            }
        }
        return dc >= 0 ? groups <= 7 : groups == 8;
    }

    public static boolean validIpAddress(String v) {
        return validIpv4(v) || validIpv6(v);
    }

    /** CIDR or bare IP (bare = host route). Prefix bounds per family. */
    public static boolean validCidr(String v) {
        if (v == null) return false;
        String x = v.trim();
        int slash = x.lastIndexOf('/');
        if (slash < 0) return validIpAddress(x);
        String ip = x.substring(0, slash).trim();
        String pre = x.substring(slash + 1).trim();
        if (!validIpAddress(ip) || pre.isEmpty() || pre.length() > 3) return false;
        for (char c : pre.toCharArray()) if (!Character.isDigit(c)) return false;
        int n = Integer.parseInt(pre);
        return n >= 0 && n <= (ip.contains(":") ? 128 : 32);
    }

    public static boolean validHostname(String v) {
        if (v == null) return false;
        String x = v.trim();
        if (x.endsWith(".")) x = x.substring(0, x.length() - 1);
        if (x.isEmpty() || x.length() > 253) return false;
        if (validIpAddress(x)) return true;
        for (String label : x.split("\\.", -1)) {
            if (label.isEmpty() || label.length() > 63
                    || label.startsWith("-") || label.endsWith("-")) return false;
            for (char c : label.toCharArray())
                if (!Character.isLetterOrDigit(c) && c != '-' && c != '_')
                    return false;
        }
        return true;
    }

    /** Endpoint port, or -1. Hostname endpoints need host:port;
     *  IPv6 endpoints need [addr]:port. */
    public static int endpointPort(String endpoint) {
        if (endpoint == null) return -1;
        String e = endpoint.trim();
        int hash = e.indexOf('#');
        if (hash >= 0) e = e.substring(0, hash).trim();
        String port;
        if (e.startsWith("[")) {
            int close = e.indexOf(']');
            if (close < 0 || close + 1 >= e.length() || e.charAt(close + 1) != ':')
                return -1;
            port = e.substring(close + 2);
        } else {
            int colon = e.lastIndexOf(':');
            if (colon <= 0 || e.indexOf(':') != colon) return -1;
            port = e.substring(colon + 1);
        }
        port = port.trim();
        if (port.isEmpty() || port.length() > 5) return -1;
        for (char c : port.toCharArray()) if (!Character.isDigit(c)) return -1;
        int n = Integer.parseInt(port);
        return (n >= 1 && n <= 65535) ? n : -1;
    }

    /** Import validation beyond parser: a config with no endpoint/address
     *  parses fine but can never connect (failover loop). EVERY peer is
     *  validated (keys are base64 32-byte, Address/AllowedIPs are CIDRs,
     *  Endpoint has a valid host and port, DNS entries are IPs).
     *  Returns error or null. */
    public static String configProblem(String conf) {
        if (conf == null || conf.trim().isEmpty()) return "empty config";
        String c = conf.replace("\uFEFF", "");
        if (!looksLikeWireGuardConfig(c)) return "not a WireGuard config";
        // Collect sections in order: name -> key(lower) -> values
        java.util.List<String[]> sections = new ArrayList<>(); // {name}
        java.util.List<java.util.Map<String, java.util.List<String>>> bodies =
                new ArrayList<>();
        java.util.Map<String, java.util.List<String>> cur = null;
        for (String raw : c.split("\\R")) {
            String t = raw.trim();
            if (t.isEmpty() || t.startsWith("#") || t.startsWith(";")) continue;
            if (t.startsWith("[")) {
                int close = t.indexOf(']');
                String name = close > 1 ? t.substring(1, close).trim() : "";
                sections.add(new String[]{name});
                cur = new java.util.HashMap<>();
                bodies.add(cur);
                continue;
            }
            int eq = t.indexOf('=');
            if (cur == null || eq <= 0) continue;
            String k = t.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            String v = t.substring(eq + 1).trim();
            int hash = v.indexOf('#');
            if (hash >= 0) v = v.substring(0, hash).trim();
            cur.computeIfAbsent(k, kk -> new ArrayList<>()).add(v);
        }
        int interfaces = 0, peers = 0;
        for (int i = 0; i < sections.size(); i++) {
            String name = sections.get(i)[0];
            java.util.Map<String, java.util.List<String>> b = bodies.get(i);
            java.util.function.Function<String, java.util.List<String>> all =
                    k -> b.containsKey(k) ? b.get(k)
                            : java.util.Collections.emptyList();
            java.util.function.Function<String, String> first =
                    k -> all.apply(k).isEmpty() ? null : all.apply(k).get(0);
            // Duplicate singleton keys are rejected, never first-wins:
            // the WireGuard parser may take the LAST occurrence, so
            // validating only the first let a second invalid/shadow
            // PrivateKey/PublicKey/Endpoint/... slip through import
            // and fail (or connect elsewhere) at connect time.
            // List keys (Address/DNS/AllowedIPs) may repeat in
            // wg-quick configs, so every occurrence is validated.
            if (name.equalsIgnoreCase("Interface")) {
                interfaces++;
                if (interfaces > 1) return "duplicate [Interface] section";
                for (String k : new String[]{"privatekey", "listenport",
                        "fwmark", "mtu", "table", "saveconfig",
                        "includedapplications", "excludedapplications"})
                    if (all.apply(k).size() > 1)
                        return "duplicate " + k + " in [Interface]";
                if (!validWireGuardKey(first.apply("privatekey")))
                    return "missing/invalid PrivateKey in [Interface] (must be a 32-byte base64 key)";
                if (all.apply("address").isEmpty())
                    return "missing Address in [Interface]";
                for (String addr : all.apply("address")) {
                    if (addr.isEmpty())
                        return "missing Address in [Interface]";
                    for (String a : addr.split(","))
                        if (!validCidr(a))
                            return "invalid Address in [Interface]: " + a.trim();
                }
                for (String dns : all.apply("dns"))
                    if (!dns.isEmpty() && !validDnsList(dns))
                        return "invalid DNS in [Interface] (IP addresses only)";
                String mtu = first.apply("mtu");
                if (mtu != null && !mtu.isEmpty()) {
                    try {
                        int m = Integer.parseInt(mtu.trim());
                        if (m < 576 || m > 9000) return "invalid MTU in [Interface]";
                    } catch (Exception e) { return "invalid MTU in [Interface]"; }
                }
            } else if (name.equalsIgnoreCase("Peer")) {
                peers++;
                String where = " in [Peer] " + peers;
                for (String k : new String[]{"publickey", "presharedkey",
                        "endpoint", "persistentkeepalive"})
                    if (all.apply(k).size() > 1)
                        return "duplicate " + k + where;
                if (!validWireGuardKey(first.apply("publickey")))
                    return "missing/invalid PublicKey" + where + " (must be a 32-byte base64 key)";
                String psk = first.apply("presharedkey");
                if (psk != null && !psk.isEmpty() && !validWireGuardKey(psk))
                    return "invalid PresharedKey" + where;
                String ep = first.apply("endpoint");
                if (ep == null || ep.isEmpty()) return "missing Endpoint" + where;
                if (endpointPort(ep) < 0)
                    return "invalid Endpoint port" + where + " (need host:port, 1-65535)";
                if (!validHostname(endpointHost(ep)))
                    return "invalid Endpoint host" + where;
                if (all.apply("allowedips").isEmpty())
                    return "missing AllowedIPs" + where;
                for (String allowed : all.apply("allowedips")) {
                    if (allowed.isEmpty())
                        return "missing AllowedIPs" + where;
                    for (String a : allowed.split(","))
                        if (!validCidr(a))
                            return "invalid AllowedIPs" + where + ": " + a.trim();
                }
                String ka = first.apply("persistentkeepalive");
                if (ka != null && !ka.isEmpty()) {
                    try {
                        int k = Integer.parseInt(ka.trim());
                        if (k < 0 || k > 65535)
                            return "invalid PersistentKeepalive" + where;
                    } catch (Exception e) {
                        return "invalid PersistentKeepalive" + where;
                    }
                }
            }
        }
        if (interfaces == 0) return "missing [Interface]";
        if (peers == 0) return "missing [Peer]";
        return null;
    }

    /** Honest health score 0-100 from measured handshake age, ping, throughput. */
    public static int healthScore(long handshakeAgeSec, long pingMs, long bytesPerSec) {
        if (handshakeAgeSec < 0) return 0;
        int score = 100;
        if (handshakeAgeSec > 30) score -= (int) Math.min(55, (handshakeAgeSec - 30) / 3);
        if (pingMs >= 0) {
            if (pingMs > 80) score -= (int) Math.min(25, (pingMs - 80) / 8);
        } else score -= 8;
        if (bytesPerSec <= 0) score -= 5;
        return Math.max(0, Math.min(100, score));
    }

    /** Smart reconnect backoff: 5s doubling, capped at 60s. */
    public static int backoffSeconds(int attempt) {
        int a = Math.max(0, Math.min(attempt, 4));
        return Math.min(60, 5 << a);
    }

    public static boolean validDnsList(String s){
        if(s==null||s.trim().isEmpty()) return false;
        for(String part:s.split(",")) if(!validIpAddress(part.trim())) return false;
        return true;
    }
    /** Private / loopback / link-local / CGNAT resolver: unreachable (or
     *  leaking) when LAN bypass routes around it. Proper ranges only —
     *  172.32.x.x is public, 100.64/10 and fd00::/8 are not. */
    public static boolean isPrivateDnsAddress(String v) {
        if (v == null) return false;
        String x = v.trim().toLowerCase(Locale.ROOT);
        if (validIpv4(x)) {
            String[] o = x.split("\\.");
            int a = Integer.parseInt(o[0]), b = Integer.parseInt(o[1]);
            return a == 10 || a == 127 || a == 0
                    || (a == 172 && b >= 16 && b <= 31)
                    || (a == 192 && b == 168)
                    || (a == 169 && b == 254)
                    || (a == 100 && b >= 64 && b <= 127)
                    || a >= 224;
        }
        if (validIpv6(x)) {
            if (x.equals("::1") || x.equals("::")) return true;
            // Expand first group for fe80::/10 and fc00::/7 checks.
            String first = x.startsWith("::") ? "0" : x.split(":")[0];
            int g;
            try { g = Integer.parseInt(first, 16); } catch (Exception e) { return false; }
            return (g & 0xFFC0) == 0xFE80 || (g & 0xFE00) == 0xFC00;
        }
        return false;
    }
    public static boolean dnsListHasPrivate(String s) {
        if (s == null) return false;
        for (String part : s.split(","))
            if (isPrivateDnsAddress(part)) return true;
        return false;
    }
    public static int compareVersions(String a,String b){
        String[] x=a.replaceFirst("^[vV]","").split("\\."),y=b.replaceFirst("^[vV]","").split("\\.");
        for(int i=0;i<Math.max(x.length,y.length);i++){
            int xv=i<x.length?parseIntSafe(x[i]):0, yv=i<y.length?parseIntSafe(y[i]):0;
            if(xv!=yv) return xv<yv?-1:1;}
        return 0;
    }
    private static int parseIntSafe(String s){try{return Integer.parseInt(s.replaceAll("[^0-9]",""));}catch(Exception e){return 0;}}
    public static long pauseRemainingMs(long until,long now){return Math.max(0,until-now);}
    public static boolean dataAlertDue(long usedBytes,int limitMb,long lastAlertDay,long today){
        return limitMb>0 && usedBytes>=limitMb*1024L*1024L && lastAlertDay!=today;
    }
    public static int chooseMtu(int[] candidates,boolean[] ok){
        int best=1280; for(int i=0;i<candidates.length;i++) if(ok[i]&&candidates[i]>best&&candidates[i]<=1420) best=candidates[i];
        return best;
    }
    public static boolean matchesSearch(String hay,String q){
        return q==null||q.trim().isEmpty()||(hay!=null&&hay.toLowerCase(Locale.ROOT).contains(q.trim().toLowerCase(Locale.ROOT)));
    }

    // ---------- v1.4: auto-detect server from config ----------
    public static final class Detected {
        public String country = "";      // e.g. USA, Singapore; "" = unknown
        public String code = "";         // e.g. US, SG
        public String serverLabel = "";  // e.g. US-FREE#1
        public String provider = "";     // e.g. Proton VPN
        public String endpoint = "";
        public String host = "";
        public String dns = "";
        public String suggestedName = "My VPN";
        public boolean known() { return !country.isEmpty(); }
    }

    // code, country, aliases/city tokens (lowercase, comma separated)
    private static final String[][] COUNTRY_TABLE = {
        {"US","USA","united states,usa,america,new york,los angeles,chicago,dallas,miami,ashburn,seattle,denver,atlanta"},
        {"SG","Singapore","singapore"},
        {"JP","Japan","japan,tokyo,osaka"},
        {"CA","Canada","canada,toronto,vancouver,montreal"},
        {"NL","Netherlands","netherlands,holland,amsterdam"},
        {"CH","Switzerland","switzerland,zurich,geneva"},
        {"RO","Romania","romania,bucharest"},
        {"PL","Poland","poland,warsaw"},
        {"NO","Norway","norway,oslo"},
        {"MX","Mexico","mexico,mexico city"},
        {"DE","Germany","germany,frankfurt,berlin,munich"},
        {"FR","France","france,paris,marseille"},
        {"GB","United Kingdom","united kingdom,britain,england,london,manchester"},
        {"AU","Australia","australia,sydney,melbourne,perth"},
        {"HK","Hong Kong","hong kong"},
        {"IN","India","india,mumbai,delhi,chennai,bangalore"},
        {"KR","South Korea","south korea,korea,seoul"},
        {"ES","Spain","spain,madrid,barcelona"},
        {"IT","Italy","italy,milan,rome"},
        {"SE","Sweden","sweden,stockholm"},
        {"FI","Finland","finland,helsinki"},
        {"IS","Iceland","iceland,reykjavik"},
        {"IE","Ireland","ireland,dublin"},
        {"BD","Bangladesh","bangladesh,dhaka"},
        {"CN","China","china,beijing,shanghai,shenzhen"},
        {"UK","United Kingdom","london"},
        {"AE","UAE","uae,emirates,dubai"},
        {"TR","Turkey","turkey,turkiye,istanbul"},
        {"BR","Brazil","brazil,sao paulo"},
        {"ZA","South Africa","south africa,johannesburg"},
        {"NZ","New Zealand","new zealand,auckland"},
        {"AT","Austria","austria,vienna"},
        {"BE","Belgium","belgium,brussels"},
        {"CZ","Czechia","czechia,czech,prague"},
        {"DK","Denmark","denmark,copenhagen"},
        {"PT","Portugal","portugal,lisbon"},
        {"GR","Greece","greece,athens"},
        {"HU","Hungary","hungary,budapest"},
        {"ID","Indonesia","indonesia,jakarta"},
        {"MY","Malaysia","malaysia,kuala lumpur"},
        {"TH","Thailand","thailand,bangkok"},
        {"VN","Vietnam","vietnam,hanoi"},
        {"PH","Philippines","philippines,manila"},
        {"TW","Taiwan","taiwan,taipei"},
        {"AR","Argentina","argentina,buenos aires"},
        {"CL","Chile","chile,santiago"},
        {"CO","Colombia","colombia,bogota"},
        {"EG","Egypt","egypt,cairo"},
        {"NG","Nigeria","nigeria,lagos"},
        {"PK","Pakistan","pakistan,karachi,lahore"},
        {"LK","Sri Lanka","sri lanka,colombo"},
        {"NP","Nepal","nepal,kathmandu"},
    };

    public static String[] countryNames() {
        String[] out = new String[COUNTRY_TABLE.length];
        for (int i = 0; i < COUNTRY_TABLE.length; i++)
            out[i] = COUNTRY_TABLE[i][1] + " (" + COUNTRY_TABLE[i][0] + ")";
        return out;
    }
    public static String countryNameAt(int i) { return COUNTRY_TABLE[i][1]; }
    public static String codeForCountry(String country) {
        if (country == null) return "";
        for (String[] e : COUNTRY_TABLE)
            if (e[1].equalsIgnoreCase(country.trim())) return e[0];
        return "";
    }

    public static String endpointHost(String endpoint) {
        if (endpoint == null) return "";
        String h = endpoint.trim();
        if (h.startsWith("[")) { int e = h.indexOf(']'); return e > 0 ? h.substring(1, e) : h; }
        int colon = h.lastIndexOf(':');
        if (colon > 0 && h.indexOf(':') == colon) h = h.substring(0, colon);
        h = h.trim();
        if (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        return h;
    }

    public static boolean isIpAddress(String host) {
        return validIpAddress(host == null ? null : host.trim());
    }

    private static String sha256Hex(String v) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(v.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format(Locale.US, "%02x", b));
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    /** Duplicate identity: private-key hash + interface address + every
     *  peer (normalised endpoint host — trailing dot/case removed — port,
     *  public key, preshared-key hash). Two configs for the same device
     *  identity collide even if renamed/reordered; different private keys
     *  (different devices) never do. Raw keys are never in the identity. */
    public static String duplicateKey(String conf) {
        if (conf == null) return "";
        String priv = sectionValue(conf, "Interface", "PrivateKey");
        String addr = sectionValue(conf, "Interface", "Address");
        if (priv == null || priv.isEmpty()) return "";
        java.util.List<String> peerKeys = new ArrayList<>();
        // Walk peers in order; sectionValue alone would only see peer 1.
        boolean inPeer = false;
        String ep = null, pk = null, psk = null;
        java.util.List<String[]> peers = new ArrayList<>();
        for (String raw : conf.split("\\R")) {
            String t = raw.trim();
            if (t.startsWith("[")) {
                if (inPeer) peers.add(new String[]{ep, pk, psk});
                inPeer = isSection(t, "Peer");
                ep = pk = psk = null;
                continue;
            }
            if (!inPeer) continue;
            int eq = t.indexOf('=');
            if (eq <= 0) continue;
            String k = t.substring(0, eq).trim();
            String v = t.substring(eq + 1).trim();
            int hash = v.indexOf('#');
            if (hash >= 0) v = v.substring(0, hash).trim();
            if (k.equalsIgnoreCase("Endpoint")) ep = v;
            else if (k.equalsIgnoreCase("PublicKey")) pk = v;
            else if (k.equalsIgnoreCase("PresharedKey")) psk = v;
        }
        if (inPeer) peers.add(new String[]{ep, pk, psk});
        if (peers.isEmpty()) return "";
        for (String[] peer : peers) {
            if (peer[0] == null || peer[1] == null
                    || peer[0].isEmpty() || peer[1].isEmpty()) return "";
            String host = endpointHost(peer[0]).toLowerCase(Locale.ROOT);
            peerKeys.add(host + ":" + endpointPort(peer[0]) + "|" + peer[1].trim()
                    + "|" + (peer[2] == null || peer[2].isEmpty()
                            ? "" : sha256Hex(peer[2].trim())));
        }
        java.util.Collections.sort(peerKeys);
        String normAddr = addr == null ? ""
                : addr.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
        return sha256Hex(priv.trim()) + "|" + normAddr + "|"
                + String.join(";", peerKeys);
    }
    public static boolean isDuplicate(String confA, String confB) {
        String a = duplicateKey(confA), b = duplicateKey(confB);
        return !a.isEmpty() && a.equals(b);
    }

    /**
     * Detect which server a config belongs to, from endpoint hostname,
     * filename and config comments. Never guesses: bare IP / unknown
     * hostname returns known()==false ("Unknown server").
     */
    public static Detected detectServer(String conf, String filename) {
        Detected d = new Detected();
        d.endpoint = configValue(conf, "Endpoint");
        if (d.endpoint == null) d.endpoint = "";
        d.host = endpointHost(d.endpoint);
        String dns = configValue(conf, "DNS");
        d.dns = dns == null ? "" : dns;
        String host = d.host.toLowerCase(Locale.ROOT);
        String file = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        String comments = "";
        if (conf != null) for (String raw : conf.split("\\R")) {
            String t = raw.trim();
            if (t.startsWith("#")) comments += " " + t.substring(1).toLowerCase(Locale.ROOT);
        }
        if (host.contains("protonvpn") || host.contains("proton.me")
                || file.contains("proton") || comments.contains("proton"))
            d.provider = "Proton VPN";
        else if (host.contains("mullvad")) d.provider = "Mullvad";
        else if (host.contains("windscribe")) d.provider = "Windscribe";
        else if (host.contains("ivpn")) d.provider = "IVPN";
        else if (host.contains("azirevpn")) d.provider = "AzireVPN";

        // 1) Proton-style code token at start of a hostname label or filename:
        //    us-free-1, sg-free-01, jp-..., also us_free_1 / US-FREE#1 in filename
        String label = host.contains(".") ? host.substring(0, host.indexOf('.')) : host;
        // Host label code token is trustworthy; filename only with a
        // server-ish shape (us-free-1, sg2) — "my-vpn.conf" must NOT
        // become Malaysia, "at-home" must NOT become Austria.
        for (String[] e : COUNTRY_TABLE) {
            String code = e[0].toLowerCase(Locale.ROOT);
            String normLabel = label.replace('_', '-');
            String normFile = file.replace('_', '-').replace('#', '-');
            boolean hostHit = normLabel.equals(code)
                    || normLabel.startsWith(code + "-")
                    || normLabel.matches(code + "\\d+.*");
            boolean fileHit = normFile.contains(code + "-free")
                    || normFile.matches(".*(^|[-_ ])" + code + "\\d+.*")
                    || (normFile.equals(code + ".conf")
                        && (code.equals("us") || code.equals("sg")
                            || code.equals("jp") || code.equals("ca")
                            || code.equals("uk") || code.equals("cn")));
            if (hostHit || fileHit) { d.code = e[0]; d.country = e[1]; break; }
        }
        // 2) Country / city names in host, filename or comments
        if (!d.known()) {
            // Host first, then filename, then comments; whole-word alias
            // match so "indiana" != India and "prometheus" != Rome.
            outer:
            for (String hay : new String[]{host, file, comments}) {
                for (String[] e : COUNTRY_TABLE) {
                    for (String alias : e[2].split(",")) {
                        if (alias.length() < 4) continue;
                        java.util.regex.Matcher mm = java.util.regex.Pattern
                                .compile("(?<![a-z])" + java.util.regex.Pattern.quote(alias)
                                        + "(?![a-z])")
                                .matcher(hay);
                        if (mm.find()) { d.code = e[0]; d.country = e[1]; break outer; }
                    }
                }
            }
        }
        // Server label, e.g. US-FREE#1 from us-free-1 / us-free-01
        String labelSrc = !label.isEmpty() && !isIpAddress(d.host) ? label : file;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?i)\\b([a-z]{2})[-_ ]?(free)?[-_ #]?(\\d{1,3})\\b")
                .matcher(labelSrc.replace(".conf", ""));
        if (m.find() && (d.code.isEmpty() || m.group(1).equalsIgnoreCase(d.code))) {
            String num = m.group(3).replaceFirst("^0+(?!$)", "");
            d.serverLabel = m.group(1).toUpperCase(Locale.ROOT)
                    + (m.group(2) != null ? "-FREE#" : "-") + num;
        } else if (!label.isEmpty() && !isIpAddress(d.host)) {
            d.serverLabel = label.toUpperCase(Locale.ROOT);
        }
        if (d.known()) {
            d.suggestedName = d.country + (d.serverLabel.isEmpty() ? " VPN" : " · " + d.serverLabel);
        } else {
            d.suggestedName = d.host.isEmpty() ? "My VPN" : "Server · " + d.host;
        }
        return d;
    }

    /** Distance rank from Bangladesh (lower = nearer = usually faster).
     *  Used only when measured ping is missing/stale; never shown as speed. */
    public static int countryRank(String country) {
        if (country == null) return 50;
        switch (country.trim().toLowerCase(Locale.ROOT)) {
            case "singapore": return 1;
            case "hong kong": return 2;
            case "japan": return 3;
            case "india": return 4;
            case "thailand": case "malaysia": case "indonesia": return 5;
            case "south korea": case "taiwan": case "vietnam": case "philippines": return 6;
            case "australia": case "uae": return 8;
            case "netherlands": case "germany": case "france": case "united kingdom":
            case "switzerland": case "poland": case "romania": case "norway": return 12;
            case "canada": return 15;
            case "usa": return 16;
            case "mexico": return 18;
            default: return 50;
        }
    }
    /** Failover/fastest choice score: fresh measured ping wins; missing or
     *  stale ping falls back to distance rank so a far server (USA) is not
     *  picked blindly over a near one (Singapore). Lower is better. */
    public static long candidateScore(long pingMs, long pingAgeMs, String country) {
        if (pingMs >= 0 && pingAgeMs >= 0 && pingAgeMs <= 6L*3600_000L) return pingMs;
        return 1000L + countryRank(country) * 100L;
    }
    public static boolean pingFresh(long pingAtMs, long nowMs) {
        return pingAtMs > 0 && nowMs - pingAtMs <= 6L*3600_000L;
    }
    /** Honest speed guidance: far server selected while a near one exists. */
    public static boolean farServerWarning(String activeCountry, boolean nearProfileExists) {
        return nearProfileExists && countryRank(activeCountry) >= 12;
    }

    // ---- Motion tokens (motion-design-craft + M3 Expressive, adapted) ----
    // Durations: micro 150-250ms, enter 350-600, exit ~70% of enter,
    // stagger 40-60ms between list items, capped so long lists never crawl.
    public static final int MOTION_MICRO_MS = 180;
    public static final int MOTION_ENTER_MS = 380;
    public static final int MOTION_EXIT_MS = 260;
    public static final int MOTION_PAGE_MS = 340;
    public static long staggerDelayMs(int index) {
        if (index <= 0) return 0;
        return Math.min(index * 45L, 360L);
    }
    /** Ease-out cubic: entering elements land softly. Input clamped 0..1. */
    public static float easeOutCubic(float t) {
        t = Math.max(0f, Math.min(1f, t));
        float u = 1f - t;
        return 1f - u * u * u;
    }
    /** Slightly under-damped settle for spatial motion; overshoot <10%. */
    public static float springSettle(float t) {
        t = Math.max(0f, Math.min(1f, t));
        return (float) (1.0 - Math.exp(-6.0 * t) * Math.cos(6.0 * t));
    }
    // ---- Animation styles: every style is a DIFFERENT motion, not a rename.
    // Each has its own easing curve AND its own transform (direction/scale/
    // rotation/alpha), so Smooth vs Spring vs Bouncy vs Slide look visibly
    // different. Unit tests prove pairwise-distinct curves at sample points.
    public static final int ANIM_SMOOTH = 0, ANIM_SPRING = 1, ANIM_BOUNCY = 2,
            ANIM_ELASTIC = 3, ANIM_FADE = 4, ANIM_SLIDE = 5, ANIM_SCALE = 6,
            ANIM_RISE = 7, ANIM_FLIP = 8, ANIM_BLUR_FADE = 9, ANIM_MINIMAL = 10,
            ANIM_OFF = 11;
    public static final String[] ANIM_NAMES = {
            "Smooth", "Spring", "Bouncy", "Elastic", "Fade", "Slide",
            "Scale / Zoom", "Rise", "Flip", "Blur fade", "Minimal", "Off"};
    public static final String[] ANIM_DESCS = {
            "Soft ease-out glide, slight rise — professional default",
            "Under-damped spring, overshoots then settles",
            "Drops in and bounces like a ball landing",
            "Elastic snap with ringing overshoot",
            "Alpha only — nothing moves, pure cross-fade",
            "Slides in from the side, no fade",
            "Zooms up from small with a back-out pop",
            "Rises from below while fading in",
            "Tilts in 3D around the horizontal axis",
            "Soft-focus fade: slightly large, settles sharp",
            "Barely-there, very short and quiet",
            "No animation at all — instant, fastest"};
    public static int clampAnimStyle(int s) {
        return Math.max(0, Math.min(ANIM_NAMES.length - 1, s));
    }
    /** Easing curve per style. curve(0)=0, curve(1)=1 for every style. */
    public static float animCurve(int style, float t) {
        t = Math.max(0f, Math.min(1f, t));
        if (t == 0f || t == 1f) return t;
        switch (clampAnimStyle(style)) {
            case ANIM_SPRING: // damped oscillation, ~5% overshoot
                return (float) (1.0 - Math.exp(-6.0 * t) * Math.cos(6.0 * t));
            case ANIM_BOUNCY: { // easeOutBounce
                float n1 = 7.5625f, d1 = 2.75f;
                if (t < 1f / d1) return n1 * t * t;
                if (t < 2f / d1) { float u = t - 1.5f / d1; return n1 * u * u + 0.75f; }
                if (t < 2.5f / d1) { float u = t - 2.25f / d1; return n1 * u * u + 0.9375f; }
                float u = t - 2.625f / d1; return n1 * u * u + 0.984375f;
            }
            case ANIM_ELASTIC: // easeOutElastic, ringing overshoot both sides
                return (float) (Math.pow(2, -10 * t)
                        * Math.sin((t * 10 - 0.75) * (2 * Math.PI / 3)) + 1);
            case ANIM_FADE: // smoothstep S-curve
                return t * t * (3f - 2f * t);
            case ANIM_SLIDE: { // easeOutQuint: very fast start, long tail
                float u = 1f - t; return 1f - u * u * u * u * u;
            }
            case ANIM_SCALE: { // easeOutBack: pops past target, comes back
                float s = 1.4f, u = t - 1f;
                return 1f + (s + 1f) * u * u * u + s * u * u;
            }
            case ANIM_RISE: { // easeOutQuart
                float u = 1f - t; return 1f - u * u * u * u;
            }
            case ANIM_FLIP: // easeInOutCubic: slow-fast-slow tilt
                return t < 0.5f ? 4f * t * t * t
                        : 1f - (float) Math.pow(-2f * t + 2f, 3) / 2f;
            case ANIM_BLUR_FADE: // easeOutExpo: rushes in, feather landing
                return 1f - (float) Math.pow(2, -10 * t);
            case ANIM_MINIMAL: // linear, deliberately plain
                return t;
            case ANIM_OFF:
                return 1f;
            default: // ANIM_SMOOTH easeOutCubic
                return easeOutCubic(t);
        }
    }
    // Entrance transform per style: {alphaFrom, txDp, tyDp, scaleFrom, rotXDeg}.
    // tx is multiplied by page direction (+1 forward / -1 back).
    public static float[] animFrom(int style) {
        switch (clampAnimStyle(style)) {
            case ANIM_SPRING:    return new float[]{0f, 0f, 18f, 0.92f, 0f};
            case ANIM_BOUNCY:    return new float[]{0f, 0f, -34f, 0.96f, 0f};
            case ANIM_ELASTIC:   return new float[]{0f, 0f, 10f, 0.80f, 0f};
            case ANIM_FADE:      return new float[]{0f, 0f, 0f, 1f, 0f};
            case ANIM_SLIDE:     return new float[]{1f, 64f, 0f, 1f, 0f};
            case ANIM_SCALE:     return new float[]{0f, 0f, 0f, 0.72f, 0f};
            case ANIM_RISE:      return new float[]{0f, 0f, 42f, 1f, 0f};
            case ANIM_FLIP:      return new float[]{0f, 0f, 8f, 0.96f, 62f};
            case ANIM_BLUR_FADE: return new float[]{0f, 0f, 0f, 1.06f, 0f};
            case ANIM_MINIMAL:   return new float[]{0.35f, 0f, 4f, 1f, 0f};
            case ANIM_OFF:       return new float[]{1f, 0f, 0f, 1f, 0f};
            default:             return new float[]{0f, 14f, 12f, 0.985f, 0f};
        }
    }
    /** Duration factor per style (bounce/elastic need time to read). */
    public static float animDurationFactor(int style) {
        switch (clampAnimStyle(style)) {
            case ANIM_BOUNCY: case ANIM_ELASTIC: return 1.55f;
            case ANIM_SPRING: case ANIM_FLIP: return 1.2f;
            case ANIM_MINIMAL: return 0.45f;
            case ANIM_OFF: return 0f;
            default: return 1f;
        }
    }
    public static boolean animStaggers(int style) {
        int s = clampAnimStyle(style);
        return s != ANIM_OFF && s != ANIM_MINIMAL && s != ANIM_FADE;
    }
    /** Speed choice: 0 Slow, 1 Normal, 2 Fast -> duration multiplier. */
    public static float animSpeedFactor(int speed) {
        return speed <= 0 ? 1.5f : speed >= 2 ? 0.6f : 1f;
    }
    public static long animDurationMs(int style, int speed, long baseMs) {
        if (clampAnimStyle(style) == ANIM_OFF) return 0;
        return Math.max(1, Math.round(baseMs
                * animDurationFactor(style) * animSpeedFactor(speed)));
    }
    /** Background drift speed per style; still for quiet styles. */
    public static float animDriftFactor(int style) {
        switch (clampAnimStyle(style)) {
            case ANIM_OFF: case ANIM_MINIMAL: case ANIM_FADE: return 0f;
            case ANIM_BOUNCY: case ANIM_ELASTIC: return 1.8f;
            case ANIM_SPRING: return 1.3f;
            default: return 1f;
        }
    }

    // ---- UI design styles: distinct palette + surface character each.
    // Palette fields: BG BG2 CARD CARD2 STROKE TEXT MUTED FAINT ACCENT
    // ACCENT2 DANGER AMBER ON_ACCENT NAV_BG. Contrast >=4.5:1 tested.
    public static final String[] UI_NAMES = {"Aegis", "Midnight", "Emerald", "Violet", "Ocean", "Sunset", "Rose", "Mono", "Glass", "Solid", "Neon", "Paper"};
    public static final String[] UI_DESCS = {
            "Ink-navy + mint, the Aegis default",
            "Deep blue night, calm and focused",
            "Forest green, fresh and quiet",
            "Purple dusk, rich and soft",
            "Deep sea teal-blue",
            "Warm orange-pink dusk",
            "Soft pink, gentle and premium",
            "Graphite black & white, no colour",
            "Translucent glass layers, big soft corners",
            "Flat solid surfaces, small corners, amber accent",
            "Black with neon green outline glow",
            "Warm paper tones, book-like calm",
    };
    public static final float[] UI_RADIUS = {1.0f, 1.0f, 1.1f, 1.25f, 1.1f, 1.3f, 1.35f, 0.7f, 1.6f, 0.35f, 0.9f, 0.8f};
    public static final int[] UI_CARD_ALPHA = {255, 255, 255, 255, 255, 255, 255, 255, 175, 255, 235, 255};
    public static final int[][][] UI_PALETTES = {
            { {0xFF05070D, 0xFF0A0F1A, 0xFF0E1420, 0xFF16202F, 0xFF223047, 0xFFF5F7FB, 0xFFA7B2C6, 0xFF8B98B0, 0xFF2EE6A8, 0xFF22C8E5, 0xFFFF6473, 0xFFF2B84B, 0xFF04120C, 0xFF0D1019}, {0xFFF5F6F9, 0xFFECEEF4, 0xFFFFFFFF, 0xFFEFF1F7, 0xFFDCE1EC, 0xFF10131C, 0xFF576176, 0xFF626C82, 0xFF047857, 0xFF0369A1, 0xFFC22E44, 0xFF8F620E, 0xFFFFFFFF, 0xFFFFFFFF} }, // Aegis
            { {0xFF030612, 0xFF060B1E, 0xFF0A1128, 0xFF111A38, 0xFF1E2A52, 0xFFEDF1FF, 0xFFA8B4D8, 0xFF8D9BC4, 0xFF5EA8FF, 0xFF9D7BFF, 0xFFFF6B7A, 0xFFF5C04E, 0xFF03122B, 0xFF050A1A}, {0xFFEEF2FB, 0xFFE2E9F7, 0xFFFFFFFF, 0xFFE8EEFA, 0xFFCBD8F0, 0xFF0B1430, 0xFF4A5A80, 0xFF55688F, 0xFF1D5FD1, 0xFF6A3DF0, 0xFFC22E44, 0xFF8A5A08, 0xFFFFFFFF, 0xFFFFFFFF} }, // Midnight
            { {0xFF04120C, 0xFF071A12, 0xFF0A241A, 0xFF10301F, 0xFF1C4630, 0xFFEDFAF2, 0xFFA5C9B4, 0xFF8AB09A, 0xFF34E39A, 0xFF2DD4BF, 0xFFFF6B7A, 0xFFF2C14E, 0xFF03170E, 0xFF05160E}, {0xFFEFF8F2, 0xFFE0F0E6, 0xFFFFFFFF, 0xFFE6F4EB, 0xFFCBE6D4, 0xFF0A2116, 0xFF466354, 0xFF51705F, 0xFF047857, 0xFF0F766E, 0xFFC22E44, 0xFF8A5A08, 0xFFFFFFFF, 0xFFFFFFFF} }, // Emerald
            { {0xFF0D0718, 0xFF150B26, 0xFF1C1033, 0xFF271847, 0xFF3A2666, 0xFFF3EEFF, 0xFFBCAEE0, 0xFFA08CC8, 0xFFA78BFA, 0xFFE879F9, 0xFFFF6B8A, 0xFFF5C04E, 0xFF180A33, 0xFF100822}, {0xFFF4F0FC, 0xFFE9E1F8, 0xFFFFFFFF, 0xFFEFE9FB, 0xFFDACFF2, 0xFF1D1038, 0xFF5A4A82, 0xFF66548F, 0xFF6D28D9, 0xFFA21CAF, 0xFFC22E44, 0xFF8A5A08, 0xFFFFFFFF, 0xFFFFFFFF} }, // Violet
            { {0xFF03141C, 0xFF06202C, 0xFF0A2A38, 0xFF0F3748, 0xFF1B4A5E, 0xFFEAF7FC, 0xFFA3C6D4, 0xFF86ACBC, 0xFF38D6E8, 0xFF3B82F6, 0xFFFF6B7A, 0xFFF5C04E, 0xFF03202A, 0xFF041A24}, {0xFFEDF6F9, 0xFFDDEEF3, 0xFFFFFFFF, 0xFFE4F2F6, 0xFFC4DEE8, 0xFF0A2530, 0xFF466676, 0xFF51707F, 0xFF0369A1, 0xFF1D4ED8, 0xFFC22E44, 0xFF8A5A08, 0xFFFFFFFF, 0xFFFFFFFF} }, // Ocean
            { {0xFF170B08, 0xFF22100B, 0xFF2E1610, 0xFF3D1E16, 0xFF5A2E22, 0xFFFFF3EC, 0xFFD8B4A3, 0xFFBE9784, 0xFFFF9E57, 0xFFFF5E7A, 0xFFFF5E5E, 0xFFFFC24E, 0xFF2B1206, 0xFF1C0D09}, {0xFFFCF2EC, 0xFFF7E4D8, 0xFFFFFFFF, 0xFFFAEDE4, 0xFFEED3C2, 0xFF33160C, 0xFF7A5240, 0xFF85604C, 0xFFC2410C, 0xFFBE123C, 0xFFC22E44, 0xFF8A5A08, 0xFFFFFFFF, 0xFFFFFFFF} }, // Sunset
            { {0xFF180710, 0xFF220B18, 0xFF2E1022, 0xFF3D1730, 0xFF5A2647, 0xFFFFF0F6, 0xFFD8AAC0, 0xFFBE8CA6, 0xFFFF7AB0, 0xFFC084FC, 0xFFFF5E6E, 0xFFF5C04E, 0xFF2B0A1A, 0xFF1C0813}, {0xFFFCF0F5, 0xFFF7E0EB, 0xFFFFFFFF, 0xFFFAE9F1, 0xFFEEC9DA, 0xFF330F22, 0xFF7A4A62, 0xFF856075, 0xFFBE185D, 0xFF7E22CE, 0xFFC22E44, 0xFF8A5A08, 0xFFFFFFFF, 0xFFFFFFFF} }, // Rose
            { {0xFF0A0A0B, 0xFF121214, 0xFF1A1A1D, 0xFF242428, 0xFF36363C, 0xFFF5F5F7, 0xFFB0B0B8, 0xFF96969F, 0xFFE8E8EC, 0xFFA8A8B2, 0xFFFF6B7A, 0xFFF5C04E, 0xFF111113, 0xFF0E0E10}, {0xFFF4F4F6, 0xFFE8E8EC, 0xFFFFFFFF, 0xFFEFEFF2, 0xFFD8D8DE, 0xFF141416, 0xFF55555E, 0xFF61616B, 0xFF26262B, 0xFF55555E, 0xFFC22E44, 0xFF8A5A08, 0xFFFFFFFF, 0xFFFFFFFF} }, // Mono
            { {0xFF0A0E1C, 0xFF10162A, 0xFF1A2138, 0xFF232C47, 0xFF39466B, 0xFFF2F5FF, 0xFFB2BDD8, 0xFF98A5C4, 0xFF4ADECE, 0xFF93A5FD, 0xFFFF6B7A, 0xFFF5C04E, 0xFF04201C, 0xFF0C1122}, {0xFFEEF1F9, 0xFFDFE6F4, 0xFFFFFFFF, 0xFFE9EEF8, 0xFFC6D2EA, 0xFF10182E, 0xFF4E5C7E, 0xFF5A6890, 0xFF0F766E, 0xFF4F46E5, 0xFFC22E44, 0xFF8A5A08, 0xFFFFFFFF, 0xFFFFFFFF} }, // Glass
            { {0xFF101014, 0xFF16161A, 0xFF1E1E24, 0xFF28282F, 0xFF3A3A44, 0xFFF6F6F8, 0xFFB4B4BE, 0xFF9A9AA6, 0xFFFFC24E, 0xFF5EA8FF, 0xFFFF6B7A, 0xFFFFC24E, 0xFF1A1204, 0xFF141418}, {0xFFF2F2F4, 0xFFE6E6EA, 0xFFFFFFFF, 0xFFECECF0, 0xFFD4D4DC, 0xFF16161A, 0xFF55555F, 0xFF62626C, 0xFF92400E, 0xFF1D4ED8, 0xFFC22E44, 0xFF8A5A08, 0xFFFFFFFF, 0xFFFFFFFF} }, // Solid
            { {0xFF020604, 0xFF04100A, 0xFF071A10, 0xFF0B2618, 0xFF14532D, 0xFFEFFFF5, 0xFFA9D8BC, 0xFF8FC4A6, 0xFF39FF88, 0xFF00E5FF, 0xFFFF4D6D, 0xFFFFE14D, 0xFF02150A, 0xFF031208}, {0xFFEFFBF3, 0xFFDFF5E8, 0xFFFFFFFF, 0xFFE6F8ED, 0xFFBFE8CF, 0xFF06281A, 0xFF3E6650, 0xFF4A755E, 0xFF047857, 0xFF0369A1, 0xFFC22E44, 0xFF8A5A08, 0xFFFFFFFF, 0xFFFFFFFF} }, // Neon
            { {0xFF171410, 0xFF1F1A15, 0xFF28221B, 0xFF332B22, 0xFF4A3F31, 0xFFFAF5EC, 0xFFC9BBA6, 0xFFAE9E86, 0xFFE8B34B, 0xFFC97B4A, 0xFFFF7A6B, 0xFFE8B34B, 0xFF211806, 0xFF1A1611}, {0xFFFAF6EE, 0xFFF1E9DA, 0xFFFFFDF8, 0xFFF5EEDF, 0xFFE2D5BE, 0xFF2A2118, 0xFF6B5B47, 0xFF77664F, 0xFF92400E, 0xFF9A3412, 0xFFB91C1C, 0xFF8A5A08, 0xFFFFFFFF, 0xFFFFFDF8} }, // Paper
    };
    public static int clampUiStyle(int s) {
        return Math.max(0, Math.min(UI_NAMES.length - 1, s));
    }
    public static int[] uiPalette(int style, boolean dark) {
        return UI_PALETTES[clampUiStyle(style)][dark ? 0 : 1];
    }
    /** WCAG contrast ratio between two ARGB colours. */
    public static double contrastRatio(int a, int b) {
        double la = relLuminance(a), lb = relLuminance(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }
    public static double relLuminance(int c) {
        double r = lin((c >> 16) & 0xFF), g = lin((c >> 8) & 0xFF), b = lin(c & 0xFF);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }
    private static double lin(int v) {
        double x = v / 255.0;
        return x <= 0.03928 ? x / 12.92 : Math.pow((x + 0.055) / 1.055, 2.4);
    }
    /** Readable text colour on a custom accent (black or white, best ratio). */
    public static int onAccentFor(int accent) {
        return contrastRatio(0xFF000000, accent) >= contrastRatio(0xFFFFFFFF, accent)
                ? 0xFF000000 : 0xFFFFFFFF;
    }
    // Accent swatches (name, colour) + custom via HSV sliders in the app.
    public static final String[] ACCENT_NAMES = {"Style default", "Mint", "Blue",
            "Violet", "Pink", "Orange", "Amber", "Teal", "Red", "White"};
    public static final int[] ACCENT_SWATCHES = {0, 0xFF2EE6A8, 0xFF5EA8FF,
            0xFFA78BFA, 0xFFFF7AB0, 0xFFFF9E57, 0xFFFFC24E, 0xFF2DD4BF,
            0xFFFF6B7A, 0xFFE8E8EC};
    public static int hsvToArgb(float h, float s, float v) {
        float c = v * s, x = c * (1 - Math.abs((h / 60f) % 2 - 1)), m = v - c;
        float r, g, b;
        if (h < 60) { r = c; g = x; b = 0; }
        else if (h < 120) { r = x; g = c; b = 0; }
        else if (h < 180) { r = 0; g = c; b = x; }
        else if (h < 240) { r = 0; g = x; b = c; }
        else if (h < 300) { r = x; g = 0; b = c; }
        else { r = c; g = 0; b = x; }
        return 0xFF000000 | (Math.round((r + m) * 255) << 16)
                | (Math.round((g + m) * 255) << 8) | Math.round((b + m) * 255);
    }

    /** Blend two ARGB colours; t clamped. Effects (colour) never overshoot. */
    public static int blendArgb(int a, int b, float t) {
        t = Math.max(0f, Math.min(1f, t));
        int r = (int) (((a >> 16) & 0xFF) + (((b >> 16) & 0xFF) - ((a >> 16) & 0xFF)) * t);
        int g = (int) (((a >> 8) & 0xFF) + (((b >> 8) & 0xFF) - ((a >> 8) & 0xFF)) * t);
        int bl = (int) ((a & 0xFF) + ((b & 0xFF) - (a & 0xFF)) * t);
        int al = (int) (((a >>> 24) & 0xFF) + (((b >>> 24) & 0xFF) - ((a >>> 24) & 0xFF)) * t);
        return (al << 24) | (r << 16) | (g << 8) | bl;
    }

    // Per-device identity: each install gets its own ID so every phone
    // creates/names its OWN free config (configs/keys are never shared).
    private static final String DEVICE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    public static String formatDeviceId(int seed) {
        StringBuilder sb = new StringBuilder("Aegis-");
        long x = seed & 0xFFFFFFFFL;
        for (int i = 0; i < 6; i++) {
            sb.append(DEVICE_ALPHABET.charAt(Math.floorMod(x, DEVICE_ALPHABET.length())));
            x /= DEVICE_ALPHABET.length();
        }
        return sb.toString();
    }
    public static boolean validDeviceId(String s) {
        // New installs: Aegis-XXXX. Legacy ShahriarVPN-XXXX IDs are kept
        // as-is so an existing phone's config name never changes.
        if (s == null) return false;
        int start;
        if (s.startsWith("Aegis-") && (s.length() == 10 || s.length() == 12)) start = 6;
        else if (s.startsWith("ShahriarVPN-") && s.length() == 16) start = 12;
        else return false;
        for (int i = start; i < s.length(); i++)
            if (DEVICE_ALPHABET.indexOf(s.charAt(i)) < 0) return false;
        return true;
    }

    /** Imported profile name: generic names become "<DeviceID> · Country
     *  · SERVER" so each phone's profiles are visibly its own. A filename
     *  already carrying this phone's ID, or a meaningful custom name, is
     *  respected (ID still prefixed when missing from a generic name). */
    public static String profileNameFor(String deviceId, Detected det, String filename) {
        String base = det == null ? "My VPN" : det.suggestedName;
        String file = filename == null ? "" : filename.replaceAll("(?i)\\.conf$", "").trim();
        String low = file.toLowerCase(java.util.Locale.ROOT);
        boolean generic = file.isEmpty() || low.matches(
                ".*(wireguard|proton|config|my[-_ ]?vpn|server|wg[-_0-9]*|vpn).*")
                || (det != null && !det.serverLabel.isEmpty()
                    && low.replace('-', ' ').contains(det.serverLabel.toLowerCase(java.util.Locale.ROOT).replace('-', ' ').replace("#", "")))
                || low.matches("[a-z]{2}[-_ ]?(free)?[-_ #]?\\d+");
        if (!generic && file.length() >= 3) return file;
        if (deviceId == null || deviceId.isEmpty()) return base;
        return base.startsWith(deviceId) ? base : deviceId + " · " + base;
    }

    // SSIDs are case-sensitive (802.11) and distinct networks can differ
    // only by case, so matching stays EXACT after unquoting — deliberately
    // not case-insensitive (audit item 24: documented, no behaviour change).
    public static boolean isTrustedSsid(String ssid, java.util.Collection<String> trusted) {
        if (ssid == null || trusted == null) return false;
        String s = ssid.replace("\"", "").trim();
        for (String t : trusted) if (t != null && t.trim().equals(s)) return true;
        return false;
    }

    // ---- Config guide checklist (v1.6.1) ----
    public static final int GUIDE_STEP_COUNT = 13;
    /** Toggle one checklist step in the persisted done-mask. Out-of-range
     *  steps leave the mask untouched; bits above the count are cleared. */
    public static int guideToggle(int mask, int step) {
        int clean = mask & ((1 << GUIDE_STEP_COUNT) - 1);
        if (step < 0 || step >= GUIDE_STEP_COUNT) return clean;
        return clean ^ (1 << step);
    }
    public static boolean guideDone(int mask, int step) {
        return step >= 0 && step < GUIDE_STEP_COUNT && (mask & (1 << step)) != 0;
    }
    public static int guideDoneCount(int mask) {
        return Integer.bitCount(mask & ((1 << GUIDE_STEP_COUNT) - 1));
    }
    /** m:ss clock for the in-app video player; negatives clamp to 0:00. */
    public static String formatClock(long ms) {
        long total = Math.max(0L, ms) / 1000L;
        long m = total / 60L, sec = total % 60L;
        return m + ":" + (sec < 10 ? "0" : "") + sec;
    }

    // ---- Professional completeness (v1.7.0) ----
    /** Ping quality label; -1/unknown is honest, never faked as fast. */
    public static String pingLabel(long ms) {
        if (ms < 0) return "unknown";
        if (ms < 60) return "excellent";
        if (ms < 120) return "good";
        if (ms < 220) return "fair";
        return "slow";
    }
    /** 0..1 ping bar fill (lower ping = fuller). Unknown = 0. */
    public static float pingBar(long ms) {
        if (ms < 0) return 0f;
        return Math.max(0.06f, Math.min(1f, 1f - ms / 400f));
    }
    /** Mask endpoint host for details/diagnostics: keep first label + port. */
    public static String maskEndpoint(String ep) {
        if (ep == null || ep.trim().isEmpty()) return "—";
        String e = ep.trim();
        int colon = e.lastIndexOf(':');
        String host = colon > 0 ? e.substring(0, colon) : e;
        String port = colon > 0 ? e.substring(colon) : "";
        if (host.startsWith("[")) return "[IPv6]" + port;
        String[] parts = host.split("\\.");
        if (parts.length >= 3) return parts[0] + ".•••." + parts[parts.length - 1] + port;
        if (parts.length == 2) return parts[0] + ".•••" + port;
        return host.length() <= 3 ? host + port : host.substring(0, 3) + "•••" + port;
    }
    /** Recent-servers list: newest first, de-duplicated, capped. */
    public static java.util.List<String> recentUpdated(
            java.util.List<String> old, String id, int cap) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (id != null && !id.isEmpty()) out.add(id);
        if (old != null) for (String x : old)
            if (x != null && !x.isEmpty() && !out.contains(x)) out.add(x);
        while (out.size() > Math.max(1, cap)) out.remove(out.size() - 1);
        return out;
    }

    // ---- v1.9.2 central style engine + update system (pure, tested) ----
    public static final int DEFAULT_ANIM_STYLE = ANIM_SMOOTH;
    public static final int DEFAULT_UI_STYLE = 0; // Aegis
    /** Effects (colour/alpha/toggle) curve: style flavour, never overshoots
     *  past 0..1 — spatial overshoot on alpha/colour looks broken. */
    public static float effectsCurve(int style, float t) {
        return Math.max(0f, Math.min(1f, animCurve(style, t)));
    }
    /** Full entrance transform at progress t: {alpha, txDp, tyDp, scale, rotX}.
     *  Single source of truth — preview and every screen use this. */
    public static float[] animTransformAt(int style, float t, int dir) {
        float[] f = animFrom(style);
        float k = 1f - animCurve(style, t); // remaining fraction
        int d = dir == 0 ? 1 : dir;
        return new float[]{
            Math.max(0f, Math.min(1f, 1f - (1f - f[0]) * k)),
            f[1] * d * k, f[2] * k,
            1f - (1f - f[3]) * k, f[4] * k};
    }
    /** Custom overshoot: scale how far the curve passes its target.
     *  100 = style as designed, 0 = no overshoot, 200 = double. */
    public static float customCurve(int style, float t, int overshootPct) {
        float c = animCurve(style, t);
        float f = Math.max(0, Math.min(200, overshootPct)) / 100f;
        if (c > 1f) return 1f + (c - 1f) * f;
        if (c < 0f) return c * f;
        return c;
    }
    /** Custom direction: 0 auto, 1 from left, 2 from right,
     *  3 from bottom, 4 from top. */
    public static float[] customTransformAt(int style, float t, int dir,
            int overshootPct, int direction) {
        float[] f = animFrom(style);
        float k = 1f - customCurve(style, t, overshootPct);
        float mag = Math.max(Math.abs(f[1]), Math.abs(f[2]));
        if (mag == 0f) mag = 36f;
        float tx = f[1] * (dir == 0 ? 1 : dir), ty = f[2];
        switch (Math.max(0, Math.min(4, direction))) {
            case 1: tx = -mag; ty = 0; break;
            case 2: tx = mag; ty = 0; break;
            case 3: tx = 0; ty = mag; break;
            case 4: tx = 0; ty = -mag; break;
            default: break;
        }
        return new float[]{Math.max(0f, Math.min(1f, 1f - (1f - f[0]) * k)),
                tx * k, ty * k, 1f - (1f - f[3]) * k, f[4] * k};
    }
    public static int clampCustom(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
    public static final int UPDATE_NONE = 0, UPDATE_SHOW_BOX = 1,
            UPDATE_NOTIFY = 2, UPDATE_SKIPPED = 3;
    /** Decide what an update check does. Manual check always shows the box
     *  for a newer version (even if skipped); auto launch shows the box
     *  unless that version was skipped; background notifies at most once
     *  per version per day and never for a skipped version. */
    public static int updateDecision(String current, String latestTag,
            String skippedTag, String lastNotifiedTag, long lastNotifiedMs,
            long nowMs, boolean manual, boolean background) {
        if (latestTag == null || latestTag.trim().isEmpty()) return UPDATE_NONE;
        if (compareVersions(latestTag, current) <= 0) return UPDATE_NONE;
        boolean skipped = latestTag.equals(skippedTag);
        if (background) {
            if (skipped) return UPDATE_SKIPPED;
            if (latestTag.equals(lastNotifiedTag)
                    && nowMs - lastNotifiedMs < 24L * 3600_000L)
                return UPDATE_NONE;
            return UPDATE_NOTIFY;
        }
        if (skipped && !manual) return UPDATE_SKIPPED;
        return UPDATE_SHOW_BOX;
    }
    /** Pick the APK asset from a GitHub release: prefer AegisVPN-*.apk,
     *  else any .apk; -1 when none. */
    public static int pickApkAsset(String[] names) {
        if (names == null) return -1;
        int any = -1;
        for (int i = 0; i < names.length; i++) {
            String n = names[i] == null ? "" : names[i].toLowerCase(Locale.ROOT);
            if (!isApkFileName(names[i])) continue;
            if (n.startsWith("aegisvpn")) return i;
            if (any < 0) any = i;
        }
        return any;
    }
    public static String formatUpdateBytes(long b) {
        if (b <= 0) return "unknown size";
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format(Locale.US, "%.0f KB", b / 1024.0);
        return String.format(Locale.US, "%.1f MB", b / 1048576.0);
    }
    /** Update-network size caps. The GitHub release JSON is a few KB
     *  and the APK is ~17 MB; anything past these bounds is hostile or
     *  corrupt and must fail closed instead of filling disk/memory. */
    public static final int MAX_UPDATE_JSON_BYTES = 1024 * 1024;
    public static final long MAX_UPDATE_APK_BYTES = 128L * 1024 * 1024;
    /** Declared update APK size is usable only inside the cap;
     *  0/unknown/oversize never starts a download. */
    public static boolean updateApkSizeOk(long sizeBytes) {
        return sizeBytes > 0 && sizeBytes <= MAX_UPDATE_APK_BYTES;
    }
    /** Read a stream as UTF-8, refusing more than maxBytes. Throws
     *  IOException the moment the cap is exceeded (never buffers an
     *  unbounded body first). timeoutMs <= 0 means no overall deadline;
     *  otherwise a slow-drip body that outlives it also throws. */
    public static String readBoundedUtf8(java.io.InputStream in, int maxBytes)
            throws java.io.IOException {
        return readBoundedUtf8(in, maxBytes, 0);
    }
    public static String readBoundedUtf8(java.io.InputStream in, int maxBytes,
                                         long timeoutMs)
            throws java.io.IOException {
        if (in == null) throw new java.io.IOException("no stream");
        if (maxBytes <= 0) throw new IllegalArgumentException("bad cap");
        long deadline = timeoutMs > 0
                ? System.currentTimeMillis() + timeoutMs : Long.MAX_VALUE;
        java.io.ByteArrayOutputStream out =
                new java.io.ByteArrayOutputStream(Math.min(maxBytes, 8192));
        byte[] buf = new byte[8192];
        int total = 0, n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > maxBytes)
                throw new java.io.IOException("body exceeds " + maxBytes + " bytes");
            if (System.currentTimeMillis() > deadline)
                throw new java.io.IOException("body read timed out");
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(),
                java.nio.charset.StandardCharsets.UTF_8);
    }
    /** Strict SHA-256 hex: exactly 64 hex chars, nothing around them.
     *  A 64-char substring of a longer token is NOT a hash. */
    public static boolean isSha256Hex(String s) {
        if (s == null || s.length() != 64) return false;
        for (int i = 0; i < 64; i++) {
            char c = s.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F');
            if (!hex) return false;
        }
        return true;
    }
    /** Strict hash equality: both sides must be exact 64-hex strings
     *  (case-insensitive); substring/prefix matches never pass. */
    public static boolean sha256Matches(String expected, String actual) {
        if (!isSha256Hex(expected) || !isSha256Hex(actual)) return false;
        int diff = 0;
        for (int i = 0; i < 64; i++)
            diff |= Character.toLowerCase(expected.charAt(i))
                    ^ Character.toLowerCase(actual.charAt(i));
        return diff == 0;
    }
    /** APK filename, case-insensitive extension ("AegisVPN.APK" is an
     *  APK too), bare name only — no path separators, non-empty stem. */
    public static boolean isApkFileName(String name) {
        if (name == null) return false;
        String n = name.trim();
        if (n.length() <= 4 || n.contains("/") || n.contains("\\"))
            return false;
        return n.toLowerCase(Locale.ROOT).endsWith(".apk");
    }
    /** Update URLs: HTTPS on GitHub only, no userinfo. The download
     *  URL comes from the GitHub API; anything else is not followed. */
    public static boolean isAllowedUpdateUrl(String url) {
        if (url == null) return false;
        try {
            java.net.URI u = new java.net.URI(url.trim());
            if (!"https".equalsIgnoreCase(u.getScheme())
                    || u.getUserInfo() != null) return false;
            String host = u.getHost();
            if (host == null) return false;
            host = host.toLowerCase(Locale.ROOT);
            return host.equals("github.com") || host.equals("api.github.com")
                    || host.endsWith(".githubusercontent.com");
        } catch (Exception e) {
            return false;
        }
    }
    /** SHA-256 for ONE named APK asset, or "" when the release notes do
     *  not carry a hash labelled for that exact filename. Accepted forms
     *  (same line): "SHA-256 (AegisVPN-v1.9.7.apk): <hash>",
     *  "AegisVPN-v1.9.7.apk SHA-256: <hash>", "<hash>  AegisVPN-v1.9.7.apk"
     *  (sha256sum output). Strict (Round2): the filename must stand
     *  alone (not a substring of a longer name like
     *  "XAegisVPN-v1.9.7.apk.bak"), the hash must be an exact 64-hex
     *  token (not a substring of a longer hex run), and a line naming
     *  two different hashes is ambiguous and rejected. A bare/
     *  unlabelled hash, or one tied to a different file, is NOT
     *  accepted: the update download fails closed without a tied hash
     *  (see UpdateChecker.download). */
    public static String extractSha256(String body, String apkName) {
        if (body == null || apkName == null || apkName.trim().isEmpty())
            return "";
        String file = apkName.trim();
        java.util.regex.Pattern hashPat = java.util.regex.Pattern.compile(
                "(?<![0-9a-fA-F])[0-9a-fA-F]{64}(?![0-9a-fA-F])");
        for (String line : body.split("\\r?\\n")) {
            if (line.length() > 8192 || !line.contains(file)) continue;
            if (!filenameStandsAlone(line, file)) continue;
            String lower = line.toLowerCase(Locale.ROOT);
            boolean labelled = lower.contains("sha-256")
                    || lower.contains("sha256");
            java.util.regex.Matcher m = hashPat.matcher(line);
            String found = null;
            boolean ambiguous = false, sumForm = false;
            while (m.find()) {
                String h = m.group().toLowerCase(Locale.ROOT);
                if (found == null) found = h;
                else if (!found.equals(h)) ambiguous = true;
                // sha256sum form: "<hash> [*]<file>" — filename right
                // after the hash is itself the tie, no label needed.
                String after = line.substring(m.end()).trim();
                if (after.equals(file) || after.equals("*" + file))
                    sumForm = true;
            }
            if (found == null || ambiguous) continue;
            if (labelled || sumForm) return found;
        }
        return "";
    }
    /** True when file occurs in line bounded by non-filename chars
     *  (space, quote, paren, '*'...), never glued inside a longer
     *  filename on either side. */
    private static boolean filenameStandsAlone(String line, String file) {
        for (int i = line.indexOf(file); i >= 0;
             i = line.indexOf(file, i + 1)) {
            boolean beforeOk = i == 0 || !isFilenameChar(line.charAt(i - 1));
            int end = i + file.length();
            boolean afterOk = end == line.length()
                    || !isFilenameChar(line.charAt(end));
            if (beforeOk && afterOk) return true;
        }
        return false;
    }
    private static boolean isFilenameChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9') || c == '.' || c == '_'
                || c == '-' || c == '+';
    }
    /** Next daily background-check due time (wall ms). Preserves an
     *  already-scheduled future due time so re-scheduling on every
     *  launch/boot never pushes the check a day away; a missed due
     *  time fires soon (1 min) instead of a day later; no/clock-skewed
     *  stored value starts in 15 min. */
    public static long nextUpdateAlarmDueMs(long storedDueMs, long nowMs) {
        long day = 24L * 3600_000L;
        if (storedDueMs > nowMs && storedDueMs - nowMs <= day + 15 * 60_000L)
            return storedDueMs;
        if (storedDueMs > 0 && storedDueMs <= nowMs) return nowMs + 60_000L;
        return nowMs + 15 * 60_000L;
    }
    public static final int LAUNCH_UPDATE_NONE = 0,
            LAUNCH_UPDATE_SHOW_CACHE = 1, LAUNCH_UPDATE_FETCH = 2;
    /** Launch update evaluation. The 6 h throttle is by when the big
     *  box was last SHOWN for that version, not by when a check last
     *  fetched: a background/manual fetch must not suppress the launch
     *  box, so a cached newer release is evaluated (and shown) on
     *  launch with no network. Fetch only when a check is due and no
     *  cached box is waiting; after a fetch failure the caller falls
     *  back to the cache decision. Notification taps always fetch. */
    public static int launchUpdateAction(String current, String cachedTag,
            String skippedTag, String boxShownTag, long boxShownMs,
            long lastCheckMs, long nowMs, boolean fromNotification) {
        if (fromNotification) return LAUNCH_UPDATE_FETCH;
        boolean cacheNewer = cachedTag != null && !cachedTag.trim().isEmpty()
                && compareVersions(cachedTag, current) > 0
                && !cachedTag.equals(skippedTag);
        boolean boxRecent = cacheNewer
                && boxRecentlyShown(cachedTag, boxShownTag, boxShownMs, nowMs);
        if (cacheNewer && !boxRecent) return LAUNCH_UPDATE_SHOW_CACHE;
        if (updateCheckDue(lastCheckMs, nowMs)) return LAUNCH_UPDATE_FETCH;
        return LAUNCH_UPDATE_NONE;
    }
    /** Big box already shown for this tag within the 6 h throttle. */
    public static boolean boxRecentlyShown(String tag, String boxShownTag,
            long boxShownMs, long nowMs) {
        return tag != null && tag.equals(boxShownTag) && boxShownMs > 0
                && nowMs - boxShownMs < 6L * 3600_000L;
    }
    public static final int PART_FRESH = 0, PART_RESUME = 1,
            PART_VERIFY_COMPLETE = 2;
    /** What to do with a .part file. Identity (tag/url/etag/size) must
     *  match the release being downloaded or the part is discarded —
     *  never splice bytes from a different/re-published asset. A
     *  complete part is verified and renamed, not thrown away. */
    public static int partAction(long partBytes, long totalBytes,
                                 boolean identityMatches) {
        if (partBytes <= 0 || !identityMatches) return PART_FRESH;
        if (totalBytes > 0 && partBytes == totalBytes)
            return PART_VERIFY_COMPLETE;
        if (totalBytes > 0 && partBytes > totalBytes) return PART_FRESH;
        return PART_RESUME;
    }
    public static boolean partIdentityMatches(String storedTag,
            String storedUrl, String storedEtag, long storedSize,
            String tag, String url, String etag, long size) {
        if (storedTag == null || storedUrl == null) return false;
        if (!storedTag.equals(tag == null ? "" : tag)) return false;
        if (!storedUrl.equals(url == null ? "" : url)) return false;
        if (storedSize != size) return false;
        // ETag only binds when both sides know one (first response may
        // not have carried one yet).
        String a = storedEtag == null ? "" : storedEtag;
        String b = etag == null ? "" : etag;
        return a.isEmpty() || b.isEmpty() || a.equals(b);
    }
    /** Validate a 206 Content-Range ("bytes start-end/total") against
     *  the requested resume offset and known total (0 = unknown). */
    public static boolean contentRangeOk(String header, long offset,
                                         long totalBytes) {
        if (header == null) return false;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "(?i)bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)")
                .matcher(header.trim());
        if (!m.matches()) return false;
        try {
            long start = Long.parseLong(m.group(1));
            long end = Long.parseLong(m.group(2));
            if (start != offset || end < start) return false;
            if (!"*".equals(m.group(3))) {
                long total = Long.parseLong(m.group(3));
                if (end >= total) return false;
                if (totalBytes > 0 && total != totalBytes) return false;
            }
            return true;
        } catch (NumberFormatException e) { return false; }
    }
    /** Restore the pre-update tab ONLY when the running version is the
     *  pending update's target and genuinely newer than the version
     *  that saved it (install actually happened), and it is not stale.
     *  A cancelled install must not hijack a later cold launch. */
    public static boolean shouldRestoreTab(String pendingFrom,
            String pendingTo, String current, long pendingMs, long nowMs) {
        if (pendingFrom == null || pendingTo == null || current == null)
            return false;
        if (pendingMs <= 0 || nowMs - pendingMs > 7L * 24 * 3600_000L)
            return false;
        return compareVersions(pendingTo, current) == 0
                && compareVersions(pendingFrom, current) < 0;
    }
    /** Per-install intent token match (guards exported-activity extras
     *  like connect/show_update against other apps). Empty never matches. */
    public static boolean tokenMatches(String stored, String provided) {
        if (stored == null || provided == null
                || stored.isEmpty() || provided.isEmpty()) return false;
        int diff = stored.length() ^ provided.length();
        for (int i = 0; i < Math.min(stored.length(), provided.length()); i++)
            diff |= stored.charAt(i) ^ provided.charAt(i);
        return diff == 0;
    }
    /** Shortcut XML extras arrive as the String "true", dynamic-shortcut
     *  and notification extras as Boolean — accept both shapes. */
    public static boolean intentExtraTrue(Object value) {
        return Boolean.TRUE.equals(value)
                || (value instanceof String
                    && "true".equalsIgnoreCase(((String) value).trim()));
    }
    /** Notifications blocked: runtime permission denied (API 33+) or
     *  notifications switched off for the app in system settings. */
    public static boolean notificationsBlocked(int sdkInt,
            boolean permissionGranted, boolean notificationsEnabled) {
        if (sdkInt >= 33 && !permissionGranted) return true;
        return sdkInt >= 24 && !notificationsEnabled;
    }
    /** Auto launch check throttle: at most every 6 hours. */
    public static boolean updateCheckDue(long lastCheckMs, long nowMs) {
        return lastCheckMs <= 0 || nowMs - lastCheckMs >= 6L * 3600_000L;
    }
    /** Sanitise a log line: strip IPv4, IPv6, hostnames and key-like
     *  long tokens. Profile/server hostnames never reach the log file. */
    public static String redactLog(String s) {
        if (s == null) return "";
        String out = s;
        // IPv6: bracketed, compressed (::), and full forms. Require a hex
        // letter or :: so plain times (12:34:56) survive.
        out = out.replaceAll("\\[[0-9a-fA-F:]+\\]", "[ip]");
        out = out.replaceAll(
                "(?i)\\b[0-9a-f]{0,4}(?::[0-9a-f]{0,4})*::[0-9a-f]{0,4}(?::[0-9a-f]{0,4})*\\b",
                "[ip]");
        out = out.replaceAll(
                "(?i)(?=\\b[0-9a-f:]*[a-f][0-9a-f:]*\\b)\\b(?:[0-9a-f]{1,4}:){2,7}[0-9a-f]{1,4}\\b",
                "[ip]");
        out = out.replaceAll("::1\\b|::\\b", "[ip]");
        out = out.replaceAll("\\b\\d{1,3}(\\.\\d{1,3}){3}\\b", "[ip]");
        // Hostnames: label(.label)+ with a letter TLD (versions like
        // 1.9.6 and decimals survive; sg-free-01.protonvpn.net does not).
        out = out.replaceAll(
                "(?i)\\b[a-z0-9][a-z0-9-]*(\\.[a-z0-9][a-z0-9-]*)*\\.[a-z]{2,}\\b",
                "[host]");
        out = out.replaceAll("[A-Za-z0-9+/=_-]{32,}", "[redacted]");
        return out;
    }
    // ---- v1.9.3 diagram-first organisation (app-diagram.md) ----
    /** Bottom navigation, serial. */
    public static final String[] NAV_TABS = {"Home", "Servers", "Tools", "Settings"};
    /** Settings groups, serial top-to-bottom. Every setting lives in
     *  exactly one group; MainActivity renders headers from this array. */
    public static final String[] SETTINGS_GROUPS = {
        "CONNECTION", "PROTECTION", "AUTOMATION", "APPEARANCE & MOTION",
        "GUIDE & HELP", "ACCOUNT & DEVICE", "UPDATES", "ABOUT"};
    /** Tools sections, serial: proof first, then measure, then records. */
    /** Dedicated sub-screens under Settings 4.4, serial. */
    /** Realistic preview cards (never One/Two/Three placeholders). */
    public static final String[] PREVIEW_CARDS = {
            "Connected · Singapore · SG-FREE#1",
            "Ping 42 ms · Download 128 MB",
            "Kill Switch on · Protected"};
    public static final String[] APPEARANCE_SCREENS = {"Animation", "Appearance"};
    public static final String[] TOOLS_SECTIONS = {
        "KILL SWITCH PROOF", "LEAK & SPEED", "DATA USAGE", "CONNECTION LOG"};
    // ---- v1.9.4 IP check in every state ----
    /** Label for an IP result by VPN state. Direct IP while off/paused
     *  is expected, never a "leak". */
    public static String ipStateLabel(UiState s, boolean hasIp) {
        if (!hasIp) return s == UiState.WARNING
                ? "Kill Switch warning — VPN is down and traffic is NOT "
                  + "blocked, so this check cannot prove protection. "
                  + "Reconnect, or Disconnect — restore internet."
                : s == UiState.BLOCKED
                ? "Blocked — Kill Switch is stopping all internet, so no IP "
                  + "can be seen. That is the protection working. Tap "
                  + "Reconnect, or Disconnect — restore internet, then retry."
                : "Could not reach the IP service. Check your internet, "
                  + "then tap Check my IP to retry.";
        switch (s) {
            case CONNECTED: return "VPN connected — this is the VPN server IP, not yours.";
            case RECONNECTING: return "VPN reconnecting — treat this IP as unprotected until Connected.";
            case PAUSED: return "VPN paused — this is your real/direct IP.";
            case WARNING: return "Kill Switch warning — VPN down and NOT blocked; treat this IP as unprotected and reconnect now.";
            case BLOCKED: return "VPN blocked — internet should not work; if an IP shows, reconnect or disconnect-restore now.";
            default: return "VPN off — this is your real/direct IP.";
        }
    }
    /** Minimal JSON field reader with full string-escape handling
     *  (\\", \\, \\/, \\n, \\t, \\uXXXX) and numeric/boolean values.
     *  The old version stopped at the first quote, mangling org names. */
    public static String jsonField(String json, String key) {
        if (json == null || key == null) return "";
        String pat = "\"" + key + "\"";
        int from = 0;
        while (true) {
            int i = json.indexOf(pat, from);
            if (i < 0) return "";
            int colon = i + pat.length();
            while (colon < json.length()
                    && Character.isWhitespace(json.charAt(colon))) colon++;
            if (colon >= json.length() || json.charAt(colon) != ':') {
                from = i + pat.length(); continue;
            }
            int v = colon + 1;
            while (v < json.length() && Character.isWhitespace(json.charAt(v))) v++;
            if (v >= json.length()) return "";
            if (json.charAt(v) != '"') {
                int end = v;
                while (end < json.length()
                        && ",}] \t\r\n".indexOf(json.charAt(end)) < 0) end++;
                String tok = json.substring(v, end);
                return "null".equals(tok) ? "" : tok;
            }
            StringBuilder sb = new StringBuilder();
            for (int j = v + 1; j < json.length(); j++) {
                char c = json.charAt(j);
                if (c == '"') return sb.toString();
                if (c == '\\' && j + 1 < json.length()) {
                    char e = json.charAt(++j);
                    switch (e) {
                        case 'n': sb.append('\n'); break;
                        case 't': sb.append('\t'); break;
                        case 'r': sb.append('\r'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'u':
                            if (j + 4 < json.length()) {
                                try {
                                    sb.append((char) Integer.parseInt(
                                            json.substring(j + 1, j + 5), 16));
                                    j += 4;
                                } catch (Exception ex) { sb.append('u'); }
                            } else sb.append('u');
                            break;
                        default: sb.append(e); break; // \" \\ \/
                    }
                } else sb.append(c);
            }
            return sb.toString(); // unterminated: return what we have
        }
    }
    /** Parse one IP endpoint response. Returns {ip,country,city,org}. */
    public static String[] parseIpInfo(String source, String json) {
        String ip = "", country = "", city = "", org = "";
        if ("ipapi".equals(source)) {
            ip = jsonField(json, "ip"); country = jsonField(json, "country_name");
            city = jsonField(json, "city"); org = jsonField(json, "org");
        } else if ("ip-api".equals(source)) {
            ip = jsonField(json, "query"); country = jsonField(json, "country");
            city = jsonField(json, "city"); org = jsonField(json, "isp");
            if (org.isEmpty()) org = jsonField(json, "org");
        } else if ("ipwho".equals(source)) {
            ip = jsonField(json, "ip"); country = jsonField(json, "country");
            city = jsonField(json, "city"); org = jsonField(json, "isp");
        } else if ("ifconfig".equals(source)) {
            ip = jsonField(json, "ip"); country = jsonField(json, "country");
            city = jsonField(json, "city"); org = jsonField(json, "asn_org");
        } else if ("ipify".equals(source)) {
            ip = jsonField(json, "ip");
        }
        if (!validIpAddress(ip)) ip = ""; // garbage IP = failed source, try next
        return new String[]{ip, country, city, org};
    }
    // ---- v1.9.5 seamless update + migration (pure, tested) ----
    public static final int PREFS_SCHEMA = 2;
    /** Resume offset for a partial update download; 0 = start fresh.
     *  A part file at/over the full size is not resumable. */
    public static long resumeOffset(long partBytes, long totalBytes) {
        if (partBytes <= 0 || totalBytes <= 0 || partBytes >= totalBytes) return 0;
        return partBytes;
    }
    /** Show What's New once after an update: only when a previous
     *  version was seen (or the user was already onboarded before this
     *  feature existed) and it is older than the running version. */
    public static boolean showWhatsNew(String lastSeen, String current,
                                       boolean onboarded) {
        if (current == null || current.isEmpty()) return false;
        if (lastSeen == null || lastSeen.isEmpty()) return onboarded;
        return compareVersions(lastSeen, current) < 0;
    }
    /** Migrate a prefs map old->new: every existing key/value is kept
     *  exactly (profiles/settings/Device ID/guide ticks/usage live in
     *  these keys and files); only missing defaults + schema are added. */
    public static java.util.Map<String, Object> migratePrefs(
            java.util.Map<String, ?> old) {
        java.util.Map<String, Object> out = new java.util.HashMap<>();
        if (old != null) out.putAll(old);
        out.putIfAbsent("update_notifications", Boolean.TRUE);
        out.putIfAbsent("killswitch", Boolean.TRUE);
        out.put("prefs_schema", PREFS_SCHEMA);
        return out;
    }
    /** Sanitise every appearance index: any stored/corrupt value maps
     *  to a valid style, so a picker can never crash or exit the app.
     *  Returns {anim, ui, corner, font, density, speed, press, drift,
     *  haptic, glass}. */
    public static int[] sanitizeAppearance(int anim, int ui, int corner,
            int font, int density, int speed, int press, int drift,
            int haptic, int glass) {
        return new int[]{clampAnimStyle(anim), clampUiStyle(ui),
                Math.max(0, Math.min(3, corner)), Math.max(0, Math.min(3, font)),
                Math.max(0, Math.min(1, density)), Math.max(0, Math.min(2, speed)),
                Math.max(0, Math.min(3, press)), Math.max(0, Math.min(2, drift)),
                Math.max(0, Math.min(2, haptic)),
                glass < 0 ? -1 : Math.max(60, Math.min(255, glass))};
    }
    public static final String CHANGELOG =
            "v1.9.8 — Ads inside other apps now blocked by default: "
            + "new Block ads & trackers switch (ON from the start) forces "
            + "AdGuard ad-blocking DNS through the tunnel over profile, "
            + "preset and custom DNS, so in-app ad domains stop resolving. "
            + "Settings warns when Android Private DNS is set to a named "
            + "provider, which bypasses tunnel DNS. Honest limit: ads "
            + "served from the same domain as the content itself (e.g. "
            + "YouTube/Facebook) and apps using their own encrypted DNS "
            + "can still show ads — no VPN can remove those.\n\n"
            + "v1.9.7 — Update and misc hardening: update downloads are "
            + "size-capped, time-bounded, HTTPS/GitHub-only and can "
            + "never race each other or splice a wrong file; the "
            + "SHA-256 must match exactly; a downloaded update is "
            + "remembered across app restarts so the installer still "
            + "opens without downloading again (including .APK "
            + "names). Strong haptics fixed, dark-mode/font-size "
            + "changes no longer kick you out of the app, guide "
            + "video pauses for calls and only keeps the screen on "
            + "while playing.\n\n"
            + "v1.9.6 — Dedicated Animation screen (all 12 styles, live "
            + "preview, speed, stagger, drift, press, haptics, reset, "
            + "custom duration/overshoot/stagger-delay/direction) and "
            + "Appearance screen (theme, UI style, accent, custom "
            + "background/surface/text colours, corner, glass, font, "
            + "density), save your own preset, under Settings. "
            + "Fixed changing animation/colour kicking you out "
            + "of the app: appearance now applies in place on the same "
            + "screen (same tab, same scroll), no restart, no splash, "
            + "no lock prompt. Every animation/UI style, accent, corner, "
            + "glass, font and density change is crash-guarded with a "
            + "safe Smooth + Aegis fallback instead of exiting.\n\n"
            + "v1.9.5 — Seamless updates: download resumes where it stopped "
            + "if interrupted, one-tap install, then the app reopens by "
            + "itself on the same tab with a What's New box. Name/logo "
            + "changes apply to launcher, widget, tile and notifications "
            + "after update. Profiles, settings, Device ID, guide "
            + "progress and usage are migrated and kept — nothing to "
            + "set up again. Includes v1.9.4 IP check in every state.\n\n"
            + "v1.9.4 — IP check now works in every state: VPN off or "
            + "paused shows your real/direct IP labelled as such, "
            + "connected shows the VPN IP, blocked explains the Kill "
            + "Switch is stopping internet with retry. Five IP services "
            + "with fallback, so one failing no longer blanks the result.\n\n"
            + "v1.9.3 — New premium visual layer: layered aurora background (no "
            + "cheap dotted map), cohesive cyan-mint brand, gradient "
            + "surfaces, refined hero/nav/icons/typography, big premium "
            + "update box. Diagram-first reorganisation: everything was scattered, "
            + "now one serial map (Home / Servers / Tools / Settings). "
            + "Settings in 8 serial groups — Connection, Protection, "
            + "Automation, Appearance & Motion, Guide & Help, Account & "
            + "Device, Updates, About. Guide/videos, Device ID, Theme, "
            + "Custom DNS and updates each live in exactly one place; "
            + "duplicates removed.\n\n"
            + "v1.9.2 — Animation/UI styles fixed system-wide (one central "
            + "motion+theme engine, Smooth + Aegis pinned defaults, "
            + "preview = actual, Cancel really cancels, style changes "
            + "keep your tab). Update system: big update box on launch, "
            + "in-app download + install, daily background check with "
            + "notification — every installed phone gets told.\n\n"
            +
            "v1.9.1 — Fixed Config Guide overlapping the Servers screen: "
            + "sub-screens now fully replace the tab screen (opaque, no "
            + "bleed-through in any animation style), background paint "
            + "alpha leak fixed, transitions cancel cleanly.\n\n"
            + "v1.9.0 — UI design styles: 12 distinct looks (Aegis, Midnight, "
            + "Emerald, Violet, Ocean, Sunset, Rose, Mono, Glass, Solid, "
            + "Neon, Paper) with live preview, accent colour picker + custom "
            + "HSV, corner radius, glass opacity, font size, density, "
            + "background drift speed, press effect, haptic strength.\n\n"
            + "v1.8.1 — Animation styles: 12 visibly different motions "
            + "(Smooth, Spring, Bouncy, Elastic, Fade, Slide, Scale, Rise, "
            + "Flip, Blur fade, Minimal, Off) with live preview, speed "
            + "control and stagger toggle, applied everywhere.\n\n"
            + "v1.8.0 — Aegis VPN: new name and A-shield brand mark. Pro design rebuild after studying Proton/Mullvad/"
            + "Nord/Windscribe/WG Tunnel: new brand mark, ink-navy layered "
            + "palette with one mint accent, solid buttons, quiet dotted-map "
            + "background, floating nav, grouped rows, status colours.\n\n"
            + "v1.7.0 — Professional rebuild: connection details, server "
            + "sort/filter + recent servers + ping bars, trusted-network "
            + "management, account/device section, diagnostics report, "
            + "changelog, onboarding carousel, QR camera scan, refined "
            + "typography/background, Config Guide videos + checklist in menu.\n\n"
            + "v1.6.0 — Premium UI/background/animation/backend pass, "
            + "per-device ID, guided config setup.\n\n"
            + "v1.5.1 — Adversarial bug audit fixes (kill-switch truth, "
            + "guardian recovery, LAN bypass, import validation).\n\n"
            + "v1.5.0 — Swipe-away guardian service, speed fixes.\n\n"
            + "v1.4.1 — Disconnect-restore everywhere, all-day mode.";
}
