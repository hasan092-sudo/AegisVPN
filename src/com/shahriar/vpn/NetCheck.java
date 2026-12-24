package com.shahriar.vpn;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Real network measurements. Every failure is reported honestly. */
public final class NetCheck {
    private NetCheck() {}

    public static final class IpInfo {
        public String ip = "", country = "", city = "", org = "";
        public String error = null;
    }

    private static String get(String url, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(timeoutMs);
        c.setReadTimeout(timeoutMs);
        c.setRequestProperty("User-Agent", "ShahriarVPN");
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                c.getInputStream(), StandardCharsets.UTF_8))) {
            char[] buf = new char[4096];
            int n;
            while ((n = r.read(buf)) >= 0 && sb.length() < 65536)
                sb.append(buf, 0, Math.min(n, 65536 - sb.length()));
        } finally { c.disconnect(); }
        return sb.toString();
    }

    public static String jsonField(String json, String key) {
        String pat = "\"" + key + "\"";
        int i = json.indexOf(pat);
        if (i < 0) return "";
        if (json == null) return "";
        int colon = json.indexOf(':', i + pat.length());
        if (colon < 0) return "";
        String rest = json.substring(colon + 1).trim();
        if (!rest.startsWith("\"")) return ""; // null/number/bool: not a string field
        int q1 = json.indexOf('"', colon);
        int q2 = json.indexOf('"', q1 + 1);
        return (q1 < 0 || q2 < 0) ? "" : json.substring(q1 + 1, q2);
    }

    public static IpInfo publicIp() {
        IpInfo info = new IpInfo();
        try {
            String json = get("https://ipapi.co/json/", 10000);
            info.ip = jsonField(json, "ip");
            info.country = jsonField(json, "country_name");
            info.city = jsonField(json, "city");
            info.org = jsonField(json, "org");
            if (info.ip.isEmpty()) info.error = "empty response";
        } catch (Exception e) {
            info.error = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        return info;
    }

    /** Which DNS resolver actually answered, via ip-api's EDNS endpoint. */
    public static String dnsResolver() {
        try {
            String json = get("https://edns.ip-api.com/json", 10000);
            String ip = jsonField(json, "ip");
            String geo = jsonField(json, "geo");
            if (ip.isEmpty()) return "DNS resolver check returned no data";
            return "DNS resolver: " + ip + (geo.isEmpty() ? "" : " (" + geo + ")");
        } catch (Exception e) {
            return "DNS resolver check failed: " + e.getMessage();
        }
    }

    /** HTTPS round-trip time in ms, or -1 on failure. */
    public static long pingMs() {
        try {
            long t0 = System.nanoTime();
            HttpURLConnection c = (HttpURLConnection)
                    new URL("https://www.gstatic.com/generate_204").openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(10000);
            int code = c.getResponseCode();
            if (code != 204 && code != 200) { c.disconnect(); return -1; }
            long ms = (System.nanoTime() - t0) / 1_000_000;
            c.disconnect();
            return ms;
        } catch (Exception e) {
            return -1;
        }
    }

    /** Download speed in Mbps from Cloudflare's speed endpoint, or -1. */
    public static double downloadMbps(int bytes) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(
                    "https://speed.cloudflare.com/__down?bytes=" + bytes).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            long t0 = System.nanoTime();
            long total = 0;
            byte[] buf = new byte[65536];
            try (InputStream in = c.getInputStream()) {
                int n;
                while ((n = in.read(buf)) >= 0) total += n;
            }
            double sec = (System.nanoTime() - t0) / 1e9;
            if (sec <= 0 || total == 0) return -1;
            return (total * 8.0 / 1e6) / sec;
        } catch (Exception e) {
            return -1;
        }
    }
}
