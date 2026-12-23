package com.shahriar.vpn;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeWriter;
import com.wireguard.android.backend.Statistics;
import com.wireguard.config.Config;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;

/**
 * Shahriar VPN v1.2 — obsidian identity redesign.
 * Bottom navigation: Home / Profiles / Tools / Settings.
 * Every v1.0 feature kept wired; premium client features added for real.
 */
public final class MainActivity extends Activity {
    private static final int REQ_VPN = 1, REQ_FILE = 2, REQ_QR = 3, REQ_LOCK = 4;
    private static final String[] TAB_NAMES = {"Home", "Profiles", "Tools", "Settings"};
    private static final int[] TAB_ICONS = {
            Ui.IconView.HOME, Ui.IconView.GLOBE, Ui.IconView.SHIELD, Ui.IconView.GEAR};

    private ProfileStore store;
    private VpnController ctl;
    private AppSettings settings;
    private SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean polling = false;
    private boolean connecting = false;
    private int tab = 0;

    private FrameLayout content;
    private LinearLayout navBar;
    private final List<View> navItems = new ArrayList<>();
    // Home refs
    private Ui.HeroView hero;
    private TextView statusTitle, statusSub, ipValue, ipSub;
    private TextView statDown, statUp, statSession, statHandshake;
    private LinearLayout homeProfiles, killBanner;
    private Ui.ToggleView killToggle;
    private TextView killState, alwaysOnText, healthText;
    // Profiles refs
    private LinearLayout profileList;
    private final Map<String, TextView> pingViews = new HashMap<>();
    // Tools refs
    private TextView ksResult, leakResult, speedResult, usageSummary;
    private Ui.GraphView graph;
    private LinearLayout historyList;
    // Settings refs
    private TextView wifiStatus;

    @Override protected void onCreate(Bundle saved) {
        Ui.init(this);
        super.onCreate(saved);
        store = new ProfileStore(this);
        ctl = VpnController.get(this);
        settings = new AppSettings(this);
        prefs = getSharedPreferences("shahriar_vpn", MODE_PRIVATE);
        ctl.setListener(() -> ui.post(() -> { connecting = false; refresh(); }));
        buildShell();
        handleIntent(getIntent());
        refresh();
        startPolling();
        maybeAppLock();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        String t = intent.getStringExtra("tab");
        if ("profiles".equals(t)) selectTab(1);
        else if ("tools".equals(t)) selectTab(2);
        else if ("settings".equals(t)) selectTab(3);
        if (intent.getBooleanExtra("connect", false)) ui.postDelayed(this::onConnectTap, 400);
    }

    @Override protected void onResume() { super.onResume(); refresh(); }
    @Override protected void onDestroy() { polling = false; super.onDestroy(); }

    private void maybeAppLock() {
        if (!prefs.getBoolean("app_lock", false)) return;
        KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        if (km == null || !km.isDeviceSecure()) return;
        Intent i = km.createConfirmDeviceCredentialIntent(
                "Unlock Shahriar VPN", "Confirm it's you to open the app");
        if (i != null) startActivityForResult(i, REQ_LOCK);
    }

    // ---------------- shell / navigation ----------------
    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private void buildShell() {
        FrameLayout root = new FrameLayout(this);
        root.addView(new Ui.BgView(this), new FrameLayout.LayoutParams(-1, -1));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        root.addView(col, new FrameLayout.LayoutParams(-1, -1));

        content = new FrameLayout(this);
        col.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));

        navBar = new LinearLayout(this);
        navBar.setOrientation(LinearLayout.HORIZONTAL);
        navBar.setBackgroundColor(Ui.NAV_BG);
        navBar.setBackground(new android.graphics.drawable.GradientDrawable() {{
            setColor(Ui.NAV_BG); setStroke(Math.max(1, dp(1) / 2), Ui.STROKE);
        }});
        navBar.setPadding(dp(10), dp(8), dp(10), dp(14));
        navBar.setElevation(dp(12));
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(0, dp(7), 0, dp(5));
            Ui.IconView icon = new Ui.IconView(this, TAB_ICONS[i], Ui.MUTED);
            item.addView(icon, new LinearLayout.LayoutParams(dp(25), dp(25)));
            TextView label = tv(TAB_NAMES[i], 11.5f, Ui.MUTED, false);
            label.setGravity(Gravity.CENTER);
            item.addView(label);
            item.setOnClickListener(v -> selectTab(idx));
            navItems.add(item);
            navBar.addView(item, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        col.addView(navBar, new LinearLayout.LayoutParams(-1, -2));
        setContentView(root);
        selectTab(0);
        // brief identity splash, fades out
        LinearLayout splash = new LinearLayout(this);
        splash.setOrientation(LinearLayout.VERTICAL);
        splash.setGravity(Gravity.CENTER);
        splash.setBackgroundColor(Ui.BG);
        splash.addView(new Ui.LogoView(this), new LinearLayout.LayoutParams(dp(104), dp(104)));
        TextView splashName = tv("Shahriar VPN", 20, Ui.TEXT, true);
        splashName.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams snp = new LinearLayout.LayoutParams(-2, -2);
        snp.setMargins(0, dp(16), 0, 0);
        splash.addView(splashName, snp);
        root.addView(splash, new FrameLayout.LayoutParams(-1, -1));
        splash.animate().alpha(0f).setStartDelay(650).setDuration(420)
                .withEndAction(() -> root.removeView(splash)).start();
    }

    private void selectTab(int idx) {
        tab = idx;
        for (int i = 0; i < navItems.size(); i++) {
            LinearLayout item = (LinearLayout) navItems.get(i);
            boolean sel = i == idx;
            item.setBackground(sel ? Ui.rounded(this,
                    Ui.dark ? 0xFF1A1D2E : 0xFFECEBFF, 16) : null);
            ((Ui.IconView) item.getChildAt(0)).setColor(sel ? Ui.ACCENT : Ui.MUTED);
            TextView label = (TextView) item.getChildAt(1);
            label.setTextColor(sel ? Ui.TEXT : Ui.MUTED);
            label.setTypeface(sel ? Ui.medium() : Ui.regular());
        }
        content.removeAllViews();
        View page = idx == 0 ? buildHome() : idx == 1 ? buildProfiles()
                : idx == 2 ? buildTools() : buildSettings();
        page.setAlpha(0f);
        page.setTranslationY(dp(14));
        content.addView(page, new FrameLayout.LayoutParams(-1, -1));
        page.animate().alpha(1f).translationY(0).setDuration(260).start();
        refresh();
    }

    private ScrollView pageScroll(LinearLayout[] outRoot) {
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(22), dp(30), dp(22), dp(48));
        scroll.addView(root);
        outRoot[0] = root;
        return scroll;
    }

    // ---------------- shared components ----------------
    private TextView tv(String s, float sp, int color, boolean medium) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        t.setTypeface(medium ? Ui.medium() : Ui.regular());
        t.setLineSpacing(0, 1.12f);
        return t;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.glassCard(this));
        c.setPadding(dp(18), dp(16), dp(18), dp(16));
        c.setElevation(dp(3));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(7), 0, dp(7));
        parent.addView(c, lp);
        return c;
    }

    private TextView sectionTitle(LinearLayout parent, String s) {
        TextView t = tv(s, 13, Ui.FAINT, true);
        t.setLetterSpacing(0.12f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(dp(4), dp(18), 0, dp(4));
        parent.addView(t, lp);
        return t;
    }

    private TextView pillButton(LinearLayout parent, String s, boolean primary,
                                View.OnClickListener click) {
        TextView b = tv(s, 15, primary ? Ui.ON_ACCENT : Ui.TEXT, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(14), dp(14), dp(14), dp(14));
        b.setBackground(primary
                ? Ui.gradientPill(this, Ui.ACCENT, Ui.ACCENT2, 16)
                : Ui.rounded(this, Ui.CARD2, 16));
        b.setClickable(true);
        b.setOnClickListener(v -> {
            v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90)
                    .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f)
                            .setDuration(140).start()).start();
            click.onClick(v);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(10), 0, 0);
        parent.addView(b, lp);
        return b;
    }

    private LinearLayout rowOf(LinearLayout parent) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        parent.addView(r, new LinearLayout.LayoutParams(-1, -2));
        return r;
    }

    private LinearLayout.LayoutParams weight(float w, int topMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, w);
        lp.setMargins(dp(4), dp(topMargin), dp(4), 0);
        return lp;
    }

    private void switchRow(LinearLayout parent, int icon, String label, String sub,
                           boolean checked, Ui.ToggleView.OnToggle cb) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(9), 0, dp(9));
        Ui.IconView iv = new Ui.IconView(this, icon, Ui.ACCENT2);
        row.addView(iv, new LinearLayout.LayoutParams(dp(26), dp(26)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(12), 0, dp(10), 0);
        texts.addView(tv(label, 16, Ui.TEXT, true));
        if (sub != null) texts.addView(tv(sub, 13, Ui.MUTED, false));
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
        Ui.ToggleView toggle = new Ui.ToggleView(this, checked);
        toggle.setListener(cb);
        row.addView(toggle);
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    private void divider(LinearLayout parent) {
        View v = new View(this);
        v.setBackgroundColor(Ui.STROKE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1) / 2));
        lp.setMargins(dp(38), 0, 0, 0);
        parent.addView(v, lp);
    }

    private AlertDialog.Builder dialog() {
        return new AlertDialog.Builder(this, R.style.AppDialog);
    }

    private EditText styledInput(String hint, String value) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.FAINT);
        e.setBackground(Ui.rounded(this, Ui.CARD2, 12));
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(6), 0, dp(10));
        e.setLayoutParams(lp);
        return e;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    // ---------------- HOME ----------------
    private View buildHome() {
        LinearLayout[] holder = new LinearLayout[1];
        ScrollView scroll = pageScroll(holder);
        LinearLayout root = holder[0];

        LinearLayout head = rowOf(root);
        head.addView(new Ui.LogoView(this), new LinearLayout.LayoutParams(dp(44), dp(44)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(13), 0, 0, 0);
        TextView brand = tv("Shahriar VPN", 19, Ui.TEXT, true);
        brand.setLetterSpacing(0.01f);
        titles.addView(brand);
        titles.addView(tv("Private by design", 12.5f, Ui.MUTED, false));
        head.addView(titles, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView chip = tv(ctl.isKillSwitchOn() ? "Kill Switch on" : "Kill Switch off",
                11.5f, ctl.isKillSwitchOn() ? Ui.ACCENT2 : Ui.MUTED, true);
        chip.setPadding(dp(11), dp(6), dp(11), dp(6));
        chip.setBackground(Ui.rounded(this, Ui.CARD2, 20));
        head.addView(chip);

        // Hero
        hero = new Ui.HeroView(this);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(226), dp(226));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.setMargins(0, dp(22), 0, dp(4));
        root.addView(hero, hlp);
        hero.setOnClickListener(v -> {
            v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(100)
                    .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f)
                            .setDuration(180).start()).start();
            onConnectTap();
        });
        statusTitle = tv("Disconnected", 21, Ui.TEXT, true);
        statusTitle.setGravity(Gravity.CENTER);
        root.addView(statusTitle);
        statusSub = tv("", 14, Ui.MUTED, false);
        statusSub.setGravity(Gravity.CENTER);
        root.addView(statusSub);

        killBanner = card(root);
        LinearLayout kb = rowOf(killBanner);
        kb.addView(new Ui.IconView(this, Ui.IconView.SHIELD, Ui.DANGER),
                new LinearLayout.LayoutParams(dp(28), dp(28)));
        killState = tv("", 14.5f, Ui.TEXT, true);
        killState.setPadding(dp(12), 0, 0, 0);
        kb.addView(killState, new LinearLayout.LayoutParams(0, -2, 1f));
        killBanner.setVisibility(View.GONE);

        // Server selector chips
        sectionTitle(root, "SERVER");
        homeProfiles = new LinearLayout(this);
        homeProfiles.setOrientation(LinearLayout.VERTICAL);
        root.addView(homeProfiles);
        TextView fastest = pillButton(root, "Fastest server — auto-select", false,
                v -> fastestServer(true));
        fastest.setTextColor(Ui.ACCENT);

        // Stats grid
        sectionTitle(root, "LIVE SESSION");
        LinearLayout grid1 = rowOf(root);
        statDown = statCard(grid1, Ui.IconView.DOWN, "Download");
        statUp = statCard(grid1, Ui.IconView.UP, "Upload");
        LinearLayout grid2 = rowOf(root);
        statSession = statCard(grid2, Ui.IconView.CLOCK, "Session");
        statHandshake = statCard(grid2, Ui.IconView.BOLT, "Handshake");
        LinearLayout healthCard = card(root);
        LinearLayout hh = rowOf(healthCard);
        hh.addView(new Ui.IconView(this, Ui.IconView.GAUGE, Ui.ACCENT2),
                new LinearLayout.LayoutParams(dp(26), dp(26)));
        TextView ht = tv("Connection health", 16, Ui.TEXT, true);
        ht.setPadding(dp(11), 0, 0, 0);
        hh.addView(ht);
        healthText = tv("Not connected", 13.5f, Ui.MUTED, false);
        LinearLayout.LayoutParams hlp2 = new LinearLayout.LayoutParams(-1, -2);
        hlp2.setMargins(0, dp(9), 0, 0);
        healthCard.addView(healthText, hlp2);

        // IP card
        LinearLayout ipCard = card(root);
        LinearLayout ipRow = rowOf(ipCard);
        ipRow.addView(new Ui.IconView(this, Ui.IconView.GLOBE, Ui.ACCENT),
                new LinearLayout.LayoutParams(dp(28), dp(28)));
        LinearLayout ipTexts = new LinearLayout(this);
        ipTexts.setOrientation(LinearLayout.VERTICAL);
        ipTexts.setPadding(dp(12), 0, 0, 0);
        ipValue = tv("Public IP not checked", 17, Ui.TEXT, true);
        ipSub = tv("Tap check to see the IP the world sees", 13, Ui.MUTED, false);
        ipTexts.addView(ipValue);
        ipTexts.addView(ipSub);
        ipRow.addView(ipTexts, new LinearLayout.LayoutParams(0, -2, 1f));
        pillButton(ipCard, "Check my IP", true, v -> checkIp());

        // Kill switch card
        sectionTitle(root, "PROTECTION");
        LinearLayout killCard = card(root);
        LinearLayout kr = rowOf(killCard);
        kr.addView(new Ui.IconView(this, Ui.IconView.SHIELD, Ui.ACCENT),
                new LinearLayout.LayoutParams(dp(30), dp(30)));
        LinearLayout kt = new LinearLayout(this);
        kt.setOrientation(LinearLayout.VERTICAL);
        kt.setPadding(dp(12), 0, dp(10), 0);
        kt.addView(tv("Kill Switch", 17, Ui.TEXT, true));
        kt.addView(tv("Fail-closed. If the VPN drops, all internet is blocked "
                + "so your real IP never shows.", 13, Ui.MUTED, false));
        kr.addView(kt, new LinearLayout.LayoutParams(0, -2, 1f));
        killToggle = new Ui.ToggleView(this, ctl.isKillSwitchOn());
        killToggle.setListener(on -> {
            if (on && VpnService.prepare(this) != null)
                startActivityForResult(VpnService.prepare(this), REQ_VPN);
            ctl.setKillSwitch(on);
            toast(on ? "Kill Switch ON — fail-closed from now"
                     : "Kill Switch OFF — internet unblocked");
            refresh();
        });
        kr.addView(killToggle);
        alwaysOnText = tv("", 13, Ui.MUTED, false);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, -2);
        alp.setMargins(0, dp(12), 0, 0);
        killCard.addView(alwaysOnText, alp);
        pillButton(killCard, "Android VPN settings — Always-on + Block", false, v -> {
            try { startActivity(new Intent(Settings.ACTION_VPN_SETTINGS)); }
            catch (Exception e) { toast("Could not open settings: " + e.getMessage()); }
        });
        pillButton(root, "Prove it — Kill Switch Test", true, v -> selectTab(2));
        TextView foot = tv("No ads. No tracking. Profiles stay only on this phone.",
                12.5f, Ui.FAINT, false);
        foot.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(-1, -2);
        flp.setMargins(0, dp(16), 0, 0);
        root.addView(foot, flp);
        return scroll;
    }

    private TextView statCard(LinearLayout row, int icon, String label) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.glassCard(this));
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        c.setElevation(dp(3));
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(new Ui.IconView(this, icon, Ui.ACCENT2),
                new LinearLayout.LayoutParams(dp(20), dp(20)));
        TextView l = tv(label.toUpperCase(Locale.US), 11, Ui.FAINT, true);
        l.setLetterSpacing(0.1f);
        l.setPadding(dp(7), 0, 0, 0);
        top.addView(l);
        c.addView(top);
        TextView value = tv("—", 19, Ui.TEXT, true);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(-1, -2);
        vlp.setMargins(0, dp(7), 0, 0);
        c.addView(value, vlp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        row.addView(c, lp);
        return value;
    }

    private View profileChip(ProfileStore.Profile p, boolean active, boolean withPing) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(active
                ? Ui.gradientPill(this, Ui.dark ? 0xFF1D2036 : 0xFFECEBFF,
                        Ui.dark ? 0xFF141A2A : 0xFFE6F7F4, 18)
                : Ui.glassCard(this));
        row.setPadding(dp(14), dp(13), dp(14), dp(13));
        row.setElevation(dp(2));
        // country code badge
        TextView badge = tv(Ui.countryCode(p.country, p.name), 14, Ui.ON_ACCENT, true);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(Ui.rounded(this, Ui.CARD2, 13)); badge.setTextColor(Ui.TEXT);
        row.addView(badge, new LinearLayout.LayoutParams(dp(46), dp(46)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(13), 0, dp(8), 0);
        texts.addView(tv(p.name, 16.5f, Ui.TEXT, true));
        String ep = Logic.configValue(p.conf, "Endpoint");
        texts.addView(tv((p.country.isEmpty() ? "WireGuard" : p.country)
                + (ep == null ? "" : "  •  " + ep), 12.5f, Ui.MUTED, false));
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
        if (withPing) {
            TextView ping = tv("— ms", 13, Ui.MUTED, true);
            pingViews.put(p.id, ping);
            row.addView(ping);
        }
        if (active) {
            Ui.IconView check = new Ui.IconView(this, Ui.IconView.CHECK, Ui.ACCENT);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(24), dp(24));
            clp.setMargins(dp(8), 0, 0, 0);
            row.addView(check, clp);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(5), 0, dp(5));
        row.setLayoutParams(lp);
        row.setClickable(true);
        row.setOnClickListener(v -> { store.setActive(p.id); refresh(); });
        row.setOnLongClickListener(v -> { profileMenu(p); return true; });
        return row;
    }

    private View emptyState(String title, String sub) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER);
        c.setBackground(Ui.glassCard(this));
        c.setPadding(dp(24), dp(28), dp(24), dp(28));
        Ui.IconView iv = new Ui.IconView(this, Ui.IconView.GLOBE, Ui.FAINT);
        c.addView(iv, new LinearLayout.LayoutParams(dp(52), dp(52)));
        TextView t = tv(title, 17, Ui.TEXT, true);
        t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.setMargins(0, dp(12), 0, dp(4));
        c.addView(t, tlp);
        TextView s = tv(sub, 13.5f, Ui.MUTED, false);
        s.setGravity(Gravity.CENTER);
        c.addView(s);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(6), 0, dp(6));
        c.setLayoutParams(lp);
        return c;
    }

    // ---------------- PROFILES ----------------
    private View buildProfiles() {
        LinearLayout[] holder = new LinearLayout[1];
        ScrollView scroll = pageScroll(holder);
        LinearLayout root = holder[0];
        root.addView(tv("Servers", 26, Ui.TEXT, true));
        root.addView(tv("Pick a country. Long-press a server for options.",
                14, Ui.MUTED, false));

        LinearLayout actions = rowOf(root);
        TextView pingAll = pillButton(actions, "Ping all", false, v -> pingAll());
        actions.removeView(pingAll);
        actions.addView(pingAll, weight(1f, 14));
        TextView fastest = pillButton(actions, "Fastest", true, v -> fastestServer(false));
        actions.removeView(fastest);
        actions.addView(fastest, weight(1f, 14));

        profileList = new LinearLayout(this);
        profileList.setOrientation(LinearLayout.VERTICAL);
        root.addView(profileList);

        sectionTitle(root, "ADD A SERVER");
        LinearLayout importCard = card(root);
        importCard.addView(tv("Import WireGuard profile", 17, Ui.TEXT, true));
        importCard.addView(tv("From Proton free or your own server. The file contains "
                + "your private key — never share it.", 13, Ui.MUTED, false));
        LinearLayout r1 = rowOf(importCard);
        TextView f = pillButton(r1, ".conf file", true, v -> pickFile("text/*", REQ_FILE));
        r1.removeView(f); r1.addView(f, weight(1f, 12));
        TextView q = pillButton(r1, "QR image", false, v -> pickFile("image/*", REQ_QR));
        r1.removeView(q); r1.addView(q, weight(1f, 12));
        LinearLayout r2 = rowOf(importCard);
        TextView pa = pillButton(r2, "Paste config", false, v -> pasteDialog());
        r2.removeView(pa); r2.addView(pa, weight(1f, 10));
        TextView cb = pillButton(r2, "From clipboard", false, v -> importClipboard());
        r2.removeView(cb); r2.addView(cb, weight(1f, 10));
        pillButton(importCard, "How to get a Proton free .conf?", false,
                v -> protonGuide());
        return scroll;
    }

    // ---------------- TOOLS ----------------
    private View buildTools() {
        LinearLayout[] holder = new LinearLayout[1];
        ScrollView scroll = pageScroll(holder);
        LinearLayout root = holder[0];
        root.addView(tv("Tools & Tests", 26, Ui.TEXT, true));
        root.addView(tv("Prove protection with your own eyes.", 14, Ui.MUTED, false));

        sectionTitle(root, "KILL SWITCH PROOF");
        LinearLayout ks = card(root);
        LinearLayout kh = rowOf(ks);
        kh.addView(new Ui.IconView(this, Ui.IconView.SHIELD, Ui.ACCENT),
                new LinearLayout.LayoutParams(dp(30), dp(30)));
        TextView kt = tv("Kill Switch Test", 18, Ui.TEXT, true);
        kt.setPadding(dp(12), 0, 0, 0);
        kh.addView(kt);
        ks.addView(tv("1. Connect, then check IP — it must show the VPN country.\n"
                + "2. Simulate a sudden VPN drop.\n"
                + "3. The app tries to reach the internet — it MUST fail.\n"
                + "4. Reconnect.", 14, Ui.MUTED, false));
        pillButton(ks, "Step 1 — Check IP while connected", true, v -> ksStep1());
        TextView drop = pillButton(ks, "Step 2 — Simulate VPN drop", false, v -> ksStep2());
        drop.setTextColor(Ui.DANGER);
        pillButton(ks, "Step 4 — Reconnect VPN", false, v -> ksStep4());
        ksResult = tv("", 15, Ui.TEXT, true);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.setMargins(0, dp(14), 0, 0);
        ks.addView(ksResult, rlp);

        sectionTitle(root, "LEAK & SPEED");
        LinearLayout leak = card(root);
        leak.addView(tv("IP + DNS Leak Check", 17, Ui.TEXT, true));
        leak.addView(tv("Public IP, the DNS resolver that actually answers, "
                + "and IPv6 block state.", 13.5f, Ui.MUTED, false));
        pillButton(leak, "Run leak check", true, v -> leakCheck());
        leakResult = tv("", 14.5f, Ui.MUTED, false);
        leak.addView(leakResult, rlp);

        LinearLayout speed = card(root);
        speed.addView(tv("Speed & Ping Test", 17, Ui.TEXT, true));
        speed.addView(tv("Real measurement through your current connection. "
                + "Downloads about 10 MB.", 13.5f, Ui.MUTED, false));
        pillButton(speed, "Run speed test", true, v -> speedTest());
        speedResult = tv("", 14.5f, Ui.MUTED, false);
        speed.addView(speedResult, rlp);

        sectionTitle(root, "DATA USAGE");
        LinearLayout usage = card(root);
        usageSummary = tv("", 15, Ui.TEXT, true);
        usage.addView(usageSummary);
        graph = new Ui.GraphView(this);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(-1, dp(150));
        glp.setMargins(0, dp(10), 0, dp(4));
        usage.addView(graph, glp);
        usage.addView(tv("Last 7 days, recorded only on this phone.", 12.5f, Ui.FAINT, false));
        historyList = new LinearLayout(this);
        historyList.setOrientation(LinearLayout.VERTICAL);
        usage.addView(historyList);
        pillButton(usage, "Clear usage history", false, v -> {
            new Usage(this).clear();
            toast("Usage history cleared");
            refreshUsage();
        });

        sectionTitle(root, "CONNECTION LOG");
        LinearLayout logCard = card(root);
        logCard.addView(tv("Connection events only — never your traffic or destinations.",
                13.5f, Ui.MUTED, false));
        pillButton(logCard, "View connection history", false, v -> showLog());
        return scroll;
    }

    // ---------------- SETTINGS ----------------
    private View buildSettings() {
        LinearLayout[] holder = new LinearLayout[1];
        ScrollView scroll = pageScroll(holder);
        LinearLayout root = holder[0];
        root.addView(tv("Settings", 29, Ui.TEXT, true));
        root.addView(tv("Applied when you connect, unless noted.", 14, Ui.MUTED, false));

        sectionTitle(root, "CONNECTION");
        LinearLayout set = card(root);
        TextView dnsBtn = pillButton(set,
                "DNS: " + AppSettings.DNS_NAMES[settings.dnsIndex()], false, v ->
                dialog().setTitle("Choose DNS")
                        .setSingleChoiceItems(AppSettings.DNS_NAMES, settings.dnsIndex(),
                                (d, which) -> {
                                    settings.setDnsIndex(which);
                                    ((TextView) v).setText("DNS: "
                                            + AppSettings.DNS_NAMES[which]);
                                    AppLog.log(this, "DNS set to "
                                            + AppSettings.DNS_NAMES[which]);
                                    d.dismiss();
                                    toast("DNS saved — applies on next connect");
                                }).show());
        TextView mtuBtn = pillButton(set,
                "MTU: " + (settings.mtu() > 0 ? settings.mtu() : "profile default"),
                false, v -> numberDialog("MTU (0 = profile default, typical 1280)",
                        settings.mtu(), val -> {
                            settings.setMtu(val);
                            ((TextView) v).setText("MTU: "
                                    + (val > 0 ? val : "profile default"));
                        }));
        TextView kaBtn = pillButton(set, "Persistent keepalive: "
                + (settings.keepalive() > 0 ? settings.keepalive() + "s" : "profile default"),
                false, v -> numberDialog(
                        "Persistent keepalive seconds (0 = profile default, typical 25)",
                        settings.keepalive(), val -> {
                            settings.setKeepalive(val);
                            ((TextView) v).setText("Persistent keepalive: "
                                    + (val > 0 ? val + "s" : "profile default"));
                        }));
        switchRow(set, Ui.IconView.GAUGE, "Auto MTU (1280)",
                "Avoids fragmentation blackholes on mobile/PPPoE paths",
                settings.autoMtu(), on -> {
                    settings.setAutoMtu(on);
                    toast("Auto MTU " + (on ? "ON" : "OFF") + " — next connect");
                });
        divider(set);
        switchRow(set, Ui.IconView.BOLT, "Automatic failover",
                "If a server dies, switch to the next fastest saved server. "
                        + "Kill Switch blocks traffic during the switch.",
                settings.autoFailover(), on -> {
                    settings.setAutoFailover(on);
                    toast("Failover " + (on ? "ON" : "OFF"));
                });
        divider(set);
        switchRow(set, Ui.IconView.WIFI, "LAN bypass",
                "Local devices (printer, router) stay reachable outside the VPN",
                settings.lanBypass(), on -> {
                    settings.setLanBypass(on);
                    toast("LAN bypass " + (on ? "ON" : "OFF") + " — next connect");
                });
        divider(set);
        switchRow(set, Ui.IconView.SHIELD, "Block IPv6 leaks",
                "Force IPv6 into the tunnel so it cannot leak outside",
                settings.blockIpv6(), on -> {
                    settings.setBlockIpv6(on);
                    toast("IPv6 block " + (on ? "ON" : "OFF") + " — next connect");
                });

        sectionTitle(root, "AUTO-PROTECTION");
        LinearLayout wifi = card(root);
        switchRow(wifi, Ui.IconView.WIFI, "Auto-connect on untrusted Wi-Fi",
                "Pauses on trusted networks. Location permission reads the Wi-Fi "
                        + "name; without it every Wi-Fi is untrusted (safer).",
                settings.autoWifi(), on -> {
                    settings.setAutoWifi(on);
                    if (on && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                            != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.NEARBY_WIFI_DEVICES}, 5);
                    }
                    WifiMonitorService.sync(this);
                    toast("Auto Wi-Fi protection " + (on ? "ON" : "OFF"));
                    refreshWifiStatus();
                });
        pillButton(wifi, "Trust current Wi-Fi", false, v -> {
            String ssid = WifiMonitorService.currentSsid(this);
            if (ssid == null) {
                toast("Wi-Fi name not visible — connect to Wi-Fi and allow location");
                return;
            }
            Set<String> s = settings.trustedSsids();
            s.add(ssid);
            settings.setTrustedSsids(s);
            AppLog.log(this, "Trusted Wi-Fi added: " + ssid);
            toast("Trusted: " + ssid);
            refreshWifiStatus();
        });
        pillButton(wifi, "Clear trusted Wi-Fi list", false, v -> {
            settings.setTrustedSsids(new HashSet<>());
            toast("Trusted list cleared");
            refreshWifiStatus();
        });
        wifiStatus = tv("", 13.5f, Ui.MUTED, false);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(-1, -2);
        wlp.setMargins(0, dp(12), 0, 0);
        wifi.addView(wifiStatus, wlp);
        refreshWifiStatus();

        sectionTitle(root, "BACKGROUND RELIABILITY");
        LinearLayout bg = card(root);
        boolean exempt = isBatteryExempt();
        bg.addView(tv(exempt
                ? "Battery optimization: exempt — Android will not kill the VPN in background."
                : "Battery optimization: NOT exempt. iQOO/vivo may kill the VPN "
                        + "in background and break net in other apps.",
                14, exempt ? Ui.ACCENT2 : Ui.AMBER, true));
        if (!exempt) pillButton(bg, "Allow unrestricted battery (recommended)", true,
                v -> requestBatteryExempt());
        pillButton(bg, "Autostart guide (iQOO / vivo)", false, v -> dialog()
                .setTitle("Keep Shahriar VPN alive")
                .setMessage("1. Settings → Battery → Background power consumption "
                        + "management → Shahriar VPN → Allow background high power use.\n\n"
                        + "2. Settings → Apps → Shahriar VPN → Permissions → "
                        + "Autostart → ON.\n\n"
                        + "3. Recent apps screen: long-press Shahriar VPN card → Lock.\n\n"
                        + "Menu names vary by OriginOS version; search Settings for "
                        + "\"autostart\" and \"background\".")
                .setPositiveButton("Got it", null).show());
        switchRow(bg, Ui.IconView.CLOCK, "Start on boot",
                "Reconnect last server after restart, Kill Switch first",
                settings.startOnBoot(), on -> {
                    settings.setStartOnBoot(on);
                    toast("Start on boot " + (on ? "ON" : "OFF"));
                });

        sectionTitle(root, "APP");
        LinearLayout app = card(root);
        switchRow(app, Ui.IconView.LOCK, "App lock",
                "Require fingerprint / PIN / pattern (device credential) to open",
                prefs.getBoolean("app_lock", false), on -> {
                    KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
                    if (on && (km == null || !km.isDeviceSecure())) {
                        toast("Set a phone PIN/pattern/fingerprint first, then enable");
                        selectTab(3);
                        return;
                    }
                    prefs.edit().putBoolean("app_lock", on).apply();
                    toast("App lock " + (on ? "ON" : "OFF"));
                });
        divider(app);
        switchRow(app, Ui.IconView.BOLT, "Status notification",
                "Live status with Connect / Disconnect action",
                prefs.getBoolean("status_notification", true), on -> {
                    prefs.edit().putBoolean("status_notification", on).apply();
                    if (on && Build.VERSION.SDK_INT >= 33
                            && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                            != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{
                                Manifest.permission.POST_NOTIFICATIONS}, 6);
                    }
                    if (!on) Notify.cancel(this);
                    else refresh();
                    toast("Status notification " + (on ? "ON" : "OFF"));
                });
        divider(app);
        String[] themes = {"System (premium dark default)", "Dark", "Light"};
        int themeIdx = prefs.getInt("theme", 0);
        pillButton(app, "Theme: " + themes[themeIdx], false, v ->
                dialog().setTitle("Theme")
                        .setSingleChoiceItems(themes, prefs.getInt("theme", 0), (d, which) -> {
                            prefs.edit().putInt("theme", which).apply();
                            d.dismiss();
                            recreate();
                        }).show());
        pillButton(app, "Android VPN settings — Always-on + Block", false, v -> {
            try { startActivity(new Intent(Settings.ACTION_VPN_SETTINGS)); }
            catch (Exception e) { toast("Could not open settings: " + e.getMessage()); }
        });
        TextView ver = tv("Shahriar VPN v1.2.0  •  WireGuard  •  No ads, no tracking",
                12.5f, Ui.FAINT, false);
        ver.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(-1, -2);
        vlp.setMargins(0, dp(18), 0, 0);
        root.addView(ver, vlp);
        return scroll;
    }

    private boolean isBatteryExempt() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager)
                    getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception e) { return false; }
    }

    private void requestBatteryExempt() {
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception e2) {
                toast("Open Settings → Battery → Shahriar VPN → Unrestricted");
            }
        }
    }

    // ---------------- refresh / state ----------------
    private void refresh() {
        boolean up = ctl.isTunnelUp();
        boolean blocked = ctl.isBlocked();
        ProfileStore.Profile active = store.byId(store.activeId());
        if (hero != null) {
            int health = ctl.health();
            boolean stale = health == VpnController.HEALTH_STALE;
            hero.setState(health == VpnController.HEALTH_CONNECTED ? Ui.HeroView.ON
                    : blocked || stale ? Ui.HeroView.BLOCKED
                    : connecting ? Ui.HeroView.CONNECTING : Ui.HeroView.OFF);
            statusTitle.setText(health == VpnController.HEALTH_CONNECTED ? "Connected"
                    : stale ? "Reconnecting…"
                    : blocked ? "Blocked"
                    : connecting ? "Connecting…" : "Disconnected");
            statusTitle.setTextColor(health == VpnController.HEALTH_CONNECTED ? Ui.ACCENT2
                    : stale ? Ui.AMBER : blocked ? Ui.DANGER : Ui.TEXT);
            if (healthText != null) {
                long age = ctl.handshakeAgeSec();
                long ping = active == null ? -1 : prefs.getLong("ping_" + active.id, -1);
                int score = health == VpnController.HEALTH_CONNECTED
                        ? Logic.healthScore(Math.max(0, age), ping, 1) : 0;
                healthText.setText(
                        "State: " + (health == VpnController.HEALTH_CONNECTED ? "Healthy"
                                : stale ? "Problem — server not answering, auto-switching"
                                : blocked ? "Blocked by Kill Switch" : "Off")
                        + "\nHandshake: " + (age < 0 ? "none yet" : age + "s ago")
                        + "   •   Ping: " + (ping < 0 ? "not measured" : ping + " ms")
                        + "\nNetwork: " + ctl.networkType()
                        + "   •   Last reconnect: " + (ctl.lastReconnectMs() == 0 ? "never"
                                : new SimpleDateFormat("HH:mm:ss", Locale.US)
                                        .format(new Date(ctl.lastReconnectMs())))
                        + (health == VpnController.HEALTH_CONNECTED
                                ? "\nHealth score: " + score + "/100" : ""));
            }
            statusSub.setText(active == null
                    ? "Import a server profile to get started"
                    : (up ? "Protected via " : blocked
                            ? "Kill Switch is holding your traffic — reconnect via "
                            : "Tap the ring to connect via ")
                      + active.name
                      + (active.country.isEmpty() ? "" : "  •  " + active.country));
            if (killToggle != null && killToggle.isOn() != ctl.isKillSwitchOn())
                killToggle.setOn(ctl.isKillSwitchOn(), false);
            boolean revoked = prefs.getBoolean("kill_revoked", false);
            if (blocked || revoked) {
                killBanner.setVisibility(View.VISIBLE);
                killState.setText(blocked
                        ? "Kill Switch blocking internet — real IP hidden. "
                          + "Reconnect, or turn Kill Switch off below."
                        : "Warning: another VPN/system removed the Kill Switch. "
                          + "Enable Block connections without VPN in Android settings.");
            } else killBanner.setVisibility(View.GONE);
            alwaysOnText.setText("Android Always-on: " + (ctl.isAlwaysOn() ? "ON" : "OFF")
                    + "   •   Block without VPN: " + (ctl.isLockdown() ? "ON" : "OFF")
                    + "\nFor best protection keep both ON.");
            renderHomeProfiles(active);
            if (!up && ctl.lastError() != null && statHandshake != null)
                statHandshake.setText("Error");
        }
        if (profileList != null && tab == 1) renderProfileList(active);
        if (graph != null && tab == 2) refreshUsage();
        Notify.update(this,
                ctl.health() == VpnController.HEALTH_CONNECTED ? "Shahriar VPN — Connected"
                        : ctl.health() == VpnController.HEALTH_STALE
                            ? "Shahriar VPN — Reconnecting"
                        : blocked ? "Shahriar VPN — Blocked by Kill Switch"
                        : "Shahriar VPN — Off",
                up && active != null ? active.name + "  •  tap to open"
                        : blocked ? "Internet blocked so your real IP never leaks"
                        : "Tap Connect to protect your connection", up);
    }

    private void renderHomeProfiles(ProfileStore.Profile active) {
        if (homeProfiles == null) return;
        homeProfiles.removeAllViews();
        List<ProfileStore.Profile> all = store.list();
        if (all.isEmpty()) {
            homeProfiles.addView(emptyState("No server yet",
                    "Add a Proton free or your own WireGuard profile in the Servers tab."));
            return;
        }
        for (ProfileStore.Profile p : all)
            homeProfiles.addView(profileChip(p,
                    active != null && active.id.equals(p.id), false));
    }

    private void renderProfileList(ProfileStore.Profile active) {
        profileList.removeAllViews();
        pingViews.clear();
        List<ProfileStore.Profile> all = store.list();
        if (all.isEmpty()) {
            profileList.addView(emptyState("No servers added",
                    "Import a .conf file, QR image, or paste a config below."));
            return;
        }
        for (ProfileStore.Profile p : all)
            profileList.addView(profileChip(p,
                    active != null && active.id.equals(p.id), true));
        TextView hint = tv("Ping = reachability of the server endpoint from your "
                + "current network (lower is better).", 12.5f, Ui.FAINT, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(dp(4), dp(10), dp(4), 0);
        profileList.addView(hint, lp);
    }

    private void refreshUsage() {
        Usage usage = new Usage(this);
        String[] labels = new String[7];
        long[] days = usage.last7Days(labels);
        graph.setData(days, labels);
        List<Usage.Session> sessions = usage.sessions();
        usageSummary.setText("Total recorded: " + Logic.formatBytes(usage.totalBytes())
                + "  •  " + sessions.size() + " sessions");
        historyList.removeAllViews();
        if (sessions.isEmpty()) {
            historyList.addView(tv("No sessions recorded yet — connect once and "
                    + "your usage history will appear here.", 13.5f, Ui.MUTED, false));
            return;
        }
        SimpleDateFormat df = new SimpleDateFormat("dd MMM, HH:mm", Locale.US);
        for (int i = sessions.size() - 1, shown = 0; i >= 0 && shown < 8; i--, shown++) {
            Usage.Session s = sessions.get(i);
            long mins = Math.max(1, (s.endMs - s.startMs) / 60000);
            TextView row = tv(df.format(new Date(s.startMs)) + "  •  "
                    + (s.profile.isEmpty() ? "VPN" : s.profile) + "  •  " + mins + " min\n"
                    + "↓ " + Logic.formatBytes(s.rx) + "   ↑ " + Logic.formatBytes(s.tx),
                    13.5f, Ui.MUTED, false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(0, dp(8), 0, 0);
            historyList.addView(row, lp);
        }
    }

    private void refreshWifiStatus() {
        if (wifiStatus == null) return;
        String ssid = WifiMonitorService.currentSsid(this);
        Set<String> trusted = settings.trustedSsids();
        wifiStatus.setText("Current Wi-Fi: "
                + (ssid == null ? "(unknown / not on Wi-Fi)" : ssid)
                + "\nTrusted: " + (trusted.isEmpty() ? "(none)"
                : AppSettings.joinSsids(trusted)));
    }

    private void startPolling() {
        polling = true;
        Executors.newSingleThreadExecutor().execute(() -> {
            while (polling) {
                try {
                    if (ctl.isTunnelUp() && statDown != null) {
                        Statistics s = ctl.statistics();
                        if (s != null) {
                            long hs = 0;
                            for (com.wireguard.crypto.Key k : s.peers()) {
                                Statistics.PeerStats ps = s.peer(k);
                                if (ps != null)
                                    hs = Math.max(hs, ps.latestHandshakeEpochMillis());
                            }
                            long started = ctl.sessionStartMs();
                            long secs = started > 0
                                    ? (System.currentTimeMillis() - started) / 1000 : 0;
                            String session = String.format(Locale.US, "%02d:%02d:%02d",
                                    secs / 3600, (secs % 3600) / 60, secs % 60);
                            String down = Logic.formatBytes(s.totalRx());
                            String upv = Logic.formatBytes(s.totalTx());
                            String handshake = Logic.handshakeAge(
                                    hs, System.currentTimeMillis());
                            ui.post(() -> {
                                if (statDown != null) {
                                    statDown.setText(down);
                                    statUp.setText(upv);
                                    statSession.setText(session);
                                    statHandshake.setText(handshake);
                                }
                            });
                        }
                    }
                    Thread.sleep(1000);
                } catch (Exception ignored) { }
            }
        });
    }

    // ---------------- connect / ping / fastest ----------------
    private void onConnectTap() {
        if (ctl.isTunnelUp()) { ctl.disconnect(); refresh(); return; }
        ProfileStore.Profile active = store.byId(store.activeId());
        if (active == null) {
            toast("Import a server profile first");
            selectTab(1);
            return;
        }
        Intent consent = VpnService.prepare(this);
        if (consent != null) {
            startActivityForResult(consent, REQ_VPN);
            toast("Allow the Android VPN permission, then tap Connect again");
            return;
        }
        connecting = true;
        refresh();
        ctl.connect(active);
        ui.postDelayed(() -> { connecting = false; refresh(); }, 6000);
    }

    private long pingProfile(ProfileStore.Profile p) {
        String ep = Logic.configValue(p.conf, "Endpoint");
        if (ep == null) return -1;
        String host = ep;
        int colon = ep.lastIndexOf(':');
        if (colon > 0) host = ep.substring(0, colon);
        host = host.replace("[", "").replace("]", "").trim();
        long best = -1;
        for (int i = 0; i < 2; i++) {
            long t0 = System.nanoTime();
            try (Socket sock = new Socket()) {
                sock.connect(new InetSocketAddress(
                        InetAddress.getByName(host), 443), 2500);
                long ms = (System.nanoTime() - t0) / 1000000;
                if (best < 0 || ms < best) best = ms;
            } catch (Exception e) {
                try {
                    long t1 = System.nanoTime();
                    if (InetAddress.getByName(host).isReachable(2500)) {
                        long ms = (System.nanoTime() - t1) / 1000000;
                        if (best < 0 || ms < best) best = ms;
                    }
                } catch (Exception ignored) { }
            }
        }
        return best;
    }

    private void pingAll() {
        List<ProfileStore.Profile> all = store.list();
        if (all.isEmpty()) { toast("No servers to ping"); return; }
        toast("Pinging " + all.size() + " servers…");
        Executors.newSingleThreadExecutor().execute(() -> {
            for (ProfileStore.Profile p : all) {
                long ms = pingProfile(p);
                if (ms >= 0) prefs.edit().putLong("ping_" + p.id, ms).apply();
                ui.post(() -> {
                    TextView v = pingViews.get(p.id);
                    if (v != null) {
                        v.setText(ms < 0 ? "no reply" : ms + " ms");
                        v.setTextColor(ms < 0 ? Ui.DANGER
                                : ms < 80 ? Ui.ACCENT : ms < 180 ? Ui.AMBER : Ui.DANGER);
                    }
                });
            }
        });
    }

    private void fastestServer(boolean fromHome) {
        List<ProfileStore.Profile> all = store.list();
        if (all.isEmpty()) {
            toast("Import a server profile first");
            selectTab(1);
            return;
        }
        toast("Finding the fastest server…");
        Executors.newSingleThreadExecutor().execute(() -> {
            ProfileStore.Profile best = null;
            long bestMs = Long.MAX_VALUE;
            for (ProfileStore.Profile p : all) {
                long ms = pingProfile(p);
                if (ms >= 0) prefs.edit().putLong("ping_" + p.id, ms).apply();
                long shown = ms;
                ui.post(() -> {
                    TextView v = pingViews.get(p.id);
                    if (v != null) v.setText(shown < 0 ? "no reply" : shown + " ms");
                });
                if (ms >= 0 && ms < bestMs) { bestMs = ms; best = p; }
            }
            ProfileStore.Profile chosen = best;
            long chosenMs = bestMs;
            ui.post(() -> {
                if (chosen == null) {
                    toast("No server replied — check your internet and try again");
                    return;
                }
                store.setActive(chosen.id);
                AppLog.log(this, "Fastest server: " + chosen.name
                        + " (" + chosenMs + " ms)");
                toast("Fastest: " + chosen.name + " — " + chosenMs + " ms");
                if (fromHome) selectTab(0); else refresh();
            });
        });
    }

    // ---------------- import / profiles ----------------
    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req == REQ_LOCK) {
            if (result != RESULT_OK) finish();
            return;
        }
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (req == REQ_FILE) readText(uri, this::importConf);
        else if (req == REQ_QR) decodeQr(uri);
    }

    private void pickFile(String type, int req) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.setType(type);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        try { startActivityForResult(i, req); }
        catch (Exception e) { toast("Could not open file picker: " + e.getMessage()); }
    }

    private interface TextCb { void onText(String t); }

    private void readText(Uri uri, TextCb cb) {
        Executors.newSingleThreadExecutor().execute(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri);
                 BufferedReader r = new BufferedReader(
                         new InputStreamReader(in, StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = r.readLine()) != null) sb.append(line).append('\n');
                ui.post(() -> cb.onText(sb.toString()));
            } catch (Exception e) {
                ui.post(() -> toast("Could not read file: " + e.getMessage()));
            }
        });
    }

    private void decodeQr(Uri uri) {
        Executors.newSingleThreadExecutor().execute(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                Bitmap bmp = BitmapFactory.decodeStream(in);
                if (bmp == null) throw new Exception("could not read image");
                int w = bmp.getWidth(), h = bmp.getHeight();
                int[] pixels = new int[w * h];
                bmp.getPixels(pixels, 0, w, 0, 0, w, h);
                BinaryBitmap bb = new BinaryBitmap(new HybridBinarizer(
                        new RGBLuminanceSource(w, h, pixels)));
                String text = new MultiFormatReader().decode(bb).getText();
                ui.post(() -> importConf(text));
            } catch (Exception e) {
                ui.post(() -> toast("Could not read QR — use a clearer image or the .conf file"));
            }
        });
    }

    private void importClipboard() {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        ClipData clip = cm == null ? null : cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            toast("Clipboard is empty — copy a WireGuard config first");
            return;
        }
        CharSequence text = clip.getItemAt(0).coerceToText(this);
        if (text == null) { toast("Clipboard has no text config"); return; }
        importConf(text.toString());
    }

    private void pasteDialog() {
        EditText input = styledInput("[Interface]\nPrivateKey = ...\n[Peer]\n...", "");
        input.setMinLines(8);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        LinearLayout box = dialogBox();
        box.addView(input);
        dialog().setTitle("Paste WireGuard config").setView(box)
                .setPositiveButton("Import", (d, w) -> importConf(input.getText().toString()))
                .setNegativeButton("Cancel", null).show();
    }

    private LinearLayout dialogBox() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(10), dp(22), dp(4));
        return box;
    }

    private void importConf(String conf) {
        if (!Logic.looksLikeWireGuardConfig(conf)) {
            toast("This does not look like a WireGuard config — it needs [Interface] and [Peer]");
            return;
        }
        try {
            Config.parse(new ByteArrayInputStream(conf.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            toast("Config error: " + e.getMessage());
            return;
        }
        String endpoint = Logic.configValue(conf, "Endpoint");
        String guessed = Logic.guessCountry(endpoint);
        EditText nameIn = styledInput("Profile name",
                guessed.isEmpty() ? "My VPN" : guessed + " VPN");
        EditText countryIn = styledInput("Country (e.g. Singapore)", guessed);
        LinearLayout box = dialogBox();
        box.addView(tv("Profile name", 13, Ui.MUTED, true));
        box.addView(nameIn);
        box.addView(tv("Country", 13, Ui.MUTED, true));
        box.addView(countryIn);
        dialog().setTitle("Save profile").setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    try {
                        ProfileStore.Profile p = store.add(
                                nameIn.getText().toString().trim(),
                                countryIn.getText().toString().trim(), conf);
                        store.setActive(p.id);
                        toast("Profile added — tap the ring to connect");
                        selectTab(0);
                    } catch (Exception e) { toast("Save failed: " + e.getMessage()); }
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void profileMenu(ProfileStore.Profile p) {
        String[] items = {"Select server", "Rename / country", "Exclude apps from VPN",
                "Export as QR code", "Copy config (private key!)", "Delete"};
        dialog().setTitle(p.name).setItems(items, (d, which) -> {
            if (which == 0) { store.setActive(p.id); refresh(); }
            else if (which == 1) renameDialog(p);
            else if (which == 2) splitTunnelDialog(p);
            else if (which == 3) exportQr(p);
            else if (which == 4) copyConfig(p);
            else dialog().setTitle("Delete profile?")
                    .setMessage(p.name + " profile will be deleted.")
                    .setPositiveButton("Delete", (dd, w) -> {
                        if (ctl.isTunnelUp() && p.id.equals(ctl.currentProfileId()))
                            ctl.disconnect();
                        store.delete(p);
                        refresh();
                    })
                    .setNegativeButton("Cancel", null).show();
        }).show();
    }

    private void exportQr(ProfileStore.Profile p) {
        dialog().setTitle("Export profile as QR?")
                .setMessage("This QR code contains your PRIVATE KEY. Anyone who scans "
                        + "it can use your VPN profile. Only show it to your own device.")
                .setPositiveButton("Show QR", (d, w) -> {
                    try {
                        int size = 720;
                        BitMatrix matrix = new QRCodeWriter().encode(
                                p.conf, BarcodeFormat.QR_CODE, size, size);
                        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565);
                        for (int x = 0; x < size; x++)
                            for (int y = 0; y < size; y++)
                                bmp.setPixel(x, y, matrix.get(x, y)
                                        ? Color.BLACK : Color.WHITE);
                        ImageView iv = new ImageView(this);
                        iv.setImageBitmap(bmp);
                        iv.setPadding(dp(18), dp(18), dp(18), dp(18));
                        dialog().setTitle(p.name + " — private, do not share")
                                .setView(iv)
                                .setPositiveButton("Close", null).show();
                    } catch (Exception e) {
                        toast("QR export failed: " + e.getMessage());
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void copyConfig(ProfileStore.Profile p) {
        dialog().setTitle("Copy config?")
                .setMessage("The config contains your PRIVATE KEY. Only paste it into "
                        + "your own WireGuard client, and clear your clipboard after.")
                .setPositiveButton("Copy", (d, w) -> {
                    ClipboardManager cm = (ClipboardManager)
                            getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("WireGuard config", p.conf));
                        toast("Config copied — clear clipboard after use");
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void renameDialog(ProfileStore.Profile p) {
        EditText nameIn = styledInput("Name", p.name);
        EditText countryIn = styledInput("Country", p.country);
        LinearLayout box = dialogBox();
        box.addView(tv("Name", 13, Ui.MUTED, true));
        box.addView(nameIn);
        box.addView(tv("Country", 13, Ui.MUTED, true));
        box.addView(countryIn);
        dialog().setTitle("Rename / country").setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    p.name = nameIn.getText().toString().trim();
                    p.country = countryIn.getText().toString().trim();
                    try { store.save(p); } catch (Exception e) { toast(e.getMessage()); }
                    refresh();
                }).setNegativeButton("Cancel", null).show();
    }

    private void splitTunnelDialog(ProfileStore.Profile p) {
        toast("Loading app list…");
        Executors.newSingleThreadExecutor().execute(() -> {
            PackageManager pm = getPackageManager();
            Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> apps = pm.queryIntentActivities(main, 0);
            List<String> names = new ArrayList<>(), pkgs = new ArrayList<>();
            for (ResolveInfo ri : apps) {
                String pkg = ri.activityInfo.packageName;
                if (pkg.equals(getPackageName()) || pkgs.contains(pkg)) continue;
                pkgs.add(pkg);
                names.add(ri.loadLabel(pm).toString());
            }
            List<String> excluded = Logic.excludedApps(p.conf);
            boolean[] checked = new boolean[pkgs.size()];
            for (int i = 0; i < pkgs.size(); i++) checked[i] = excluded.contains(pkgs.get(i));
            ui.post(() -> dialog().setTitle("Apps that bypass the VPN")
                    .setMultiChoiceItems(names.toArray(new String[0]), checked,
                            (d, which, isChecked) -> checked[which] = isChecked)
                    .setPositiveButton("Save", (d, w) -> {
                        List<String> sel = new ArrayList<>();
                        for (int i = 0; i < pkgs.size(); i++)
                            if (checked[i]) sel.add(pkgs.get(i));
                        p.conf = Logic.withExcludedApps(p.conf, sel);
                        try {
                            Config.parse(new ByteArrayInputStream(
                                    p.conf.getBytes(StandardCharsets.UTF_8)));
                            store.save(p);
                            toast(sel.size() + " apps excluded from VPN. "
                                    + "Applies from the next connection.");
                        } catch (Exception e) { toast("Save failed: " + e.getMessage()); }
                        refresh();
                    })
                    .setNegativeButton("Cancel", null).show());
        });
    }

    private void protonGuide() {
        dialog().setTitle("How to get a Proton free .conf")
                .setMessage("1. Create a free account at account.protonvpn.com (no card needed).\n\n"
                        + "2. Go to Downloads → WireGuard configuration.\n\n"
                        + "3. Choose Free config, pick a country (Singapore, Japan, USA, "
                        + "Canada and more), platform Android, VPN Accelerator ON, "
                        + "port forwarding OFF, then Create/Download.\n\n"
                        + "4. Come back here and import the .conf file.\n\n"
                        + "5. Tap the ring to connect. With Kill Switch ON, your real IP "
                        + "will not leak even if the VPN drops.\n\n"
                        + "Remember: the .conf file contains your private key — never share it.")
                .setPositiveButton("Got it", null).show();
    }

    // ---------------- checks & tests ----------------
    private void checkIp() {
        ipValue.setText("Checking…");
        Executors.newSingleThreadExecutor().execute(() -> {
            NetCheck.IpInfo info = NetCheck.publicIp();
            ui.post(() -> {
                if (info.error != null) {
                    ipValue.setText("No internet / blocked");
                    ipSub.setText("IP check failed — Kill Switch may be blocking. ("
                            + info.error + ")");
                } else {
                    ipValue.setText(info.ip);
                    ipSub.setText(info.country
                            + (info.city.isEmpty() ? "" : " (" + info.city + ")")
                            + (info.org.isEmpty() ? "" : "  •  " + info.org));
                }
            });
        });
    }

    private void ksStep1() {
        if (!ctl.isTunnelUp()) {
            ksResult.setTextColor(Ui.DANGER);
            ksResult.setText("VPN is not connected. Go to Home, tap the ring first.");
            return;
        }
        ksResult.setTextColor(Ui.MUTED);
        ksResult.setText("Step 1: checking public IP…");
        Executors.newSingleThreadExecutor().execute(() -> {
            NetCheck.IpInfo info = NetCheck.publicIp();
            ui.post(() -> {
                if (info.error != null) {
                    ksResult.setTextColor(Ui.DANGER);
                    ksResult.setText("Step 1 failed: " + info.error);
                } else {
                    ksResult.setTextColor(Ui.ACCENT);
                    ksResult.setText("Step 1 ✓ Public IP: " + info.ip + " — " + info.country
                            + (info.city.isEmpty() ? "" : " (" + info.city + ")")
                            + "\nThis is the VPN server's IP, not yours. Now Step 2.");
                    AppLog.log(this, "Kill switch test step 1: IP " + info.ip
                            + " (" + info.country + ")");
                }
            });
        });
    }

    private void ksStep2() {
        if (!ctl.isKillSwitchOn()) {
            ksResult.setTextColor(Ui.DANGER);
            ksResult.setText("Kill Switch is OFF. Turn it ON on Home first — "
                    + "the test only proves protection when it is armed.");
            return;
        }
        if (!ctl.isTunnelUp()) {
            ksResult.setTextColor(Ui.DANGER);
            ksResult.setText("VPN is not connected. Connect, run Step 1, then Step 2.");
            return;
        }
        ksResult.setTextColor(Ui.MUTED);
        ksResult.setText("Step 2: simulating sudden drop…\nStep 3: trying to reach the internet…");
        AppLog.log(this, "Kill switch test: simulating drop");
        ctl.disconnect();
        Executors.newSingleThreadExecutor().execute(() -> {
            try { Thread.sleep(2500); } catch (InterruptedException ignored) { }
            NetCheck.IpInfo info = NetCheck.publicIp();
            long ping = NetCheck.pingMs();
            ui.post(() -> {
                if (info.error != null && ping < 0) {
                    ksResult.setTextColor(Ui.ACCENT);
                    ksResult.setText("Step 3 ✓ BLOCKED — no internet, real IP hidden.\n"
                            + "The IP check failed exactly as it must (" + info.error + ").\n"
                            + "Your real IP was never exposed. Now Step 4.");
                    AppLog.log(this, "Kill switch test PASSED: traffic blocked after drop");
                } else {
                    ksResult.setTextColor(Ui.DANGER);
                    ksResult.setText("⚠ LEAK WARNING: internet still works after the drop!"
                            + (info.ip.isEmpty() ? "" : "\nVisible IP: " + info.ip
                            + " (" + info.country + ")")
                            + "\nTurn ON Android Settings → VPN → Shahriar VPN → "
                            + "\"Block connections without VPN\" and test again.");
                    AppLog.log(this, "Kill switch test FAILED: internet reachable after drop");
                }
                refresh();
            });
        });
    }

    private void ksStep4() {
        ProfileStore.Profile p = store.byId(store.activeId());
        if (p == null) { toast("No profile selected"); return; }
        if (VpnService.prepare(this) != null) {
            toast("Allow the Android VPN permission on Home first");
            return;
        }
        ksResult.setTextColor(Ui.MUTED);
        ksResult.setText("Step 4: reconnecting…");
        ctl.connect(p);
        ui.postDelayed(() -> {
            ksResult.setTextColor(ctl.isTunnelUp() ? Ui.ACCENT : Ui.DANGER);
            ksResult.setText(ctl.isTunnelUp()
                    ? "Step 4 ✓ Reconnected. Kill switch test complete."
                    : "Reconnecting… check Home. "
                      + (ctl.lastError() == null ? "" : ctl.lastError()));
            refresh();
        }, 4000);
    }

    private void leakCheck() {
        leakResult.setText("Checking…");
        Executors.newSingleThreadExecutor().execute(() -> {
            NetCheck.IpInfo info = NetCheck.publicIp();
            String dns = NetCheck.dnsResolver();
            ProfileStore.Profile p = store.byId(store.activeId());
            String confDns = p == null ? null
                    : Logic.configValue(settings.applyTo(p.conf), "DNS");
            ui.post(() -> {
                StringBuilder sb = new StringBuilder();
                sb.append("VPN: ").append(ctl.isTunnelUp() ? "Connected ✓"
                        : ctl.isBlocked() ? "Blocked by kill switch" : "Off");
                if (info.error != null)
                    sb.append("\nPublic IP: check failed (").append(info.error).append(")");
                else sb.append("\nPublic IP: ").append(info.ip).append(" — ")
                        .append(info.country)
                        .append(info.city.isEmpty() ? "" : " (" + info.city + ")")
                        .append(info.org.isEmpty() ? "" : "\nNetwork: " + info.org);
                sb.append("\n").append(dns);
                if (confDns != null) sb.append("\nConfigured DNS: ").append(confDns);
                sb.append("\nIPv6 block: ").append(settings.blockIpv6() ? "ON" : "OFF");
                leakResult.setText(sb.toString());
                AppLog.log(this, "Leak check: IP "
                        + (info.ip.isEmpty() ? "failed" : info.ip) + ", " + dns);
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
                                : String.format(Locale.US, "%.1f Mbps", mbps))
                        + "\nMeasured " + (ctl.isTunnelUp() ? "through the VPN."
                                : "without VPN (direct connection)."));
                AppLog.log(this, "Speed test: ping " + ping + " ms, download "
                        + String.format(Locale.US, "%.1f", mbps) + " Mbps");
            });
        });
    }

    private void showLog() {
        TextView t = tv(AppLog.read(this), 13, Ui.TEXT, false);
        t.setPadding(dp(22), dp(12), dp(22), dp(12));
        ScrollView sv = new ScrollView(this);
        sv.addView(t);
        dialog().setTitle("Connection history").setView(sv)
                .setPositiveButton("Close", null)
                .setNeutralButton("Clear log", (d, w) -> {
                    AppLog.clear(this);
                    toast("Log cleared");
                }).show();
    }

    private interface NumCb { void onValue(int v); }

    private void numberDialog(String title, int current, NumCb cb) {
        EditText input = styledInput("Number", String.valueOf(current));
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setSelection(input.getText().length());
        LinearLayout box = dialogBox();
        box.addView(input);
        dialog().setTitle(title).setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    try {
                        int v = Integer.parseInt(input.getText().toString().trim());
                        cb.onValue(Math.max(0, v));
                        toast("Saved — applies on next connect");
                    } catch (Exception e) { toast("Enter a number"); }
                })
                .setNegativeButton("Cancel", null).show();
    }
}
