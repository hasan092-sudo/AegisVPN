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
    public enum UiState { OFF, CONNECTED, RECONNECTING, BLOCKED, PAUSED }
    public enum UiAction { CONNECT, RECONNECT, RESUME, PAUSE, DISCONNECT_RESTORE }

    public static List<UiAction> actionsFor(UiState s) {
        List<UiAction> a = new ArrayList<>();
        switch (s) {
            case OFF: a.add(UiAction.CONNECT); break;
            case CONNECTED:
                a.add(UiAction.PAUSE); a.add(UiAction.DISCONNECT_RESTORE); break;
            case RECONNECTING:
            case BLOCKED:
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
    public static String encryptBackup(String plain, String password) throws Exception {
        byte[] salt = new byte[16], iv = new byte[12];
        java.security.SecureRandom rnd = new java.security.SecureRandom();
        rnd.nextBytes(salt); rnd.nextBytes(iv);
        javax.crypto.SecretKey key = backupKey(password, salt);
        javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        c.init(javax.crypto.Cipher.ENCRYPT_MODE, key,
                new javax.crypto.spec.GCMParameterSpec(128, iv));
        byte[] ct = c.doFinal(plain.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        java.util.Base64.Encoder e = java.util.Base64.getEncoder();
        return "AEGIS-ENC-1\n" + e.encodeToString(salt) + "\n"
                + e.encodeToString(iv) + "\n" + e.encodeToString(ct);
    }
    public static String decryptBackup(String payload, String password) throws Exception {
        String[] parts = payload.trim().split("\\R");
        if (parts.length != 4 || !"AEGIS-ENC-1".equals(parts[0].trim()))
            throw new IllegalArgumentException("not an encrypted Aegis backup");
        java.util.Base64.Decoder d = java.util.Base64.getDecoder();
        byte[] salt = d.decode(parts[1].trim()), iv = d.decode(parts[2].trim());
        byte[] ct = d.decode(parts[3].trim());
        javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        c.init(javax.crypto.Cipher.DECRYPT_MODE, backupKey(password, salt),
                new javax.crypto.spec.GCMParameterSpec(128, iv));
        return new String(c.doFinal(ct), java.nio.charset.StandardCharsets.UTF_8);
    }
    private static javax.crypto.SecretKey backupKey(String password, byte[] salt)
            throws Exception {
        javax.crypto.SecretKeyFactory f =
                javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        java.security.spec.KeySpec spec = new javax.crypto.spec.PBEKeySpec(
                password.toCharArray(), salt, 120_000, 256);
        return new javax.crypto.spec.SecretKeySpec(
                f.generateSecret(spec).getEncoded(), "AES");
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
            String v = LAN_BYPASS_ALLOWED_IPS + (blockIpv6 ? ", ::/0" : "");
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
                if (!v.contains("::/0")) raw = "AllowedIPs = " + v + ", ::/0";
            }
            out.add(raw);
        }
        if (inPeer && !sawAllowed) out.add("AllowedIPs = 0.0.0.0/0, ::/0");
        return String.join("\n", out);
    }

    /** Import validation beyond parser: a config with no endpoint/address
     *  parses fine but can never connect (failover loop). Returns error or null. */
    public static String configProblem(String conf) {
        if (conf == null) return "empty config";
        String c = conf.replace("\uFEFF", "");
        if (!looksLikeWireGuardConfig(c)) return "not a WireGuard config";
        String pk = sectionValue(c, "Interface", "PrivateKey");
        if (pk == null || pk.length() < 40) return "missing/invalid PrivateKey in [Interface]";
        String addr = sectionValue(c, "Interface", "Address");
        if (addr == null || addr.isEmpty()) return "missing Address in [Interface]";
        String pub = sectionValue(c, "Peer", "PublicKey");
        if (pub == null || pub.length() < 40) return "missing/invalid PublicKey in [Peer]";
        String ep = sectionValue(c, "Peer", "Endpoint");
        if (ep == null || endpointHost(ep).isEmpty()) return "missing Endpoint in [Peer]";
        String allowed = sectionValue(c, "Peer", "AllowedIPs");
        if (allowed == null || allowed.isEmpty()) return "missing AllowedIPs in [Peer]";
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
        for(String part:s.split(",")){String v=part.trim();String[] o=v.split("\\.");
            if(o.length!=4) return false;
            for(String x:o){try{if(x.isEmpty()||x.length()>3||!x.equals(x.trim()))return false;int n=Integer.parseInt(x);if(n<0||n>255)return false;}
            catch(Exception e){return false;}}}
        return true;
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
        return h.trim();
    }

    public static boolean isIpAddress(String host) {
        if (host == null || host.isEmpty()) return false;
        if (host.contains(":")) return true; // IPv6 literal
        String[] parts = host.split("\\.");
        if (parts.length != 4) return false;
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) return false;
            for (char c : part.toCharArray()) if (!Character.isDigit(c)) return false;
        }
        return true;
    }

    /** Duplicate identity: same endpoint + same peer public key. */
    public static String duplicateKey(String conf) {
        String ep = sectionValue(conf, "Peer", "Endpoint");
        String pk = sectionValue(conf, "Peer", "PublicKey");
        if (ep == null || pk == null || ep.isEmpty() || pk.isEmpty()) return "";
        String psk = sectionValue(conf, "Peer", "PresharedKey");
        String host = endpointHost(ep).toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        return ep.trim().toLowerCase(Locale.ROOT) + "|" + pk.trim()
                + "|" + (psk == null ? "" : psk.trim());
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
            if (!n.endsWith(".apk")) continue;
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
    /** SHA-256 hex mentioned in release notes, or "" — used to verify the
     *  downloaded APK before offering install. */
    public static String extractSha256(String body) {
        if (body == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?i)\\b[0-9a-f]{64}\\b").matcher(body);
        return m.find() ? m.group().toLowerCase(Locale.ROOT) : "";
    }
    /** Auto launch check throttle: at most every 6 hours. */
    public static boolean updateCheckDue(long lastCheckMs, long nowMs) {
        return lastCheckMs <= 0 || nowMs - lastCheckMs >= 6L * 3600_000L;
    }
    /** Sanitise a log line: strip IPs and key-like long tokens. */
    public static String redactLog(String s) {
        if (s == null) return "";
        String out = s.replaceAll("\\b\\d{1,3}(\\.\\d{1,3}){3}\\b", "[ip]");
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
        if (!hasIp) return s == UiState.BLOCKED
                ? "Blocked — Kill Switch is stopping all internet, so no IP "
                  + "can be seen. That is the protection working. Tap "
                  + "Reconnect, or Disconnect — restore internet, then retry."
                : "Could not reach the IP service. Check your internet, "
                  + "then tap Check my IP to retry.";
        switch (s) {
            case CONNECTED: return "VPN connected — this is the VPN server IP, not yours.";
            case RECONNECTING: return "VPN reconnecting — treat this IP as unprotected until Connected.";
            case PAUSED: return "VPN paused — this is your real/direct IP.";
            case BLOCKED: return "VPN blocked — internet should not work; if an IP shows, reconnect or disconnect-restore now.";
            default: return "VPN off — this is your real/direct IP.";
        }
    }
    public static String jsonField(String json, String key) {
        if (json == null) return "";
        String pat = "\"" + key + "\"";
        int i = json.indexOf(pat);
        if (i < 0) return "";
        int colon = json.indexOf(':', i + pat.length());
        if (colon < 0) return "";
        String rest = json.substring(colon + 1).trim();
        if (!rest.startsWith("\"")) return "";
        int q1 = json.indexOf('"', colon);
        int q2 = json.indexOf('"', q1 + 1);
        return (q1 < 0 || q2 < 0) ? "" : json.substring(q1 + 1, q2);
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
            "v1.9.6 — Dedicated Animation screen (all 12 styles, live "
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
