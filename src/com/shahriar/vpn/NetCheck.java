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
        public String ip = "", country = "", city = "", org = "", source = "";
        public String error = null;
    }

    private static String get(String url, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(timeoutMs);
        c.setReadTimeout(timeoutMs);
        c.setRequestProperty("User-Agent", "AegisVPN");
        int code = c.getResponseCode();
        if (code < 200 || code >= 300) { c.disconnect();
            throw new java.io.IOException("HTTP " + code); }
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
        return Logic.jsonField(json, key);
    }

    // Fallback chain: one service down/rate-limited must not blank the
    // result. Works connected, paused, blocked or off — the caller
    // labels whose IP it is by VPN state.
    private static final String[][] IP_ENDPOINTS = {
        {"ipapi", "https://ipapi.co/json/"},
        {"ipwho", "https://ipwho.is/"},
        {"ip-api", "https://ip-api.com/json/"},
        {"ifconfig", "https://ifconfig.co/json"},
        {"ipify", "https://api.ipify.org?format=json"},
    };

    public static IpInfo publicIp() {
        IpInfo info = new IpInfo();
        StringBuilder errs = new StringBuilder();
        for (String[] ep : IP_ENDPOINTS) {
            try {
                String[] f = Logic.parseIpInfo(ep[0], get(ep[1], 8000));
                if (!f[0].isEmpty()) {
                    info.ip = f[0]; info.country = f[1];
                    info.city = f[2]; info.org = f[3]; info.source = ep[0];
                    info.error = null;
                    return info;
                }
                errs.append(ep[0]).append(": empty; ");
            } catch (Exception e) {
                errs.append(ep[0]).append(": ")
                    .append(e.getClass().getSimpleName()).append("; ");
            }
        }
        info.error = errs.toString().trim();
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
