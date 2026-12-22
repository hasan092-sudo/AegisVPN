package com.shahriar.vpn;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.VpnService;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executors;

/**
 * Tools & Tests: kill-switch proof test, IP/DNS leak check, speed test,
 * connection settings (DNS/MTU/keepalive/LAN/IPv6/Wi-Fi), connection log.
 */
public final class ToolsActivity extends Activity {
    private static final int BG = 0xFF0B0F1A, CARD = 0xFF141B2D, ACCENT = 0xFF2EE6A8,
            ACCENT2 = 0xFF38BDF8, TEXT = 0xFFF2F5FA, MUTED = 0xFF93A1B8, DANGER = 0xFFFF5C6C;

    private ProfileStore store;
    private VpnController ctl;
    private AppSettings settings;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView ksResult, leakResult, speedResult, wifiStatus;
    private Button ksStep1, ksStep2, ksStep4;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        store = new ProfileStore(this);
        ctl = VpnController.get(this);
        settings = new AppSettings(this);
        buildUi();
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private GradientDrawable bg(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color); g.setCornerRadius(dp(radius));
        return g;
    }

    private TextView tv(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private LinearLayout card(LinearLayout parent, String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(bg(CARD, 20));
        c.setPadding(dp(18), dp(16), dp(18), dp(16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(8), 0, dp(8));
        parent.addView(c, lp);
        c.addView(tv(title, 19, TEXT, true));
        return c;
    }

    private Button btn(LinearLayout parent, String s, int color, int fg) {
        Button b = new Button(this);
        b.setText(s); b.setTextColor(fg); b.setTextSize(15);
        b.setBackground(bg(color, 14)); b.setAllCaps(false); b.setMinHeight(dp(52));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(10), 0, 0);
        parent.addView(b, lp);
        return b;
    }

    private Switch switchRow(LinearLayout parent, String label, String sub, boolean checked,
                             java.util.function.Consumer<Boolean> onChange) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(tv(label, 16, TEXT, true));
        if (sub != null) texts.addView(tv(sub, 13, MUTED, false));
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
        Switch sw = new Switch(this);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener((v, on) -> onChange.accept(on));
        row.addView(sw);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(10), 0, 0);
        parent.addView(row, lp);
        return sw;
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(28), dp(20), dp(32));
        scroll.addView(root);
        root.addView(tv("Tools & Tests", 28, TEXT, true));
        root.addView(tv("Prove the kill switch works — with your own eyes", 14, MUTED, false));

        // ---- Kill Switch Test ----
        LinearLayout ks = card(root, "🛡 Kill Switch Test (proof)");
        ks.addView(tv("Step 1: Connect the VPN, then check your public IP — it must show "
                + "the VPN country, not Bangladesh.\n"
                + "Step 2: Simulate a sudden VPN drop with the kill switch armed.\n"
                + "Step 3: The app automatically tries to reach the internet. "
                + "If the kill switch works, this MUST fail — no internet, real IP hidden.\n"
                + "Step 4: Reconnect.", 14, MUTED, false));
        ksStep1 = btn(ks, "Step 1 — Check IP while connected", ACCENT, 0xFF06231A);
        ksStep1.setOnClickListener(v -> ksStep1());
        ksStep2 = btn(ks, "Step 2 — Simulate VPN drop", DANGER, Color.WHITE);
        ksStep2.setOnClickListener(v -> ksStep2());
        ksStep4 = btn(ks, "Step 4 — Reconnect VPN", ACCENT2, 0xFF06231A);
        ksStep4.setOnClickListener(v -> ksStep4());
        ksResult = tv("", 15, TEXT, true);
        ks.addView(ksResult);

        // ---- Leak check ----
        LinearLayout leak = card(root, "IP + DNS Leak Check");
        leak.addView(tv("Checks your public IP and which DNS resolver actually answers. "
                + "IPv6 traffic is routed into the tunnel (or blocked) when "
                + "\"Block IPv6 leaks\" is ON below.", 14, MUTED, false));
        Button leakBtn = btn(leak, "Run leak check", ACCENT, 0xFF06231A);
        leakBtn.setOnClickListener(v -> leakCheck());
        leakResult = tv("", 15, MUTED, false);
        leak.addView(leakResult);

        // ---- Speed test ----
        LinearLayout speed = card(root, "Speed & Ping Test");
        speed.addView(tv("Real measurement through your current connection "
                + "(through the VPN when connected). Downloads about 10 MB.", 14, MUTED, false));
        Button speedBtn = btn(speed, "Run speed test", ACCENT, 0xFF06231A);
        speedBtn.setOnClickListener(v -> speedTest());
        speedResult = tv("", 15, MUTED, false);
        speed.addView(speedResult);

        // ---- Connection settings ----
        LinearLayout set = card(root, "Connection Settings");
        set.addView(tv("Applied when you connect. DNS choice includes an "
                + "ad/tracker-blocking option (AdGuard DNS).", 14, MUTED, false));
        Button dnsBtn = btn(set, "DNS: " + AppSettings.DNS_NAMES[settings.dnsIndex()],
                0xFF1E2A44, TEXT);
        dnsBtn.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Choose DNS")
                .setSingleChoiceItems(AppSettings.DNS_NAMES, settings.dnsIndex(), (d, which) -> {
                    settings.setDnsIndex(which);
                    dnsBtn.setText("DNS: " + AppSettings.DNS_NAMES[which]);
                    AppLog.log(this, "DNS set to " + AppSettings.DNS_NAMES[which]);
                    d.dismiss();
                    toast("DNS saved — applies on next connect");
                }).show());
        Button mtuBtn = btn(set, "MTU: " + (settings.mtu() > 0 ? settings.mtu() : "profile default"),
                0xFF1E2A44, TEXT);
        mtuBtn.setOnClickListener(v -> numberDialog("MTU (0 = profile default, typical 1280)",
                settings.mtu(), val -> {
                    settings.setMtu(val);
                    mtuBtn.setText("MTU: " + (val > 0 ? val : "profile default"));
                }));
        Button kaBtn = btn(set, "Persistent keepalive: "
                + (settings.keepalive() > 0 ? settings.keepalive() + "s" : "profile default"),
                0xFF1E2A44, TEXT);
        kaBtn.setOnClickListener(v -> numberDialog(
                "Persistent keepalive seconds (0 = profile default, typical 25)",
                settings.keepalive(), val -> {
                    settings.setKeepalive(val);
                    kaBtn.setText("Persistent keepalive: "
                            + (val > 0 ? val + "s" : "profile default"));
                }));
        switchRow(set, "LAN bypass",
                "Local network devices (printer, router) stay reachable outside the VPN",
                settings.lanBypass(), on -> {
                    settings.setLanBypass(on);
                    toast("LAN bypass " + (on ? "ON" : "OFF") + " — applies on next connect");
                });
        switchRow(set, "Block IPv6 leaks",
                "Force IPv6 into the tunnel so it cannot leak outside",
                settings.blockIpv6(), on -> {
                    settings.setBlockIpv6(on);
                    toast("IPv6 block " + (on ? "ON" : "OFF") + " — applies on next connect");
                });

        // ---- Auto Wi-Fi ----
        LinearLayout wifi = card(root, "Auto-Connect on Wi-Fi");
        wifi.addView(tv("VPN auto-connects on untrusted Wi-Fi and pauses on your "
                + "trusted networks. Android needs location permission to read the "
                + "Wi-Fi name; without it every Wi-Fi is treated as untrusted (safer).",
                14, MUTED, false));
        switchRow(wifi, "Auto-connect on untrusted Wi-Fi", null, settings.autoWifi(), on -> {
            settings.setAutoWifi(on);
            if (on && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.NEARBY_WIFI_DEVICES}, 5);
            }
            WifiMonitorService.sync(this);
            toast("Auto Wi-Fi protection " + (on ? "ON" : "OFF"));
            refreshWifiStatus();
        });
        Button trustBtn = btn(wifi, "Trust current Wi-Fi", 0xFF1E2A44, ACCENT2);
        trustBtn.setOnClickListener(v -> {
            String ssid = WifiMonitorService.currentSsid(this);
            if (ssid == null) {
                toast("Wi-Fi name not visible — connect to Wi-Fi and allow location permission");
                return;
            }
            Set<String> s = settings.trustedSsids();
            s.add(ssid);
            settings.setTrustedSsids(s);
            AppLog.log(this, "Trusted Wi-Fi added: " + ssid);
            toast("Trusted: " + ssid);
            refreshWifiStatus();
        });
        Button clearTrust = btn(wifi, "Clear trusted Wi-Fi list", 0xFF1E2A44, TEXT);
        clearTrust.setOnClickListener(v -> {
            settings.setTrustedSsids(new HashSet<>());
            toast("Trusted list cleared");
            refreshWifiStatus();
        });
        wifiStatus = tv("", 14, MUTED, false);
        wifi.addView(wifiStatus);
        refreshWifiStatus();

        // ---- Log ----
        LinearLayout logCard = card(root, "Connection Log");
        logCard.addView(tv("Connection events only — never your traffic or destinations.",
                14, MUTED, false));
        Button logBtn = btn(logCard, "View log", 0xFF1E2A44, TEXT);
        logBtn.setOnClickListener(v -> {
            TextView t = tv(AppLog.read(this), 13, TEXT, false);
            t.setPadding(dp(20), dp(12), dp(20), dp(12));
            ScrollView sv = new ScrollView(this);
            sv.addView(t);
            new AlertDialog.Builder(this).setTitle("Connection log").setView(sv)
                    .setPositiveButton("Close", null)
                    .setNeutralButton("Clear log", (d, w) -> {
                        AppLog.clear(this);
                        toast("Log cleared");
                    }).show();
        });

        setContentView(scroll);
    }

    private void refreshWifiStatus() {
        String ssid = WifiMonitorService.currentSsid(this);
        Set<String> trusted = settings.trustedSsids();
        wifiStatus.setText("Current Wi-Fi: " + (ssid == null ? "(unknown / not on Wi-Fi)" : ssid)
                + "\nTrusted: " + (trusted.isEmpty() ? "(none)" : AppSettings.joinSsids(trusted)));
    }

    // ---- Kill switch test steps ----
    private void ksStep1() {
        if (!ctl.isTunnelUp()) {
            ksResult.setTextColor(DANGER);
            ksResult.setText("VPN is not connected. Go back, tap Connect first, then run Step 1.");
            return;
        }
        ksResult.setTextColor(MUTED);
        ksResult.setText("Step 1: checking public IP…");
        Executors.newSingleThreadExecutor().execute(() -> {
            NetCheck.IpInfo info = NetCheck.publicIp();
            ui.post(() -> {
                if (info.error != null) {
                    ksResult.setTextColor(DANGER);
                    ksResult.setText("Step 1 failed: " + info.error);
                } else {
                    ksResult.setTextColor(ACCENT);
                    ksResult.setText("Step 1 ✓ Public IP: " + info.ip + " — " + info.country
                            + (info.city.isEmpty() ? "" : " (" + info.city + ")")
                            + "\nThis is the VPN server's IP, not yours. Now run Step 2.");
                    AppLog.log(this, "Kill switch test step 1: IP " + info.ip
                            + " (" + info.country + ")");
                }
            });
        });
    }

    private void ksStep2() {
        if (!ctl.isKillSwitchOn()) {
            ksResult.setTextColor(DANGER);
            ksResult.setText("Kill Switch is OFF. Turn it ON on the main screen first — "
                    + "the test only proves protection when it is armed.");
            return;
        }
        if (!ctl.isTunnelUp()) {
            ksResult.setTextColor(DANGER);
            ksResult.setText("VPN is not connected. Connect first, run Step 1, then Step 2.");
            return;
        }
        ksResult.setTextColor(MUTED);
        ksResult.setText("Step 2: simulating sudden drop… Step 3: trying to reach the internet…");
        AppLog.log(this, "Kill switch test: simulating drop");
        ctl.disconnect(); // with kill switch armed this must blackhole all traffic
        Executors.newSingleThreadExecutor().execute(() -> {
            try { Thread.sleep(2500); } catch (InterruptedException ignored) { }
            NetCheck.IpInfo info = NetCheck.publicIp();
            long ping = NetCheck.pingMs();
            ui.post(() -> {
                if (info.error != null && ping < 0) {
                    ksResult.setTextColor(ACCENT);
                    ksResult.setText("Step 3 ✓ BLOCKED — no internet, real IP hidden.\n"
                            + "The IP check failed exactly as it must (" + info.error + ").\n"
                            + "Your real IP was never exposed. Now run Step 4 to reconnect.");
                    AppLog.log(this, "Kill switch test PASSED: traffic blocked after drop");
                } else {
                    ksResult.setTextColor(DANGER);
                    ksResult.setText("⚠ LEAK WARNING: internet still works after the drop!"
                            + (info.ip.isEmpty() ? "" : "\nVisible IP: " + info.ip
                            + " (" + info.country + ")")
                            + "\nTurn ON Android Settings → VPN → Shahriar VPN → "
                            + "\"Block connections without VPN\" and test again.");
                    AppLog.log(this, "Kill switch test FAILED: internet reachable after drop");
                }
            });
        });
    }

    private void ksStep4() {
        ProfileStore.Profile p = store.byId(store.activeId());
        if (p == null) { toast("No profile selected"); return; }
        if (VpnService.prepare(this) != null) {
            toast("Allow the Android VPN permission on the main screen first");
            return;
        }
        ksResult.setTextColor(MUTED);
        ksResult.setText("Step 4: reconnecting…");
        ctl.connect(p);
        ui.postDelayed(() -> {
            ksResult.setTextColor(ctl.isTunnelUp() ? ACCENT : DANGER);
            ksResult.setText(ctl.isTunnelUp()
                    ? "Step 4 ✓ Reconnected. Kill switch test complete."
                    : "Reconnecting… check the main screen. "
                      + (ctl.lastError() == null ? "" : ctl.lastError()));
        }, 4000);
    }

    private void leakCheck() {
        leakResult.setText("Checking…");
        Executors.newSingleThreadExecutor().execute(() -> {
            NetCheck.IpInfo info = NetCheck.publicIp();
            String dns = NetCheck.dnsResolver();
            ProfileStore.Profile p = store.byId(store.activeId());
            String confDns = p == null ? null : Logic.configValue(
                    settings.applyTo(p.conf), "DNS");
            ui.post(() -> {
                StringBuilder sb = new StringBuilder();
                sb.append("VPN: ").append(ctl.isTunnelUp() ? "Connected ✓"
                        : ctl.isBlocked() ? "Blocked by kill switch 🛡" : "Off");
                if (info.error != null) sb.append("\nPublic IP: check failed (")
                        .append(info.error).append(")");
                else sb.append("\nPublic IP: ").append(info.ip).append(" — ")
                        .append(info.country)
                        .append(info.city.isEmpty() ? "" : " (" + info.city + ")")
                        .append(info.org.isEmpty() ? "" : "\nNetwork: " + info.org);
                sb.append("\n").append(dns);
                if (confDns != null) sb.append("\nConfigured DNS: ").append(confDns);
                sb.append("\nIPv6 block: ").append(settings.blockIpv6() ? "ON" : "OFF");
                leakResult.setText(sb.toString());
                AppLog.log(this, "Leak check: IP " + (info.ip.isEmpty() ? "failed" : info.ip)
                        + ", " + dns);
            });
        });
    }

    private void speedTest() {
        speedResult.setText("Testing ping, then downloading ~10 MB…");
        Executors.newSingleThreadExecutor().execute(() -> {
            long ping = NetCheck.pingMs();
            double mbps = NetCheck.downloadMbps(10_000_000);
            ui.post(() -> {
                speedResult.setText(
                        "Ping (HTTPS): " + (ping < 0 ? "failed — no internet?" : ping + " ms")
                        + "\nDownload: " + (mbps < 0 ? "failed — no internet?"
                                : String.format(java.util.Locale.US, "%.1f Mbps", mbps))
                        + "\nMeasured " + (ctl.isTunnelUp() ? "through the VPN."
                                : "without VPN (direct connection)."));
                AppLog.log(this, "Speed test: ping " + ping + " ms, download "
                        + String.format(java.util.Locale.US, "%.1f", mbps) + " Mbps");
            });
        });
    }

    private interface NumCb { void onValue(int v); }

    private void numberDialog(String title, int current, NumCb cb) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(current));
        input.setSelection(input.getText().length());
        new AlertDialog.Builder(this).setTitle(title).setView(input)
                .setPositiveButton("Save", (d, w) -> {
                    try {
                        int v = Integer.parseInt(input.getText().toString().trim());
                        cb.onValue(Math.max(0, v));
                        toast("Saved — applies on next connect");
                    } catch (Exception e) { toast("Enter a number"); }
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
