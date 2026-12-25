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

    // DNS resolution inside HttpURLConnection is NOT bounded by the
    // connect timeout on Android: a hung resolver hung ping/IP/DNS
    // checks (and the kill-switch test) far past their deadlines.
    // Every request therefore runs on a daemon thread under a hard
    // overall deadline; on timeout the connection is disconnected.
    private static final java.util.concurrent.ExecutorService NET_EXEC =
            java.util.concurrent.Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "netcheck");
                t.setDaemon(true);
                return t;
            });

    private interface NetTask<T> {
        T run(java.util.concurrent.atomic.AtomicReference<HttpURLConnection> ref)
                throws Exception;
    }

    private static <T> T timed(NetTask<T> task, long deadlineMs) throws Exception {
        java.util.concurrent.atomic.AtomicReference<HttpURLConnection> ref =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.Future<T> f = NET_EXEC.submit(() -> task.run(ref));
        try {
            return f.get(Math.max(250, deadlineMs),
                    java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            HttpURLConnection c = ref.get();
            if (c != null) try { c.disconnect(); } catch (Exception ignored) { }
            f.cancel(true);
            throw new java.net.SocketTimeoutException(
                    "timed out after " + deadlineMs + " ms (DNS or network hang)");
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw e;
        }
    }

    private static String get(String url, int timeoutMs) throws Exception {
        return timed(ref -> {
            HttpURLConnection c =
                    (HttpURLConnection) new URL(url).openConnection();
            ref.set(c);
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
        }, timeoutMs + 500L);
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

    /** Overall deadline across the whole fallback chain: five endpoints
     *  at 8s each must not hang the check for 40s. */
    public static final long PUBLIC_IP_DEADLINE_MS = 20_000;

    public static IpInfo publicIp() {
        IpInfo info = new IpInfo();
        StringBuilder errs = new StringBuilder();
        long deadline = System.currentTimeMillis() + PUBLIC_IP_DEADLINE_MS;
        for (String[] ep : IP_ENDPOINTS) {
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 500) {
                errs.append("deadline reached; ");
                break;
            }
            try {
                String[] f = Logic.parseIpInfo(ep[0],
                        get(ep[1], (int) Math.min(8000, remaining)));
                if (!f[0].isEmpty() && Logic.validIpAddress(f[0])) {
                    info.ip = f[0]; info.country = f[1];
                    info.city = f[2]; info.org = f[3]; info.source = ep[0];
                    info.error = null;
                    return info;
                }
                errs.append(ep[0]).append(": no valid IP; ");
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
            String json = get("https://edns.ip-api.com/json", 8000);
            String ip = jsonField(json, "ip");
            String geo = jsonField(json, "geo");
            if (!Logic.validIpAddress(ip))
                return "DNS resolver check returned no valid resolver IP "
                        + "(service may be down or blocked) — retry later";
            return "DNS resolver: " + ip + (geo.isEmpty() ? "" : " (" + geo + ")");
        } catch (Exception e) {
            String msg = e.getMessage();
            return "DNS resolver check failed (" + e.getClass().getSimpleName()
                    + (msg == null || msg.isEmpty() ? "" : ": " + msg)
                    + ") — check internet/VPN state and retry";
        }
    }

    /** HTTPS round-trip time in ms, or -1 on failure. Hard 7s deadline
     *  including DNS (see timed()). */
    public static long pingMs() {
        try {
            return timed(ref -> {
                long t0 = System.nanoTime();
                HttpURLConnection c = (HttpURLConnection)
                        new URL("https://www.gstatic.com/generate_204")
                                .openConnection();
                ref.set(c);
                c.setConnectTimeout(5000);
                c.setReadTimeout(5000);
                int code = c.getResponseCode();
                if (code != 204 && code != 200) { c.disconnect(); return -1L; }
                long ms = (System.nanoTime() - t0) / 1_000_000;
                c.disconnect();
                return ms;
            }, 7000);
        } catch (Exception e) {
            return -1;
        }
    }

    /** Download speed in Mbps from Cloudflare's speed endpoint, or -1.
     *  Byte count is capped and the whole transfer has a hard deadline,
     *  so a slow/hostile endpoint cannot run forever or eat data. */
    public static double downloadMbps(int bytes) {
        int capped = Math.max(100_000, Math.min(50_000_000, bytes));
        try {
            // Hard overall deadline incl. DNS/connect: a hung resolver
            // or slow-drip server must not hang the speed test.
            return timed(ref -> {
                HttpURLConnection c = (HttpURLConnection) new URL(
                        "https://speed.cloudflare.com/__down?bytes=" + capped)
                        .openConnection();
                ref.set(c);
                try {
                    c.setConnectTimeout(10000);
                    c.setReadTimeout(10000);
                    long deadline = System.currentTimeMillis() + 30_000;
                    long t0 = System.nanoTime();
                    long total = 0;
                    byte[] buf = new byte[65536];
                    try (InputStream in = c.getInputStream()) {
                        int n;
                        while ((n = in.read(buf)) >= 0) {
                            total += n;
                            if (total > capped + 1_000_000L) break;
                            if (System.currentTimeMillis() > deadline) break;
                        }
                    }
                    double sec = (System.nanoTime() - t0) / 1e9;
                    if (sec <= 0 || total == 0) return -1.0;
                    return (total * 8.0 / 1e6) / sec;
                } finally {
                    c.disconnect();
                }
            }, 35_000);
        } catch (Exception e) {
            return -1;
        }
    }
}
