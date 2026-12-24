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
            if (t.equalsIgnoreCase("[Interface]")) inInterface = true;
            else if (t.startsWith("[")) {
                if (inInterface && !inserted && !packages.isEmpty()) {
                    out.add("ExcludedApplications = " + join(packages));
                    inserted = true;
                }
                inInterface = false;
            }
            if (t.toLowerCase(Locale.ROOT).startsWith("excludedapplications")) continue;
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
                inSection = t.equalsIgnoreCase("[" + section + "]");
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
        "0.0.0.0/1, 8.0.0.0/7, 11.0.0.0/8, 12.0.0.0/6, 16.0.0.0/4, 32.0.0.0/3, "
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
        if (keepalive > 0)
            out = setConfigValue(out, "Peer", "PersistentKeepalive", String.valueOf(keepalive));
        String allowed = configValue(out, "AllowedIPs");
        if (lanBypass) {
            String v = LAN_BYPASS_ALLOWED_IPS + (blockIpv6 ? ", ::/0" : "");
            out = setConfigValue(out, "Peer", "AllowedIPs", v);
        } else if (blockIpv6 && allowed != null && !allowed.contains("::/0")) {
            out = setConfigValue(out, "Peer", "AllowedIPs", allowed + ", ::/0");
        }
        return out;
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
            for(String x:o){try{int n=Integer.parseInt(x);if(n<0||n>255||x.isEmpty())return false;}
            catch(Exception e){return false;}}}
        return true;
    }
    public static int compareVersions(String a,String b){
        String[] x=a.replace("v","").split("\\."),y=b.replace("v","").split("\\.");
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
        String ep = configValue(conf, "Endpoint");
        String pk = configValue(conf, "PublicKey");
        if (ep == null || pk == null) return "";
        return endpointHost(ep).toLowerCase(Locale.ROOT) + "|" + pk.trim();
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
        String[] sources = {label, file, comments};
        for (String src : sources) {
            if (d.known()) break;
            String norm = src.replace('_', '-').replace('#', '-').replace(' ', '-');
            for (String[] e : COUNTRY_TABLE) {
                String code = e[0].toLowerCase(Locale.ROOT);
                if (norm.equals(code) || norm.startsWith(code + "-")
                        || norm.contains("-" + code + "-") || norm.contains("-" + code + ".")
                        || norm.endsWith("-" + code)) {
                    // require a server-ish shape for 2-letter codes in filenames/comments
                    if (src == label || norm.contains(code + "-free") || norm.contains(code + "-")
                            || norm.contains("-" + code + "-")) {
                        d.code = e[0]; d.country = e[1]; break;
                    }
                }
            }
        }
        // 2) Country / city names in host, filename or comments
        if (!d.known()) {
            String hay = host + " " + file + " " + comments;
            outer:
            for (String[] e : COUNTRY_TABLE) {
                for (String alias : e[2].split(",")) {
                    if (hay.contains(alias)) { d.code = e[0]; d.country = e[1]; break outer; }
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

    public static boolean isTrustedSsid(String ssid, java.util.Collection<String> trusted) {
        if (ssid == null || trusted == null) return false;
        String s = ssid.replace("\"", "").trim();
        for (String t : trusted) if (t != null && t.trim().equalsIgnoreCase(s)) return true;
        return false;
    }
}
