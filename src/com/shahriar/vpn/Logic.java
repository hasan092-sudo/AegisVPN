package com.shahriar.vpn;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Pure logic, unit-tested on the JVM. No Android imports here. */
public final class Logic {
    private Logic() {}

    public enum KillAction { NONE, BLOCK_TRAFFIC, UNBLOCK }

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
        String s = nameOrEndpoint.toLowerCase(Locale.ROOT);
        if (s.contains("singapore") || s.contains("sg-") || s.contains(".sg")) return "Singapore";
        if (s.contains("japan") || s.contains("jp-") || s.contains("tokyo")) return "Japan";
        if (s.contains("hong") || s.contains("hk-")) return "Hong Kong";
        if (s.contains("australia") || s.contains("au-") || s.contains("sydney")) return "Australia";
        if (s.contains("canada") || s.contains("ca-")) return "Canada";
        if (s.contains("netherlands") || s.contains("nl-")) return "Netherlands";
        if (s.contains("united states") || s.contains("usa") || s.contains("us-")) return "USA";
        return "";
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
        int best=1280; for(int i=0;i<candidates.length;i++) if(ok[i]&&candidates[i]>best) best=candidates[i];
        return best;
    }
    public static boolean matchesSearch(String hay,String q){
        return q==null||q.trim().isEmpty()||(hay!=null&&hay.toLowerCase(Locale.ROOT).contains(q.trim().toLowerCase(Locale.ROOT)));
    }
    public static boolean isTrustedSsid(String ssid, java.util.Collection<String> trusted) {
        if (ssid == null || trusted == null) return false;
        String s = ssid.replace("\"", "").trim();
        for (String t : trusted) if (t != null && t.trim().equalsIgnoreCase(s)) return true;
        return false;
    }
}
