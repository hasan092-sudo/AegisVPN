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
import android.widget.ProgressBar;
import android.widget.SeekBar;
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
 * Aegis VPN v1.7.0 — professional rebuild: details/sort/recent/diagnostics/guide.
 * Bottom navigation: Home / Profiles / Tools / Settings.
 * Every v1.0 feature kept wired; premium client features added for real.
 */
public final class MainActivity extends Activity {
    private static final int REQ_VPN = 1, REQ_FILE = 2, REQ_QR = 3, REQ_LOCK = 4, REQ_BACKUP = 7, REQ_FILES = 8, REQ_QR_CAM = 9, REQ_ZIP = 10;
    public static final String VERSION = "1.9.6";
    private static final String[] TAB_NAMES = {"Home", "Servers", "Tools", "Settings"};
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
    private FrameLayout rootFrame;
    private LinearLayout mainCol;
    private View guideOverlay;
    private View subOverlay;
    private String subKind = "";
    private int subScroll = 0;
    private ScrollView subScrollView;
    private LinearLayout guideStepsBox;
    private TextView guideProgressText;
    private ProgressBar guideProgressBar;
    private LinearLayout navBar;
    private final List<View> navItems = new ArrayList<>();
    // Home refs
    private Ui.HeroView hero;
    private TextView statusTitle, statusSub, ipValue, ipSub;
    private TextView statDown, statUp, statSession, statHandshake;
    private LinearLayout homeProfiles, killBanner, homeActions;
    private TextView speedTip;
    private String homeProfilesSig = "";
    private int pollGeneration = 0;
    private String homeActionState = "";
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
    private String profileQuery = "";
    private boolean selectMode = false;
    private final Set<String> selectedIds = new HashSet<>();
    private LinearLayout batchBar;
    private long lastUnlockMs = 0;
    private String profileListSig = "";
    private long lastUsageRefreshMs = 0;
    /** One shared background pool: no per-task executor/thread leak. */
    private static final java.util.concurrent.ExecutorService BG =
            Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "aegis-bg"); t.setDaemon(true); return t;
            });
    private static final java.util.concurrent.ExecutorService POLL_EXEC =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "vpn-stats"); t.setDaemon(true); return t;
            });
    private boolean lockPending = false;
    private int pendingTab = -1, pendingScroll = 0;
    private boolean suppressSplash = false;
    private Uri qrCamUri;
    private boolean pendingConnect = false;

    @Override protected void onCreate(Bundle saved) {
        Ui.init(this);
        super.onCreate(saved);
        store = new ProfileStore(this);
        ctl = VpnController.get(this);
        settings = new AppSettings(this);
        prefs = getSharedPreferences("shahriar_vpn", MODE_PRIVATE);
        UpdateChecker.migrate(this); // keep all data, add new defaults only
        // Auto-label older profiles (detected, not guessed) off main thread
        // so cold launch stays instant.
        BG.execute(() -> {
            boolean changed = false;
            for (ProfileStore.Profile prof : store.list()) {
                if (prof.country.isEmpty()) {
                    Logic.Detected det = Logic.detectServer(prof.conf, prof.name);
                    if (det.known()) {
                        prof.country = det.country;
                        try { store.save(prof); changed = true; }
                        catch (Exception ignored) { }
                    }
                }
            }
            if (changed) ui.post(this::refresh);
        });
        ctl.setListener(() -> ui.post(() -> { connecting = false; refresh(); }));
        WifiMonitorService.sync(this);
        buildShell();
        UpdateChecker.schedule(this);
        lockPending = prefs.getBoolean("app_lock", false);
        handleIntent(getIntent());
        if (settings.screenshotProtect())
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        refresh();
        startPolling();
        maybeAppLock();
        if (!prefs.getBoolean("onboarded", false) && !lockPending)
            ui.postDelayed(this::showOnboarding, 1200);
        else if (!lockPending) {
            // Just updated: reopened as new — What's New once, same tab
            // (restore_tab already applied in buildShell), data kept.
            String lastSeen = prefs.getString("last_seen_version", "");
            boolean whatsNew = Logic.showWhatsNew(lastSeen, VERSION,
                    prefs.getBoolean("onboarded", false));
            prefs.edit().putString("last_seen_version", VERSION).apply();
            UpdateChecker.clearPendingState(this);
            if (whatsNew) ui.postDelayed(this::showWhatsNew, 900);
            else ui.postDelayed(() -> maybeAutoUpdateCheck(false), 1600);
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        int tmo = settings.appLockTimeoutMin();
        if (prefs.getBoolean("app_lock", false)
                && (tmo == 0 || lastUnlockMs == 0
                    || System.currentTimeMillis() - lastUnlockMs > tmo * 60000L))
            lockPending = true;
        handleIntent(intent);
        if (lockPending) maybeAppLock();
    }

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        String t = intent.getStringExtra("tab");
        if ("profiles".equals(t)) selectTab(1);
        else if ("tools".equals(t)) selectTab(2);
        else if ("settings".equals(t)) selectTab(3);
        if (intent.getBooleanExtra("show_update", false))
            ui.postDelayed(() -> maybeAutoUpdateCheck(true), 600);
        if (intent.getBooleanExtra("connect", false)) {
            // Never auto-connect before app-lock unlock (exported activity:
            // any app could otherwise trigger a connect via explicit intent).
            if (lockPending) pendingConnect = true;
            else ui.postDelayed(this::onConnectTap, 400);
        }
    }

    @Override protected void onResume() {
        super.onResume(); refresh(); startPolling();
        int tmo = settings.appLockTimeoutMin();
        if (prefs.getBoolean("app_lock", false) && !lockPending
                && (tmo == 0 && lastUnlockMs > 0
                    || tmo > 0 && lastUnlockMs > 0
                    && System.currentTimeMillis() - lastUnlockMs > tmo * 60000L)) {
            lockPending = true;
            maybeAppLock();
        }
    }
    @Override protected void onPause() {
        lastUnlockMs = System.currentTimeMillis(); polling = false; pollGeneration++; super.onPause();
    }
    @Override protected void onDestroy() { polling = false; pollGeneration++;
        if (ctl != null) ctl.setListener(null); super.onDestroy(); }

    @Override public void onBackPressed() {
        if (subOverlay != null) { hideSubScreen(); return; }
        if (guideOverlay != null) { hideGuide(); return; }
        super.onBackPressed();
    }

    private void maybeAppLock() {
        if (!prefs.getBoolean("app_lock", false)) return;
        KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        if (km == null || !km.isDeviceSecure()) {
            lockPending = false;
            toast("App lock is ON but phone has no PIN/fingerprint — set one in Android Settings");
            return;
        }
        Intent i = km.createConfirmDeviceCredentialIntent(
                "Unlock Aegis VPN", "Confirm it's you to open the app");
        if (i != null) startActivityForResult(i, REQ_LOCK);
    }

    // ---------------- shell / navigation ----------------
    private int dp(int v) { return Math.round(v * Ui.densityFactor * getResources().getDisplayMetrics().density); }

    private void buildShell() {
        FrameLayout root = new FrameLayout(this);
        rootFrame = root;
        root.addView(new Ui.BgView(this), new FrameLayout.LayoutParams(-1, -1));
        LinearLayout col = new LinearLayout(this);
        mainCol = col;
        col.setOrientation(LinearLayout.VERTICAL);
        root.addView(col, new FrameLayout.LayoutParams(-1, -1));

        content = new FrameLayout(this);
        col.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));

        navBar = new LinearLayout(this);
        navBar.setOrientation(LinearLayout.HORIZONTAL);
        navBar.setBackground(Ui.outlined(this, Ui.NAV_BG, 24));
        navBar.setPadding(dp(8), dp(7), dp(8), dp(7));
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
            item.setContentDescription(TAB_NAMES[i] + " tab");
            item.setMinimumHeight(dp(56));
            Ui.addRipple(item, 16);
            item.setOnClickListener(v -> { haptic(v); selectTab(idx); });
            navItems.add(item);
            navBar.addView(item, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        LinearLayout.LayoutParams navLp = new LinearLayout.LayoutParams(-1, -2);
        navLp.setMargins(dp(16), dp(4), dp(16), dp(14));
        col.addView(navBar, navLp);
        setContentView(root);
        int restoreTab = pendingTab >= 0 ? pendingTab : prefs.getInt("restore_tab", -1);
        boolean restored = restoreTab >= 0;
        if (restored) prefs.edit().remove("restore_tab").apply();
        pendingTab = -1;
        selectTab(restored ? Math.max(0, Math.min(3, restoreTab)) : 0);
        // brief identity splash, fades out
        LinearLayout splash = new LinearLayout(this);
        splash.setOrientation(LinearLayout.VERTICAL);
        splash.setGravity(Gravity.CENTER);
        splash.setBackgroundColor(Ui.BG);
        splash.addView(new Ui.LogoView(this), new LinearLayout.LayoutParams(dp(104), dp(104)));
        TextView splashName = tv("Aegis VPN", 20, Ui.TEXT, true);
        splashName.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams snp = new LinearLayout.LayoutParams(-2, -2);
        snp.setMargins(0, dp(16), 0, 0);
        splash.addView(splashName, snp);
        root.addView(splash, new FrameLayout.LayoutParams(-1, -1));
        if (restored || suppressSplash || !Ui.animOn(this)) {
            root.removeView(splash);
        } else {
            Ui.animateEnter(splash.getChildAt(0), 420, 0, 1);
            Ui.animateEnter(splashName, 300, 140, 1);
            splash.postDelayed(() -> Ui.animateExit(splash,
                    Logic.MOTION_EXIT_MS, () -> root.removeView(splash)),
                    Ui.dur(this, 720));
        }
    }

    /** Apply appearance IN PLACE — never recreate()/restart the activity.
     *  v1.9.5 bug (Shahriar's phone): changing animation/colour kicked
     *  him out of the app; every colour/style apply called recreate(),
     *  which restarts the activity (lock re-trigger / process churn on
     *  OriginOS reads as being thrown outside). Now: reload tokens,
     *  rebuild the shell in the same activity, same tab + scroll, no
     *  splash, no lock prompt. Any failure falls back to the pinned
     *  Smooth + Aegis default instead of exiting. */
    private void recreateKeepingTab() { applyAppearanceInPlace(); }
    private void applyAppearanceInPlace() {
        int keepTab = tab, keepScroll = 0;
        final String reopen = subKind;
        final int reopenScroll = subScrollView != null ? subScrollView.getScrollY() : 0;
        try {
            if (content != null && content.getChildCount() > 0
                    && content.getChildAt(0) instanceof ScrollView)
                keepScroll = ((ScrollView) content.getChildAt(0)).getScrollY();
            Ui.init(this);
            rebuildShellInPlace(keepTab, keepScroll);
            if (!reopen.isEmpty()) { subScroll = reopenScroll; showSubScreen(reopen); }
        } catch (Throwable t) {
            AppLog.log(this, "appearance apply failed, fallback default: "
                    + t.getClass().getSimpleName());
            try {
                settings.setAnimStyle(Logic.DEFAULT_ANIM_STYLE);
                settings.setUiStyle(Logic.DEFAULT_UI_STYLE);
                settings.setAccentCustom(0);
                settings.setCornerRadius(1);
                settings.setGlassOpacity(-1);
                settings.setFontScale(1);
                settings.setDensity(0);
                Ui.init(this);
                rebuildShellInPlace(keepTab, keepScroll);
                if (!reopen.isEmpty()) { subScroll = reopenScroll; showSubScreen(reopen); }
                toast("Appearance reset to Smooth + Aegis (that style failed)");
            } catch (Throwable t2) {
                AppLog.log(this, "appearance fallback failed: "
                        + t2.getClass().getSimpleName());
                toast("Appearance could not apply — app kept open");
            }
        }
    }
    private void rebuildShellInPlace(int keepTab, int keepScroll) {
        guideOverlay = null; subOverlay = null; subKind = ""; subScrollView = null;
        guideStepsBox = null;
        guideProgressText = null; guideProgressBar = null;
        navItems.clear();
        pendingTab = keepTab; pendingScroll = keepScroll;
        suppressSplash = true;
        try { buildShell(); } finally { suppressSplash = false; }
        refresh();
    }
    /** Guard any appearance picker action: never crash/exit on a style. */
    private void safeAppearance(Runnable r) {
        try { r.run(); }
        catch (Throwable t) {
            AppLog.log(this, "appearance picker failed: "
                    + t.getClass().getSimpleName());
            applyAppearanceInPlace();
        }
    }

    private void selectTab(int idx) {
        if (guideOverlay != null) hideGuide();
        int prev = tab;
        tab = idx;
        for (int i = 0; i < navItems.size(); i++) {
            LinearLayout item = (LinearLayout) navItems.get(i);
            boolean sel = i == idx;
            item.setBackground(sel ? Ui.rounded(this, Ui.CARD2, 18) : null);
            ((Ui.IconView) item.getChildAt(0)).setColor(sel ? Ui.ACCENT : Ui.MUTED);
            TextView label = (TextView) item.getChildAt(1);
            label.setTextColor(sel ? Ui.TEXT : Ui.MUTED);
            label.setTypeface(sel ? Ui.medium() : Ui.regular());
        }
        if (Ui.animOn(this) && idx != prev) {
            Ui.animateEnter(((LinearLayout) navItems.get(idx)).getChildAt(0),
                    Logic.MOTION_PAGE_MS, 0, idx >= prev ? 1 : -1);
        }
        profileListSig = ""; lastUsageRefreshMs = 0; // fresh page, force render
        content.removeAllViews();
        View page = idx == 0 ? buildHome() : idx == 1 ? buildProfiles()
                : idx == 2 ? buildTools() : buildSettings();
        content.addView(page, new FrameLayout.LayoutParams(-1, -1));
        if (pendingScroll > 0 && page instanceof ScrollView) {
            final int sy = pendingScroll; pendingScroll = 0;
            page.post(() -> ((ScrollView) page).scrollTo(0, sy));
        }
        if (Ui.animOn(this)) {
            int dir = idx >= prev ? 1 : -1;
            if (page instanceof ScrollView
                    && ((ScrollView) page).getChildAt(0) instanceof LinearLayout) {
                // children enter in the chosen style; page stays still
                // (one entrance layer — choreography rule)
                LinearLayout pageRoot = (LinearLayout) ((ScrollView) page).getChildAt(0);
                if (Logic.animStaggers(Ui.effectiveStyle(this))
                        && settings.animStagger()) {
                    Ui.staggerIn(pageRoot);
                } else {
                    Ui.animateEnter(page, Logic.MOTION_PAGE_MS, 0, dir);
                }
            } else {
                Ui.animateEnter(page, Logic.MOTION_PAGE_MS, 0, dir);
            }
        }
        refresh();
    }

    private ScrollView pageScroll(LinearLayout[] outRoot) {
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int wdp = getResources().getConfiguration().screenWidthDp;
        int side = wdp > 840 ? dp((wdp - 760) / 2) : wdp > 600 ? dp(64) : dp(22);
        root.setPadding(side, dp(30), side, dp(48));
        scroll.addView(root);
        outRoot[0] = root;
        return scroll;
    }

    // ---------------- shared components ----------------
    private TextView tv(String s, float sp, int color, boolean medium) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp * Ui.fontScale); t.setTextColor(color);
        t.setTypeface(medium ? Ui.medium() : Ui.regular());
        t.setLineSpacing(0, 1.12f);
        return t;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.glassCard(this));
        c.setPadding(dp(19), dp(17), dp(19), dp(17));
        c.setElevation(dp(3));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(6), 0, dp(6));
        parent.addView(c, lp);
        return c;
    }

    private TextView sectionTitle(LinearLayout parent, String s) {
        TextView t = tv(s, 11.5f, Ui.FAINT, true);
        t.setLetterSpacing(0.14f);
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
                ? Ui.gradientPill(this, Ui.ACCENT2, Ui.ACCENT, 16)
                : Ui.outlined(this, Ui.CARD, 16));
        b.setClickable(true);
        b.setContentDescription(s);
        b.setMinimumHeight(dp(52));
        Ui.addRipple(b, 16);
        b.setOnClickListener(v -> {
            haptic(v);
            Ui.pressFeedback(v);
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
        Ui.IconView iv = new Ui.IconView(this, icon, Ui.ACCENT);
        iv.setBackground(Ui.rounded(this, Ui.CARD2, 10));
        iv.setPadding(dp(6), dp(6), dp(6), dp(6));
        row.addView(iv, new LinearLayout.LayoutParams(dp(38), dp(38)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(12), 0, dp(10), 0);
        texts.addView(tv(label, 16, Ui.TEXT, true));
        if (sub != null) texts.addView(tv(sub, 13, Ui.MUTED, false));
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
        Ui.ToggleView toggle = new Ui.ToggleView(this, checked);
        toggle.setContentDescription(label + (checked ? " on" : " off"));
        toggle.setMinimumWidth(dp(56)); toggle.setMinimumHeight(dp(48));
        toggle.setListener(on -> { haptic(toggle); cb.onToggle(on); });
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
        return new AlertDialog.Builder(this, Ui.dark ? R.style.AppDialog : R.style.AppDialogLight);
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
        TextView brand = tv("Aegis VPN", 19, Ui.TEXT, true);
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
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(204), dp(204));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.setMargins(0, dp(22), 0, dp(4));
        root.addView(hero, hlp);
        hero.setContentDescription("Connect or disconnect VPN");
        hero.setOnClickListener(v -> {
            haptic(v);
            Ui.pressFeedback(v);
            onConnectTap();
        });
        statusTitle = tv("Disconnected", 21, Ui.TEXT, true);
        statusTitle.setGravity(Gravity.CENTER);
        root.addView(statusTitle);
        statusSub = tv("", 14, Ui.MUTED, false);
        statusSub.setGravity(Gravity.CENTER);
        root.addView(statusSub);
        // Big obvious state actions: Reconnect / Disconnect-restore are
        // always here in connected/reconnecting/blocked/paused states.
        homeActions = new LinearLayout(this);
        homeActions.setOrientation(LinearLayout.VERTICAL);
        root.addView(homeActions);
        homeActionState = "";

        killBanner = card(root);
        LinearLayout kb = rowOf(killBanner);
        kb.addView(new Ui.IconView(this, Ui.IconView.SHIELD, Ui.DANGER),
                new LinearLayout.LayoutParams(dp(28), dp(28)));
        killState = tv("", 14.5f, Ui.TEXT, true);
        killState.setPadding(dp(12), 0, 0, 0);
        kb.addView(killState, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView bannerReconnect = pillButton(killBanner, "Reconnect", true,
                v -> { toast("Reconnecting…"); ctl.reconnectNow(); refresh(); });
        bannerReconnect.setTextColor(Ui.ON_ACCENT);
        TextView bannerDisconnect = pillButton(killBanner,
                "Disconnect — restore internet", false, v -> confirmRestore());
        bannerDisconnect.setTextColor(Ui.DANGER);
        killBanner.setVisibility(View.GONE);

        // Server selector chips
        sectionTitle(root, "SERVER");
        homeProfiles = new LinearLayout(this);
        homeProfiles.setOrientation(LinearLayout.VERTICAL);
        root.addView(homeProfiles);
        TextView fastest = pillButton(root, "Fastest server — auto-select", false,
                v -> fastestServer(true));
        fastest.setTextColor(Ui.ACCENT);
        speedTip = tv("", 13.5f, Ui.AMBER, false);
        speedTip.setPadding(dp(4), dp(10), dp(4), 0);
        speedTip.setVisibility(View.GONE);
        root.addView(speedTip);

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
        pillButton(ipCard, "Connection details", false, v -> connectionDetails());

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
                ? Ui.gradientPill(this, Ui.dark ? 0xFF14251F : 0xFFE4F5EE,
                        Ui.dark ? 0xFF10141F : 0xFFFFFFFF, 18)
                : Ui.glassCard(this));
        row.setPadding(dp(14), dp(13), dp(14), dp(13));
        row.setElevation(dp(2));
        // country code badge
        TextView badge = tv(Ui.countryCode(p.country, p.name), 14, Ui.ON_ACCENT, true);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(Ui.rounded(this, Ui.CARD2, 23)); badge.setTextColor(Ui.TEXT);
        row.addView(badge, new LinearLayout.LayoutParams(dp(46), dp(46)));
        badge.setTextSize(13f);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(13), 0, dp(8), 0);
        texts.addView(tv((selectMode ? (selectedIds.contains(p.id) ? "Selected — " : "") : "")
                + p.name, 16.5f, Ui.TEXT, true));
        String ep = Logic.configValue(p.conf, "Endpoint");
        texts.addView(tv((p.country.isEmpty() ? "Unknown server" : p.country)
                + (ep == null ? "" : "  •  " + ep)
                + (p.tag == null || p.tag.isEmpty() ? "" : "  •  #" + p.tag)
                + (p.favourite ? "  •  Favourite" : "")
                + (p.inPool ? "" : "  •  not in auto pool"), 12.5f, Ui.MUTED, false));
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
        if (withPing) {
            long savedPing = prefs.getLong("ping_" + p.id, -1);
            TextView ping = tv(savedPing < 0 ? "— ms"
                    : savedPing + " ms\n" + Logic.pingLabel(savedPing),
                    12.5f, savedPing < 0 ? Ui.MUTED
                    : savedPing < 120 ? Ui.ACCENT2
                    : savedPing < 220 ? Ui.AMBER : Ui.DANGER, true);
            ping.setGravity(Gravity.END);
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
        row.setContentDescription(p.name + " server");
        row.setOnClickListener(v -> {
            if (selectMode) {
                if (!selectedIds.remove(p.id)) selectedIds.add(p.id);
                refresh();
            } else {
                store.setActive(p.id);
                if ((ctl.isTunnelUp() || ctl.isBlocked())
                        && !p.id.equals(ctl.currentProfileId())) {
                    toast("Switching to " + p.name + "…");
                    ctl.connect(p);
                }
                refresh();
            }
        });
        row.setOnLongClickListener(v -> {
            if (selectMode) {
                if (!selectedIds.remove(p.id)) selectedIds.add(p.id);
                refresh();
            } else profileMenu(p);
            return true;
        });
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
        root.addView(tv("Pick a country. Long-press for options, or tap Select to choose many at once.",
                14, Ui.MUTED, false));

        LinearLayout actions = rowOf(root);
        TextView pingAll = pillButton(actions, "Ping all", false, v -> pingAll());
        actions.removeView(pingAll);
        actions.addView(pingAll, weight(1f, 14));
        TextView fastest = pillButton(actions, "Fastest", true, v -> fastestServer(false));
        actions.removeView(fastest);
        actions.addView(fastest, weight(1f, 14));
        TextView sel = pillButton(actions, selectMode ? "Done" : "Select", false, v -> {
            selectMode = !selectMode;
            if (!selectMode) selectedIds.clear();
            selectTab(1);
        });
        actions.removeView(sel);
        actions.addView(sel, weight(1f, 14));
        batchBar = new LinearLayout(this);
        batchBar.setOrientation(LinearLayout.VERTICAL);
        root.addView(batchBar);

        EditText search = styledInput("Search servers (name or country)", profileQuery);
        search.setSingleLine(true);
        search.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence c,int a,int b,int d){}
            public void onTextChanged(CharSequence c,int a,int b,int d){
                profileQuery = c.toString(); renderProfileList(store.byId(store.activeId())); }
            public void afterTextChanged(android.text.Editable e){}
        });
        root.addView(search);
        LinearLayout sortRow = rowOf(root);
        String[] sortNames = {"All", "Favourites", "Fastest", "Country"};
        int sortMode = prefs.getInt("server_sort", 0);
        for (int i = 0; i < sortNames.length; i++) {
            final int mode = i;
            TextView chip = pillButton(sortRow, sortNames[i], mode == sortMode, v -> {
                prefs.edit().putInt("server_sort", mode).apply();
                selectTab(1);
            });
            sortRow.removeView(chip);
            chip.setTextSize(13.5f);
            sortRow.addView(chip, weight(1f, 8));
        }
        profileList = new LinearLayout(this);
        profileList.setOrientation(LinearLayout.VERTICAL);
        root.addView(profileList);

        sectionTitle(root, "ADD A SERVER");
        LinearLayout importCard = card(root);
        importCard.addView(tv("Import WireGuard profiles", 17, Ui.TEXT, true));
        importCard.addView(tv("Pick one or many .conf files together — the app detects "
                + "each server and country automatically. Files contain your private "
                + "key — never share them.", 13, Ui.MUTED, false));
        LinearLayout r1 = rowOf(importCard);
        TextView f = pillButton(r1, ".conf files", true, v -> pickFiles());
        r1.removeView(f); r1.addView(f, weight(1f, 12));
        TextView q = pillButton(r1, "QR image", false, v -> pickFile("image/*", REQ_QR));
        r1.removeView(q); r1.addView(q, weight(1f, 12));
        LinearLayout r2 = rowOf(importCard);
        TextView pa = pillButton(r2, "Paste config", false, v -> pasteDialog());
        r2.removeView(pa); r2.addView(pa, weight(1f, 10));
        TextView cb = pillButton(r2, "From clipboard", false, v -> importClipboard());
        r2.removeView(cb); r2.addView(cb, weight(1f, 10));
        pillButton(importCard, "Scan QR with camera", false, v -> scanQrCamera());
        pillButton(importCard, "Import ZIP of .conf files", false,
                v -> pickFile("application/zip", REQ_ZIP));
        importCard.addView(tv("No config yet? Settings → Guide & Help has the "
                + "video + 13 steps.", 12.5f, Ui.FAINT, false));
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
        pillButton(leak, "Full privacy report — run + share", false, v -> fullReport());
        pillButton(leak, "WebRTC & DNS — what can leak?", false, v -> dialog()
                .setTitle("WebRTC & DNS leaks")
                .setMessage("DNS: this app forces DNS through the tunnel "
                        + "(your chosen resolver), and IPv6 can be blocked in "
                        + "Settings. Run the leak check above to see the resolver "
                        + "that actually answers.\n\n"
                        + "WebRTC: browsers/apps can reveal local network "
                        + "addresses through WebRTC even with a VPN. Android "
                        + "apps using the system VPN route still send WebRTC "
                        + "media through the tunnel; for browsers, use one that "
                        + "limits WebRTC or disable it in browser settings. "
                        + "This app cannot change another app's WebRTC setting — "
                        + "anyone claiming otherwise is faking it.")
                .setPositiveButton("Got it", null).show());
        leakResult = tv("", 14.5f, Ui.MUTED, false);
        leak.addView(leakResult, rlp);

        LinearLayout speed = card(root);
        speed.addView(tv("Speed & Ping Test", 17, Ui.TEXT, true));
        speed.addView(tv("Real measurement through your current connection. "
                + "Downloads about 10 MB.", 13.5f, Ui.MUTED, false));
        pillButton(speed, "Run speed test", true, v -> speedTest());
        pillButton(speed, "Speed test history", false, v -> speedHistory());
        pillButton(speed, "MTU help — why speed can stall", false, v -> mtuProbe());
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
        pillButton(logCard, "Share log (no private keys)", false, v -> shareText("Aegis VPN log", AppLog.read(this)));
        pillButton(logCard, "Clear connection log", false, v -> {
            AppLog.clear(this); toast("Connection log cleared"); refresh();
        });
        return scroll;
    }

    // ---------------- SETTINGS ----------------
    // Diagram-first serial order (app-diagram.md): every setting lives in
    // exactly one of Logic.SETTINGS_GROUPS, in that order. No duplicates.
    private View buildSettings() {
        LinearLayout[] holder = new LinearLayout[1];
        ScrollView scroll = pageScroll(holder);
        LinearLayout root = holder[0];
        root.addView(tv("Settings", 29, Ui.TEXT, true));
        root.addView(tv("Everything in one serial order. Applied when you connect, unless noted.",
                14, Ui.MUTED, false));

        // 4.1 CONNECTION
        sectionTitle(root, Logic.SETTINGS_GROUPS[0]);
        LinearLayout set = card(root);
        pillButton(set, "DNS: " + AppSettings.DNS_NAMES[settings.dnsIndex()], false, v ->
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
        pillButton(set, "Custom DNS: " + (settings.customDns().isEmpty()
                ? "off" : settings.customDns()), false,
                v -> customDnsDialog((TextView) v));
        pillButton(set, "MTU: " + (settings.mtu() > 0 ? settings.mtu() : "auto 1420"),
                false, v -> numberDialog("MTU (0 = auto 1420; use 1280 only if pages stall)",
                        settings.mtu(), val -> {
                            settings.setMtu(val);
                            ((TextView) v).setText("MTU: "
                                    + (val > 0 ? val : "auto 1420"));
                        }));
        switchRow(set, Ui.IconView.GAUGE, "Auto MTU (1420 — faster)",
                "Avoids fragmentation blackholes on mobile/PPPoE paths",
                settings.autoMtu(), on -> {
                    settings.setAutoMtu(on);
                    toast("Auto MTU " + (on ? "ON" : "OFF") + " — next connect");
                });
        divider(set);
        pillButton(set, "Persistent keepalive: "
                + (settings.keepalive() > 0 ? settings.keepalive() + "s" : "auto 25s"),
                false, v -> numberDialog(
                        "Persistent keepalive seconds (0 = profile default, typical 25)",
                        settings.keepalive(), val -> {
                            settings.setKeepalive(val);
                            ((TextView) v).setText("Persistent keepalive: "
                                    + (val > 0 ? val + "s" : "auto 25s"));
                        }));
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

        // 4.2 PROTECTION
        sectionTitle(root, Logic.SETTINGS_GROUPS[1]);
        LinearLayout prot = card(root);
        prot.addView(tv("Kill Switch itself lives on Home — one tap, always visible. "
                + "These are the extra locks around it.", 13.5f, Ui.MUTED, false));
        pillButton(prot, "Android VPN settings — Always-on + Block", true, v -> {
            try { startActivity(new Intent(Settings.ACTION_VPN_SETTINGS)); }
            catch (Exception e) { toast("Could not open settings: " + e.getMessage()); }
        });
        switchRow(prot, Ui.IconView.LOCK, "App lock",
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
        divider(prot);
        pillButton(prot, "App lock timeout: " + lockTimeoutLabel(), false,
                v -> lockTimeoutDialog((TextView) v));
        switchRow(prot, Ui.IconView.LOCK, "Screenshot protection",
                "Block screenshots/recording of this app (applies on restart)",
                settings.screenshotProtect(), on -> { settings.setScreenshotProtect(on);
                    toast("Screenshot protection " + (on ? "ON" : "OFF") + " — restart app to apply"); });

        // 4.3 AUTOMATION
        sectionTitle(root, Logic.SETTINGS_GROUPS[2]);
        LinearLayout auto = card(root);
        switchRow(auto, Ui.IconView.BOLT, "All-day mode",
                "Stay connected all day: auto-reconnect + automatic failover "
                        + "+ start on boot + status notification, together. "
                        + "Battery exemption is asked next (Android needs your tap).",
                settings.allDayMode(), on -> {
                    settings.setAllDayMode(on);
                    toast(on ? "All-day mode ON" : "All-day mode OFF (individual settings kept)");
                    if (on && !isBatteryExempt()) requestBatteryExempt();
                    refresh();
                });
        divider(auto);
        switchRow(auto, Ui.IconView.WIFI, "Auto-connect on untrusted Wi-Fi",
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
        pillButton(auto, "Trust current Wi-Fi", false, v -> {
            String ssid = WifiMonitorService.currentSsid(this);
            if (ssid == null) {
                toast("Wi-Fi name not visible — connect to Wi-Fi and allow location");
                return;
            }
            Set<String> s = settings.trustedSsids();
            s.add(ssid);
            settings.setTrustedSsids(s);
            AppLog.log(this, "Trusted Wi-Fi added");
            toast("Trusted: " + ssid);
            refreshWifiStatus();
        });
        pillButton(auto, "Always protect current Wi-Fi", false, v -> {
            String ssid = WifiMonitorService.currentSsid(this);
            if (ssid == null) {
                toast("Wi-Fi name not visible — connect to Wi-Fi and allow location");
                return;
            }
            java.util.Set<String> s = settings.alwaysSsids();
            s.add(ssid);
            settings.setAlwaysSsids(s);
            java.util.Set<String> t = settings.trustedSsids();
            t.remove(ssid);
            settings.setTrustedSsids(t);
            WifiMonitorService.sync(this);
            toast("Always protect: " + ssid + " — VPN auto-connects here");
        });
        pillButton(auto, "Manage trusted networks", false, v -> manageTrusted());
        pillButton(auto, "Clear always-protect list ("
                + settings.alwaysSsids().size() + ")", false, v -> {
            settings.setAlwaysSsids(new HashSet<>());
            toast("Always-protect list cleared");
        });
        pillButton(auto, "Clear trusted Wi-Fi list", false, v -> {
            settings.setTrustedSsids(new HashSet<>());
            toast("Trusted list cleared");
            refreshWifiStatus();
        });
        wifiStatus = tv("", 13.5f, Ui.MUTED, false);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(-1, -2);
        wlp.setMargins(0, dp(12), 0, 0);
        auto.addView(wifiStatus, wlp);
        refreshWifiStatus();
        divider(auto);
        switchRow(auto, Ui.IconView.WIFI, "Auto-connect on mobile data",
                "Connect automatically when mobile data becomes active",
                settings.autoMobile(), on -> { settings.setAutoMobile(on);
                    toast("Mobile auto-connect " + (on ? "ON" : "OFF")); });
        divider(auto);
        switchRow(auto, Ui.IconView.CLOCK, "Start on boot",
                "Reconnect last server after restart, Kill Switch first",
                settings.startOnBoot(), on -> {
                    settings.setStartOnBoot(on);
                    toast("Start on boot " + (on ? "ON" : "OFF"));
                });
        divider(auto);
        boolean exempt = isBatteryExempt();
        auto.addView(tv(exempt
                ? "Battery optimization: exempt — Android will not kill the VPN in background."
                : "Battery optimization: NOT exempt. iQOO/vivo may kill the VPN "
                        + "in background and break net in other apps.",
                14, exempt ? Ui.ACCENT2 : Ui.AMBER, true));
        if (!exempt) pillButton(auto, "Allow unrestricted battery (recommended)", true,
                v -> requestBatteryExempt());
        pillButton(auto, "Autostart guide (iQOO / vivo)", false, v -> dialog()
                .setTitle("Keep Aegis VPN alive")
                .setMessage("1. Settings → Battery → Background power consumption "
                        + "management → Aegis VPN → Allow background high power use.\n\n"
                        + "2. Settings → Apps → Aegis VPN → Permissions → "
                        + "Autostart → ON.\n\n"
                        + "3. Recent apps screen: long-press Aegis VPN card → Lock.\n\n"
                        + "Menu names vary by OriginOS version; search Settings for "
                        + "\"autostart\" and \"background\".")
                .setPositiveButton("Got it", null).show());
        divider(auto);
        pillButton(auto, "Pause VPN (5 / 15 / 30 / 60 / custom)", false, v -> pauseDialog());
        pillButton(auto, "Data-usage alert: " + (settings.dataAlertMb() > 0
                ? settings.dataAlertMb() + " MB" : "off"), false, v ->
                numberDialog("Alert after VPN data today (MB, 0 = off)", settings.dataAlertMb(), val -> {
                    settings.setDataAlertMb(val);
                    ((TextView) v).setText("Data-usage alert: " + (val > 0 ? val + " MB" : "off"));
                }));
        switchRow(auto, Ui.IconView.GAUGE, "Auto-pause at data limit",
                "When today's data passes the alert limit, pause 60 min",
                settings.dataLimitPause(), on -> settings.setDataLimitPause(on));
        divider(auto);
        switchRow(auto, Ui.IconView.BOLT, "Battery saver mode",
                "Stops background drift, slower refresh — VPN stays protected",
                settings.batterySaver(), on -> {
                    settings.setBatterySaver(on); Ui.reloadMotion(this);
                    toast("Battery saver " + (on ? "ON" : "OFF"));
                    recreateKeepingTab();
                });
        divider(auto);
        switchRow(auto, Ui.IconView.BOLT, "Status notification",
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

        // 4.4 APPEARANCE & MOTION — dedicated screens (diagram v1.9.6):
        // Animation work lives in ONE Animation screen, colour/UI in ONE
        // Appearance screen; Settings only holds the two entry rows.
        sectionTitle(root, Logic.SETTINGS_GROUPS[3]);
        LinearLayout look = card(root);
        pillButton(look, "Animation — " + Logic.ANIM_NAMES[settings.animStyle()]
                + "  ›", true, v -> showSubScreen("animation"));
        pillButton(look, "Appearance — " + Logic.UI_NAMES[settings.uiStyle()]
                + "  ›", false, v -> showSubScreen("appearance"));
        pillButton(look, "Reset appearance — Smooth + Aegis default", false, v -> {
            settings.setAnimStyle(Logic.DEFAULT_ANIM_STYLE);
            settings.setUiStyle(Logic.DEFAULT_UI_STYLE);
            settings.setAccentCustom(0);
            settings.setCornerRadius(1);
            settings.setGlassOpacity(-1);
            settings.setFontScale(1);
            settings.setDensity(0);
            settings.setCustomBg(0); settings.setCustomSurface(0); settings.setCustomText(0);
            settings.setCustomDuration(100); settings.setCustomOvershoot(100);
            settings.setCustomStaggerMs(45); settings.setCustomDirection(0);
            settings.setAnimSpeed(1);
            settings.setPressEffect(0);
            settings.setAnimStagger(true);
            Ui.reloadMotion(this);
            toast("Appearance reset — Smooth + Aegis");
            applyAppearanceInPlace();
        });

        // 4.5 GUIDE & HELP — the one place for videos, checklist, help
        sectionTitle(root, Logic.SETTINGS_GROUPS[4]);
        LinearLayout guideSet = card(root);
        guideSet.addView(tv("Config Guide", 17, Ui.TEXT, true));
        guideSet.addView(tv("Videos play inside the app, no internet needed. "
                + "Every phone needs its own free config — never share a .conf.",
                13.5f, Ui.MUTED, false));
        pillButton(guideSet, "▶  Watch config video (1:29)", true,
                v -> playGuideVideo(R.raw.config_guide, "Get your free config"));
        pillButton(guideSet, "▶  Watch app tour A–Z (1:59)", false,
                v -> playGuideVideo(R.raw.app_tour, "Aegis VPN tour A–Z"));
        pillButton(guideSet, "Open step-by-step checklist", false, v -> showGuide());
        divider(guideSet);
        pillButton(guideSet, "Protocol & security — how Aegis protects you", false,
                v -> protocolInfo());
        pillButton(guideSet, "Help & FAQ", false, v -> showHelp());

        // 4.6 ACCOUNT & DEVICE
        sectionTitle(root, Logic.SETTINGS_GROUPS[5]);
        LinearLayout acct = card(root);
        acct.addView(tv("This phone", 17, Ui.TEXT, true));
        acct.addView(tv("Device ID: " + deviceId() + "\nServers saved: "
                + store.list().size() + "\nNo account, no ads, no tracking — "
                + "profiles and keys stay only on this phone. Each phone gets "
                + "its own ID and its own free config; never share a .conf.",
                13.5f, Ui.MUTED, false));
        pillButton(acct, "Copy profile name: " + deviceId(), true, v -> copyDeviceId());
        divider(acct);
        pillButton(acct, "Export settings backup (no private keys)", false, v -> exportBackup());
        pillButton(acct, "Export encrypted backup (password)", false,
                v -> exportEncryptedBackup());
        pillButton(acct, "Import settings backup", false,
                v -> pickFile("application/json", REQ_BACKUP));

        // 4.7 UPDATES
        sectionTitle(root, Logic.SETTINGS_GROUPS[6]);
        LinearLayout upd = card(root);
        switchRow(upd, Ui.IconView.BOLT, "Update notifications",
                "Daily background check — told as soon as a new version is published",
                UpdateChecker.notificationsOn(this), on -> {
                    UpdateChecker.setNotificationsOn(this, on);
                    if (on && Build.VERSION.SDK_INT >= 33
                            && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                            != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{
                                Manifest.permission.POST_NOTIFICATIONS}, 6);
                    }
                    toast("Update notifications " + (on ? "ON" : "OFF"));
                });
        pillButton(upd, "Check for updates now", true, v -> checkUpdate());
        pillButton(upd, "What's new — changelog", false, v -> showChangelog());

        // 4.8 ABOUT
        sectionTitle(root, Logic.SETTINGS_GROUPS[7]);
        LinearLayout about = card(root);
        pillButton(about, "About Aegis VPN", false, v -> showAbout());
        pillButton(about, "Diagnostics report — view + share", false, v -> diagnostics());
        TextView ver = tv("Aegis VPN v" + VERSION + "  •  WireGuard  •  No ads, no tracking",
                12.5f, Ui.FAINT, false);
        ver.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(-1, -2);
        vlp.setMargins(0, dp(14), 0, 0);
        about.addView(ver, vlp);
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
                toast("Open Settings → Battery → Aegis VPN → Unrestricted");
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
            boolean connectingHealth = health == VpnController.HEALTH_CONNECTING;
            long pauseLeft = Logic.pauseRemainingMs(ctl.pauseUntilMs(), System.currentTimeMillis());
            hero.setState(pauseLeft > 0 ? Ui.HeroView.PAUSED
                    : health == VpnController.HEALTH_CONNECTED ? Ui.HeroView.ON
                    : blocked || stale ? Ui.HeroView.BLOCKED
                    : connecting || connectingHealth ? Ui.HeroView.CONNECTING
                    : Ui.HeroView.OFF);
            String newStatus = pauseLeft > 0 ? "Paused"
                    : health == VpnController.HEALTH_CONNECTED ? "Connected"
                    : connectingHealth ? "Connecting…"
                    : stale ? "Reconnecting…"
                    : blocked ? "Blocked"
                    : connecting ? "Connecting…" : "Disconnected";
            if (!newStatus.equals(statusTitle.getText().toString())) {
                statusTitle.setText(newStatus);
                if (Ui.animOn(this))
                    Ui.animateEnter(statusTitle, Logic.MOTION_PAGE_MS, 0, 1);
            }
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
                    : blocked
                        ? "Internet is blocked on purpose so your real IP never "
                          + "leaks. Tap Reconnect, or Disconnect below to restore internet."
                    : (up ? "Protected via " : "Tap the ring to connect via ")
                      + active.name
                      + (active.country.isEmpty() ? "" : "  •  " + active.country));
            renderHomeActions();
            if (killToggle != null && killToggle.isOn() != ctl.isKillSwitchOn())
                killToggle.setOn(ctl.isKillSwitchOn(), false);
            boolean revoked = prefs.getBoolean("kill_revoked", false);
            if (blocked || revoked) {
                killBanner.setVisibility(View.VISIBLE);
                killState.setText(blocked
                        ? "Why is internet blocked? The VPN is down and Kill Switch "
                          + "is protecting you, so your real IP cannot leak. "
                          + "Choose Reconnect, or Disconnect to restore internet "
                          + "(your real IP will then be visible)."
                        : "Warning: another VPN/system removed the Kill Switch. "
                          + "Enable Block connections without VPN in Android settings.");
            } else killBanner.setVisibility(View.GONE);
            alwaysOnText.setText("Android Always-on: " + (ctl.isAlwaysOn() ? "ON" : "OFF")
                    + "   •   Block without VPN: " + (ctl.isLockdown() ? "ON" : "OFF")
                    + "\nFor best protection keep both ON.");
            if (speedTip != null && active != null) {
                boolean nearExists = false;
                for (ProfileStore.Profile pp : store.list())
                    if (Logic.countryRank(pp.country) <= 3) nearExists = true;
                boolean warn = Logic.farServerWarning(active.country, nearExists);
                speedTip.setVisibility(warn ? View.VISIBLE : View.GONE);
                if (warn) speedTip.setText("Speed tip: " + active.country
                        + " is far from Bangladesh, so speed/ping will be slow. "
                        + "Your Singapore/Japan profile will usually be much "
                        + "faster — tap Fastest server above.");
            }
            renderHomeProfiles(active);
            if (!up && ctl.lastError() != null && statHandshake != null)
                statHandshake.setText("Error");
        }
        if (profileList != null && tab == 1) {
            StringBuilder sig = new StringBuilder(profileQuery)
                    .append(selectMode).append(selectedIds);
            for (ProfileStore.Profile pp : store.list())
                sig.append('|').append(pp.id).append(pp.name).append(pp.country)
                   .append(pp.favourite).append(pp.inPool)
                   .append(prefs.getLong("ping_" + pp.id, -1));
            sig.append(active == null ? "-" : active.id);
            if (!sig.toString().equals(profileListSig)) {
                profileListSig = sig.toString();
                renderProfileList(active);
            }
        }
        if (graph != null && tab == 2) {
            long now = System.currentTimeMillis();
            if (now - lastUsageRefreshMs > 5000) {
                lastUsageRefreshMs = now;
                refreshUsage();
            }
        }
        ctl.notifyState();
    }

    private void renderHomeProfiles(ProfileStore.Profile active) {
        if (homeProfiles == null) return;
        // Rebuilding every chip on every refresh (watchdog tick) wasted
        // CPU/battery; rebuild only when the list/active actually changes.
        StringBuilder sig = new StringBuilder(active == null ? "-" : active.id);
        for (ProfileStore.Profile pp : store.list())
            sig.append('|').append(pp.id).append(pp.name).append(pp.country);
        if (sig.toString().equals(homeProfilesSig)
                && homeProfiles.getChildCount() > 0) return;
        homeProfilesSig = sig.toString();
        homeProfiles.removeAllViews();
        List<ProfileStore.Profile> all = store.list();
        if (all.isEmpty()) {
            homeProfiles.addView(emptyState("No server yet",
                    "Get your own free config with the guided setup — "
                    + "this phone's ID is " + deviceId() + "."));
            deviceIdCard(homeProfiles);
            pillButton(homeProfiles, "Get your free config", true, v -> protonGuide());
            return;
        }
        for (ProfileStore.Profile p : all)
            homeProfiles.addView(profileChip(p,
                    active != null && active.id.equals(p.id), false));
    }

    private void renderProfileList(ProfileStore.Profile active) {
        renderBatchBar();
        profileList.removeAllViews();
        pingViews.clear();
        List<ProfileStore.Profile> all = store.list();
        if (all.isEmpty()) {
            profileList.addView(emptyState("No servers added",
                    "Import a .conf file, QR image, or paste a config below. "
                    + "Each phone needs its own free config — never share one."));
            deviceIdCard(profileList);
            pillButton(profileList, "Get your free config (guided setup)",
                    true, v -> protonGuide());
            return;
        }
        int sortMode = prefs.getInt("server_sort", 0);
        List<ProfileStore.Profile> ordered = new ArrayList<>(all);
        if (sortMode == 2) ordered.sort((a, b) -> {
            long pa = prefs.getLong("ping_" + a.id, Long.MAX_VALUE);
            long pb = prefs.getLong("ping_" + b.id, Long.MAX_VALUE);
            return Long.compare(pa, pb);
        });
        else if (sortMode == 3) ordered.sort((a, b) ->
                (a.country + a.name).compareToIgnoreCase(b.country + b.name));
        // Recent servers (newest first) when not searching/filtering
        if (profileQuery.trim().isEmpty() && sortMode == 0) {
            List<String> recent = recentIds();
            boolean anyRecent = false;
            for (String rid : recent) {
                ProfileStore.Profile rp = store.byId(rid);
                if (rp == null) continue;
                if (!anyRecent) {
                    profileList.addView(tv("RECENT", 12, Ui.FAINT, true));
                    anyRecent = true;
                }
                profileList.addView(profileChip(rp,
                        active != null && active.id.equals(rp.id), true));
            }
            if (anyRecent) profileList.addView(tv("ALL SERVERS", 12, Ui.FAINT, true));
        }
        int shown = 0;
        for (ProfileStore.Profile p : ordered) {
            if (sortMode == 1 && !p.favourite) continue;
            if (!Logic.matchesSearch(p.name + " " + p.country + " " + p.tag, profileQuery)) continue;
            profileList.addView(profileChip(p, active != null && active.id.equals(p.id), true));
            shown++;
        }
        if (shown == 0) profileList.addView(emptyState(sortMode == 1 ? "No favourites yet" : "No match",
                sortMode == 1 ? "Long-press a server and mark it favourite."
                : "No server matches your search. Clear the search to see all."));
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
        if (polling) return;
        polling = true;
        final int gen = ++pollGeneration;
        POLL_EXEC.execute(() -> {
            while (polling && gen == pollGeneration) {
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
                    Thread.sleep(settings != null && settings.batterySaver() ? 3000 : 1000);
                } catch (Exception ignored) { }
            }
        });
    }

    // ---------------- connect / ping / fastest ----------------
    /** Big state actions under the hero, rebuilt only when state changes. */
    private void renderHomeActions() {
        if (homeActions == null) return;
        Logic.UiState state = ctl.uiState();
        String key = state.name();
        if (key.equals(homeActionState) && homeActions.getChildCount() > 0) return;
        homeActionState = key;
        homeActions.removeAllViews();
        for (Logic.UiAction a : Logic.actionsFor(state)) {
            boolean primary = a != Logic.UiAction.DISCONNECT_RESTORE;
            TextView b = pillButton(homeActions, Logic.actionLabel(a), primary, v -> {
                switch (a) {
                    case CONNECT: onConnectTap(); break;
                    case RECONNECT: toast("Reconnecting…"); ctl.reconnectNow(); refresh(); break;
                    case RESUME: ctl.resumeNow(); toast("Resuming VPN…"); refresh(); break;
                    case PAUSE: pauseDialog(); break;
                    case DISCONNECT_RESTORE: confirmRestore(); break;
                }
            });
            if (a == Logic.UiAction.DISCONNECT_RESTORE) b.setTextColor(Ui.DANGER);
            if (primary) b.setTextColor(Ui.ON_ACCENT);
        }
    }

    /** Explicit escape: never trap the user behind the kill switch. */
    private void confirmRestore() {
        dialog().setTitle("Disconnect and restore internet?")
            .setMessage("The VPN and Kill Switch blocking will stop and normal "
                    + "internet will return immediately.\n\n"
                    + "Your real IP will then be visible to websites and apps. "
                    + "Kill Switch re-arms automatically next time you connect.")
            .setPositiveButton("Disconnect — restore internet", (d, w) -> {
                ctl.disconnectAndRestore();
                toast("Disconnected — internet restored");
                ui.postDelayed(this::refresh, 500);
            })
            .setNegativeButton("Stay protected", null)
            .show();
    }

    private void onConnectTap() {
        if (Logic.hasDisconnectRestore(ctl.uiState())) { confirmRestore(); return; }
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
        if (!isBatteryExempt() && !prefs.getBoolean("battery_prompted", false)) {
            prefs.edit().putBoolean("battery_prompted", true).apply();
            dialog().setTitle("Stay connected all day?")
                .setMessage("iQOO/vivo battery saving can kill the VPN in the "
                        + "background and break net in other apps.\n\n"
                        + "Allow unrestricted battery for Aegis VPN so it "
                        + "stays connected all day?")
                .setPositiveButton("Allow unrestricted battery", (d, w) -> {
                    requestBatteryExempt();
                    doConnect(active);
                })
                .setNegativeButton("Connect anyway", (d, w) -> doConnect(active))
                .show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
                && !prefs.getBoolean("notif_prompted", false)) {
            prefs.edit().putBoolean("notif_prompted", true).apply();
            requestPermissions(new String[]{
                    Manifest.permission.POST_NOTIFICATIONS}, 6);
        }
        doConnect(active);
    }

    private List<String> recentIds() {
        String raw = prefs.getString("recent_ids", "");
        List<String> out = new ArrayList<>();
        if (raw != null) for (String x : raw.split(","))
            if (!x.trim().isEmpty()) out.add(x.trim());
        return out;
    }
    private void rememberRecent(String id) {
        List<String> r = Logic.recentUpdated(recentIds(), id, 3);
        prefs.edit().putString("recent_ids", String.join(",", r)).apply();
    }

    private void doConnect(ProfileStore.Profile active) {
        rememberRecent(active.id);
        connecting = true;
        refresh();
        ctl.connect(active);
        ui.postDelayed(() -> { connecting = false; refresh(); }, 6000);
    }

    private long pingProfile(ProfileStore.Profile p) {
        String ep = Logic.configValue(p.conf, "Endpoint");
        if (ep == null) return -1;
        String host = Logic.endpointHost(ep);
        try {
            InetAddress addr = InetAddress.getByName(host); // resolve untimed
            long t0 = System.nanoTime();
            try (Socket sock = new Socket()) {
                sock.connect(new InetSocketAddress(addr, 443), 1200);
                return (System.nanoTime() - t0) / 1000000;
            }
        } catch (Exception e) {
            return -1;
        }
    }

    private void savePing(ProfileStore.Profile p, long ms) {
        if (ms >= 0) prefs.edit().putLong("ping_" + p.id, ms)
                .putLong("ping_at_" + p.id, System.currentTimeMillis())
                .putString("pinghist_" + p.id, Logic.appendPingHistory(
                        prefs.getString("pinghist_" + p.id, ""), ms, 30)).apply();
    }

    private void pingAll() { pingList(store.list()); }

    private void pingList(List<ProfileStore.Profile> all) {
        if (all.isEmpty()) { toast("No servers to ping"); return; }
        toast("Pinging " + all.size() + " servers…");
        // Parallel: sequential pinging with timeouts took 20s+ for 4 servers.
        java.util.concurrent.ExecutorService pool =
                Executors.newFixedThreadPool(Math.max(1, Math.min(8, all.size())));
        for (ProfileStore.Profile p : all) pool.execute(() -> {
                long ms = pingProfile(p);
                savePing(p, ms);
                ui.post(() -> {
                    TextView v = pingViews.get(p.id);
                    if (v != null) {
                        v.setText(ms < 0 ? "no reply" : ms + " ms");
                        v.setTextColor(ms < 0 ? Ui.DANGER
                                : ms < 80 ? Ui.ACCENT : ms < 180 ? Ui.AMBER : Ui.DANGER);
                    }
                });
        });
        pool.shutdown();
    }

    private void fastestServer(boolean fromHome) {
        List<ProfileStore.Profile> all = new ArrayList<>();
        for (ProfileStore.Profile p : store.list()) if (p.inPool) all.add(p);
        if (all.isEmpty()) {
            toast(store.list().isEmpty() ? "Import a server profile first"
                    : "No server is in the auto pool — tick some in Servers → Select");
            selectTab(1);
            return;
        }
        toast("Finding the fastest server…");
        BG.execute(() -> {
            java.util.concurrent.ConcurrentHashMap<String, Long> results =
                    new java.util.concurrent.ConcurrentHashMap<>();
            java.util.concurrent.CountDownLatch latch =
                    new java.util.concurrent.CountDownLatch(all.size());
            java.util.concurrent.ExecutorService pool =
                    Executors.newFixedThreadPool(Math.max(1, Math.min(8, all.size())));
            for (ProfileStore.Profile p : all) pool.execute(() -> {
                long ms = pingProfile(p);
                savePing(p, ms);
                results.put(p.id, ms);
                ui.post(() -> {
                    TextView v = pingViews.get(p.id);
                    if (v != null) v.setText(ms < 0 ? "no reply" : ms + " ms");
                });
                latch.countDown();
            });
            pool.shutdown();
            try { latch.await(10, java.util.concurrent.TimeUnit.SECONDS); }
            catch (Exception ignored) { }
            ProfileStore.Profile best = null;
            long bestScore = Long.MAX_VALUE, bestMs = -1;
            long now = System.currentTimeMillis();
            for (ProfileStore.Profile p : all) {
                long ms = results.containsKey(p.id) ? results.get(p.id) : -1;
                long score = Logic.candidateScore(ms, ms >= 0 ? 0 : Long.MAX_VALUE,
                        p.country);
                if (score < bestScore) { bestScore = score; best = p; bestMs = ms; }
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
                        + " (" + (chosenMs < 0 ? "nearest by distance" : chosenMs + " ms") + ")");
                toast(chosenMs < 0
                        ? "No server replied to ping — using nearest: " + chosen.name
                        : "Fastest: " + chosen.name + " — " + chosenMs + " ms");
                if (ctl.isTunnelUp() || ctl.isBlocked()) {
                    toast("Switching to " + chosen.name + "…");
                    ctl.connect(chosen);
                }
                if (fromHome) selectTab(0); else refresh();
            });
        });
    }

    // ---------------- import / profiles ----------------
    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req == REQ_LOCK) {
            if (result != RESULT_OK) { finish(); return; }
            lockPending = false;
            lastUnlockMs = System.currentTimeMillis();
            if (pendingConnect) {
                pendingConnect = false;
                ui.postDelayed(this::onConnectTap, 300);
            }
            return;
        }
        if (req == REQ_VPN) {
            if (result == RESULT_OK) {
                toast("VPN permission allowed — connecting…");
                ProfileStore.Profile ap = store.byId(store.activeId());
                if (ap != null) doConnect(ap);
            } else {
                toast("VPN permission denied — VPN cannot connect or block traffic");
                refresh();
            }
            return;
        }
        if (req == REQ_QR_CAM) {
            if (result == RESULT_OK && qrCamUri != null) decodeQr(qrCamUri);
            else toast("QR scan cancelled");
            return;
        }
        if (result != RESULT_OK || data == null) return;
        if (req == REQ_FILES) {
            List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null)
                for (int i = 0; i < data.getClipData().getItemCount(); i++)
                    uris.add(data.getClipData().getItemAt(i).getUri());
            else if (data.getData() != null) uris.add(data.getData());
            if (!uris.isEmpty()) readMultiple(uris);
            return;
        }
        if (data.getData() == null) return;
        Uri uri = data.getData();
        if (req == REQ_BACKUP) readText(uri, this::importBackup);
        else if (req == REQ_FILE) readText(uri, t -> importConf(t, displayName(uri)));
        else if (req == REQ_QR) decodeQr(uri);
        else if (req == REQ_ZIP) importZip(uri);
    }

    /** Multiple choice: pick several .conf files in one go. */
    private void pickFiles() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES,
                new String[]{"text/plain", "application/octet-stream", "*/*"});
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        try { startActivityForResult(i, REQ_FILES); }
        catch (Exception e) { toast("Could not open file picker: " + e.getMessage()); }
    }

    private String displayName(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) { }
        String seg = uri.getLastPathSegment();
        return seg == null ? "" : seg;
    }

    private String readUriText(Uri uri) throws Exception {
        try (InputStream in = getContentResolver().openInputStream(uri);
             BufferedReader r = new BufferedReader(
                     new InputStreamReader(in, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line).append('\n');
                if (sb.length() > 262144) throw new Exception("file too large");
            }
            return sb.toString();
        }
    }

    private void readMultiple(List<Uri> uris) {
        toast("Reading " + uris.size() + " file(s)…");
        BG.execute(() -> {
            List<String[]> items = new ArrayList<>(); // filename, conf or null, error
            for (Uri uri : uris) {
                String name = displayName(uri);
                try { items.add(new String[]{name, readUriText(uri), null}); }
                catch (Exception e) {
                    items.add(new String[]{name, null, "could not read file"});
                }
            }
            ui.post(() -> multiImportPreview(items));
        });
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
        BG.execute(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri);
                 BufferedReader r = new BufferedReader(
                         new InputStreamReader(in, StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = r.readLine()) != null) {
                    sb.append(line).append('\n');
                    if (sb.length() > 262144) throw new Exception("file too large");
                }
                ui.post(() -> cb.onText(sb.toString()));
            } catch (Exception e) {
                ui.post(() -> toast("Could not read file: " + e.getMessage()));
            }
        });
    }

    private void decodeQr(Uri uri) {
        BG.execute(() -> {
            Bitmap bmp = null;
            try {
              try (InputStream in = getContentResolver().openInputStream(uri)) {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeStream(in, null, o);
                int sample = 1;
                while (o.outWidth / sample > 2048 || o.outHeight / sample > 2048)
                    sample *= 2;
                BitmapFactory.Options o2 = new BitmapFactory.Options();
                o2.inSampleSize = sample;
                try (InputStream in2 = getContentResolver().openInputStream(uri)) {
                    bmp = BitmapFactory.decodeStream(in2, null, o2);
                }
              }
            } catch (Exception ignored) { }
            try {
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

    private void importConf(String conf) { importConf(conf, null); }

    private ProfileStore.Profile findDuplicate(String conf) {
        for (ProfileStore.Profile p : store.list())
            if (Logic.isDuplicate(conf, p.conf)) return p;
        return null;
    }

    /** Import preview: auto-detected server/country shown before saving. */
    private void importConf(String conf, String filename) {
        String problem = Logic.configProblem(conf);
        if (problem != null) {
            toast("Config problem: " + problem);
            return;
        }
        try {
            Config.parse(new ByteArrayInputStream(conf.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            toast("Config error: " + e.getMessage());
            return;
        }
        Logic.Detected det = Logic.detectServer(conf, filename);
        ProfileStore.Profile dup = findDuplicate(conf);
        final String[] chosenCountry = {det.country};
        EditText nameIn = styledInput("Profile name", Logic.profileNameFor(deviceId(), det, filename));
        TextView countryBtn = tv("", 15, Ui.ACCENT, true);
        countryBtn.setPadding(0, dp(8), 0, dp(8));
        Runnable labelCountry = () -> countryBtn.setText(chosenCountry[0].isEmpty()
                ? "Country: Unknown — tap to choose"
                : "Country: " + chosenCountry[0]
                        + (Logic.codeForCountry(chosenCountry[0]).isEmpty() ? ""
                           : " (" + Logic.codeForCountry(chosenCountry[0]) + ")")
                        + " — tap to change");
        labelCountry.run();
        countryBtn.setOnClickListener(v -> pickCountry(c -> {
            chosenCountry[0] = c; labelCountry.run();
        }));
        LinearLayout box = dialogBox();
        box.addView(tv(det.known()
                ? "Detected server: " + det.country
                        + (det.serverLabel.isEmpty() ? "" : " · " + det.serverLabel)
                        + (det.provider.isEmpty() ? "" : " (" + det.provider + ")")
                : "Unknown server — country could not be detected. "
                        + "Pick it below, or connect once and the app will confirm it from the IP.",
                15, Ui.TEXT, true));
        String allowedIps = Logic.configValue(conf, "AllowedIPs");
        boolean splitCfg = (allowedIps != null && !allowedIps.contains("0.0.0.0/0"))
                || Logic.configValue(conf, "ExcludedApplications") != null
                || Logic.configValue(conf, "IncludedApplications") != null;
        if (splitCfg) box.addView(tv("⚠ Split-tunnel config: some traffic "
                + "bypasses the VPN (AllowedIPs / excluded apps). "
                + "You will NOT be fully protected.", 13.5f, Ui.AMBER, true));
        box.addView(tv("Endpoint: " + det.endpoint
                + (det.dns.isEmpty() ? "" : "\nDNS: " + det.dns), 13, Ui.MUTED, false));
        if (dup != null)
            box.addView(tv("Already saved as \"" + dup.name
                    + "\" (same server + key). Replace it, keep both, or cancel.",
                    13.5f, Ui.AMBER, true));
        box.addView(tv("Profile name", 13, Ui.MUTED, true));
        box.addView(nameIn);
        box.addView(countryBtn);
        AlertDialog.Builder b = dialog().setTitle("Import server").setView(box)
                .setPositiveButton(dup == null ? "Save" : "Keep both", (d, w) -> {
                    try {
                        String nm = nameIn.getText().toString().trim();
                        ProfileStore.Profile p = store.add(
                                nm.isEmpty() ? Logic.profileNameFor(deviceId(), det, filename) : nm,
                                chosenCountry[0], conf);
                        store.setActive(p.id);
                        AppLog.log(this, "Imported " + p.name
                                + (det.known() ? " (detected " + det.country + ")" : " (unknown server)"));
                        toast("Profile added — tap the ring to connect");
                        selectTab(0);
                    } catch (Exception e) { toast("Save failed: " + e.getMessage()); }
                })
                .setNegativeButton("Cancel", null);
        if (dup != null) b.setNeutralButton("Replace existing", (d, w) -> {
            try {
                dup.name = nameIn.getText().toString().trim();
                dup.country = chosenCountry[0];
                dup.conf = conf;
                store.save(dup);
                store.setActive(dup.id);
                toast("Replaced \"" + dup.name + "\"");
                selectTab(0);
            } catch (Exception e) { toast("Save failed: " + e.getMessage()); }
        });
        b.show();
    }

    private interface CountryCb { void onCountry(String c); }

    /** Multiple-choice country picker (single choice list). */
    private void pickCountry(CountryCb cb) {
        dialog().setTitle("Choose country")
                .setItems(Logic.countryNames(),
                        (d, which) -> cb.onCountry(Logic.countryNameAt(which)))
                .setNegativeButton("Cancel", null).show();
    }

    /**
     * Multiple files at once: preview list with tick boxes (multiple choice),
     * each auto-detected; duplicates/invalid marked honestly.
     * items: [filename, confOrNull, errorOrNull]
     */
    private void multiImportPreview(List<String[]> items) {
        if (items.size() == 1 && items.get(0)[1] != null) {
            importConf(items.get(0)[1], items.get(0)[0]);
            return;
        }
        List<String> labels = new ArrayList<>();
        java.util.Set<String> batchKeys = new java.util.HashSet<>();
        List<Logic.Detected> dets = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        boolean[] checked = new boolean[items.size()];
        for (int i = 0; i < items.size(); i++) {
            String name = items.get(i)[0], conf = items.get(i)[1], err = items.get(i)[2];
            Logic.Detected det = conf == null ? new Logic.Detected()
                    : Logic.detectServer(conf, name);
            dets.add(det);
            String problem = err;
            if (problem == null) problem = Logic.configProblem(conf);
            if (problem == null) {
                try {
                    Config.parse(new ByteArrayInputStream(
                            conf.getBytes(StandardCharsets.UTF_8)));
                } catch (Exception e) { problem = "config error"; }
            }
            ProfileStore.Profile dup = problem == null ? findDuplicate(conf) : null;
            if (problem == null && dup == null
                    && !batchKeys.add(Logic.duplicateKey(conf)))
                problem = "duplicate inside this batch";
            errors.add(problem);
            checked[i] = problem == null && dup == null;
            labels.add((det.known() ? det.country
                            + (det.serverLabel.isEmpty() ? "" : " · " + det.serverLabel)
                            : "Unknown server")
                    + "\n" + name
                    + (det.endpoint.isEmpty() ? "" : "  •  " + det.endpoint)
                    + (problem != null ? "\n✗ " + problem
                       : dup != null ? "\nAlready saved as \"" + dup.name + "\" — tick to keep both"
                       : ""));
        }
        dialog().setTitle("Import " + items.size() + " files — tick servers to add")
                .setMultiChoiceItems(labels.toArray(new String[0]), checked,
                        (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("Import ticked", (d, w) -> {
                    int imported = 0, skipped = 0, failed = 0;
                    StringBuilder summary = new StringBuilder();
                    ProfileStore.Profile last = null;
                    for (int i = 0; i < items.size(); i++) {
                        String name = items.get(i)[0], conf = items.get(i)[1];
                        if (!checked[i]) {
                            skipped++;
                            summary.append("• ").append(name).append(" — skipped")
                                    .append(errors.get(i) != null
                                            ? " (" + errors.get(i) + ")" : "").append("\n");
                            continue;
                        }
                        if (errors.get(i) != null) {
                            failed++;
                            summary.append("✗ ").append(name).append(" — ")
                                    .append(errors.get(i)).append("\n");
                            continue;
                        }
                        try {
                            Logic.Detected det = dets.get(i);
                            last = store.add(Logic.profileNameFor(deviceId(), det, name), det.country, conf);
                            imported++;
                            summary.append("✓ ").append(Logic.profileNameFor(deviceId(), det, name))
                                    .append(" (").append(name).append(")\n");
                        } catch (Exception e) {
                            failed++;
                            summary.append("✗ ").append(name)
                                    .append(" — save failed\n");
                        }
                    }
                    if (last != null && store.byId(store.activeId()) == null)
                        store.setActive(last.id);
                    AppLog.log(this, "Multi-import: " + imported + " imported, "
                            + skipped + " skipped, " + failed + " failed");
                    dialog().setTitle("Import done: " + imported + " added, "
                                    + skipped + " skipped, " + failed + " failed")
                            .setMessage(summary.toString().trim())
                            .setPositiveButton("OK", (dd, ww) -> selectTab(1))
                            .show();
                    refresh();
                })
                .setNegativeButton("Cancel", null).show();
    }

    // ---------------- multi-select batch actions ----------------
    private List<ProfileStore.Profile> selectedProfiles() {
        List<ProfileStore.Profile> out = new ArrayList<>();
        for (ProfileStore.Profile p : store.list())
            if (selectedIds.contains(p.id)) out.add(p);
        return out;
    }

    private void renderBatchBar() {
        if (batchBar == null) return;
        batchBar.removeAllViews();
        if (!selectMode) return;
        List<ProfileStore.Profile> sel = selectedProfiles();
        LinearLayout card = card(batchBar);
        card.addView(tv(sel.size() + " selected — tap servers to tick/untick",
                15, Ui.TEXT, true));
        LinearLayout r1 = rowOf(card);
        TextView ping = pillButton(r1, "Ping selected", false, v -> {
            if (sel.isEmpty()) { toast("Tick at least one server first"); return; }
            pingList(sel);
        });
        r1.removeView(ping); r1.addView(ping, weight(1f, 10));
        TextView fav = pillButton(r1, "Favourite", false, v -> {
            if (sel.isEmpty()) { toast("Tick at least one server first"); return; }
            for (ProfileStore.Profile p : sel) {
                p.favourite = true;
                try { store.save(p); } catch (Exception ignored) { }
            }
            toast(sel.size() + " marked favourite");
            refresh();
        });
        r1.removeView(fav); r1.addView(fav, weight(1f, 10));
        LinearLayout r2 = rowOf(card);
        TextView pool = pillButton(r2, "Auto pool on/off", false, v -> {
            if (sel.isEmpty()) { toast("Tick at least one server first"); return; }
            boolean turnOn = false;
            for (ProfileStore.Profile p : sel) if (!p.inPool) turnOn = true;
            for (ProfileStore.Profile p : sel) {
                p.inPool = turnOn;
                try { store.save(p); } catch (Exception ignored) { }
            }
            toast(sel.size() + (turnOn
                    ? " added to fastest/failover pool"
                    : " removed from fastest/failover pool"));
            refresh();
        });
        r2.removeView(pool); r2.addView(pool, weight(1f, 10));
        TextView del = pillButton(r2, "Delete selected", false, v -> {
            if (sel.isEmpty()) { toast("Tick at least one server first"); return; }
            dialog().setTitle("Delete " + sel.size() + " servers?")
                    .setMessage("Ticked profiles will be deleted from this phone.")
                    .setPositiveButton("Delete", (d, w) -> {
                        for (ProfileStore.Profile p : sel) {
                            if (ctl.isTunnelUp() && p.id.equals(ctl.currentProfileId()))
                                ctl.disconnectAndRestore();
                            store.delete(p);
                        }
                        selectedIds.clear();
                        toast(sel.size() + " deleted");
                        refresh();
                    })
                    .setNegativeButton("Cancel", null).show();
        });
        del.setTextColor(Ui.DANGER);
        r2.removeView(del); r2.addView(del, weight(1f, 10));
        TextView all = pillButton(card, "Select all / none", false, v -> {
            if (selectedIds.size() == store.list().size()) selectedIds.clear();
            else for (ProfileStore.Profile p : store.list()) selectedIds.add(p.id);
            refresh();
        });
        all.setTextColor(Ui.ACCENT);
    }

    /** After a real IP check while connected, label an unknown-country profile. */
    private void maybeAutoLabelCountry(String measuredCountry) {
        if (!ctl.isTunnelUp() || measuredCountry == null || measuredCountry.isEmpty())
            return;
        ProfileStore.Profile p = store.byId(ctl.currentProfileId());
        if (p == null || !p.country.isEmpty()) return;
        p.country = measuredCountry;
        if (p.name.startsWith("Server ·") || p.name.equals("My VPN"))
            p.name = measuredCountry + " VPN";
        try {
            store.save(p);
            AppLog.log(this, "Country confirmed from IP check: " + measuredCountry);
            toast("Server country confirmed: " + measuredCountry);
            refresh();
        } catch (Exception ignored) { }
    }


    private void profileMenu(ProfileStore.Profile p) {
        String[] items = {"Select server", "Select multiple…",
                p.favourite ? "Remove favourite" : "Mark favourite",
                p.inPool ? "Remove from auto pool" : "Add to auto pool",
                "Move up", "Move down", "Rename / country", "Exclude apps from VPN",
                "Only chosen apps use VPN", "Set tag / group", "Ping history",
                "Export as QR code", "Copy config (private key!)", "Delete"};
        dialog().setTitle(p.name).setItems(items, (d, which) -> {
            if (which == 0) {
                store.setActive(p.id);
                if ((ctl.isTunnelUp() || ctl.isBlocked())
                        && !p.id.equals(ctl.currentProfileId())) ctl.connect(p);
                refresh();
            }
            else if (which == 1) { selectMode = true; selectedIds.add(p.id); selectTab(1); }
            else if (which == 2) { p.favourite = !p.favourite;
                try { store.save(p); } catch (Exception e) { toast(e.getMessage()); } refresh(); }
            else if (which == 3) { p.inPool = !p.inPool;
                try { store.save(p); } catch (Exception e) { toast(e.getMessage()); }
                toast(p.name + (p.inPool ? " in auto pool" : " out of auto pool")); refresh(); }
            else if (which == 4 || which == 5) moveProfile(p, which == 4 ? -1 : 1);
            else if (which == 6) renameDialog(p);
            else if (which == 7) splitTunnelDialog(p, false);
            else if (which == 8) splitTunnelDialog(p, true);
            else if (which == 9) tagDialog(p);
            else if (which == 10) pingHistoryDialog(p);
            else if (which == 11) exportQr(p);
            else if (which == 12) copyConfig(p);
            else dialog().setTitle("Delete profile?")
                    .setMessage(p.name + " profile will be deleted.")
                    .setPositiveButton("Delete", (dd, w) -> {
                        if (ctl.isTunnelUp() && p.id.equals(ctl.currentProfileId()))
                            ctl.disconnectAndRestore();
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
                        toast("Config copied — clipboard auto-clears in 60 seconds");
                        ui.postDelayed(() -> { try {
                            ClipData cur = cm.getPrimaryClip();
                            if (cur != null && cur.getItemCount() > 0
                                    && p.conf.equals(String.valueOf(cur.getItemAt(0).coerceToText(this))))
                                cm.setPrimaryClip(ClipData.newPlainText("", ""));
                        } catch (Exception ignored) { } }, 60000);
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
        TextView pick = tv("Choose country from list", 14, Ui.ACCENT, true);
        pick.setPadding(0, dp(8), 0, dp(8));
        pick.setOnClickListener(v -> pickCountry(countryIn::setText));
        box.addView(pick);
        dialog().setTitle("Rename / country").setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    String nn = nameIn.getText().toString().trim();
                    if (!nn.isEmpty()) p.name = nn;
                    p.country = countryIn.getText().toString().trim();
                    try { store.save(p); } catch (Exception e) { toast(e.getMessage()); }
                    refresh();
                }).setNegativeButton("Cancel", null).show();
    }

    private void splitTunnelDialog(ProfileStore.Profile p, boolean inverse) {
        toast("Loading app list…");
        BG.execute(() -> {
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
            // sort apps alphabetically for findability
            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < names.size(); i++) order.add(i);
            final List<String> names0 = names;
            order.sort((a, b) -> names0.get(a).compareToIgnoreCase(names0.get(b)));
            List<String> sNames = new ArrayList<>(), sPkgs = new ArrayList<>();
            for (int i : order) { sNames.add(names.get(i)); sPkgs.add(pkgs.get(i)); }
            names.clear(); names.addAll(sNames); pkgs.clear(); pkgs.addAll(sPkgs);
            List<String> excluded = inverse ? Logic.includedApps(p.conf)
                    : Logic.excludedApps(p.conf);
            boolean[] checked = new boolean[pkgs.size()];
            for (int i = 0; i < pkgs.size(); i++) checked[i] = excluded.contains(pkgs.get(i));
            ui.post(() -> dialog().setTitle(inverse ? "Only these apps use the VPN"
                            : "Apps that bypass the VPN")
                    .setMultiChoiceItems(names.toArray(new String[0]), checked,
                            (d, which, isChecked) -> checked[which] = isChecked)
                    .setPositiveButton("Save", (d, w) -> {
                        List<String> sel = new ArrayList<>();
                        for (int i = 0; i < pkgs.size(); i++)
                            if (checked[i]) sel.add(pkgs.get(i));
                        p.conf = inverse ? Logic.withIncludedApps(p.conf, sel)
                                : Logic.withExcludedApps(p.conf, sel);
                        try {
                            Config.parse(new ByteArrayInputStream(
                                    p.conf.getBytes(StandardCharsets.UTF_8)));
                            store.save(p);
                            toast(sel.size() + (inverse
                                    ? " apps will use the VPN, others bypass. "
                                    : " apps excluded from VPN. ")
                                    + "Applies from the next connection.");
                        } catch (Exception e) { toast("Save failed: " + e.getMessage()); }
                        refresh();
                    })
                    .setNegativeButton("Cancel", null).show());
        });
    }

    /** This install's own ID, generated once. Every phone gets a different
     *  one, so each device creates and names its OWN free config. */
    private String deviceId() {
        String id = prefs.getString("device_id", null);
        if (!Logic.validDeviceId(id)) {
            id = Logic.formatDeviceId(new java.security.SecureRandom().nextInt());
            prefs.edit().putString("device_id", id).commit();
        }
        return id;
    }
    private void copyDeviceId() {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("device id", deviceId()));
        toast("Copied: " + deviceId() + " — paste it as the config name on Proton");
    }
    /** Prominent per-device identity card (Guide/Home/Servers/Settings). */
    private void deviceIdCard(LinearLayout parent) {
        LinearLayout c = card(parent);
        c.addView(tv("THIS PHONE'S OWN PROFILE NAME", 12, Ui.FAINT, true));
        TextView id = tv(deviceId(), 26, Ui.ACCENT, true);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(-1, -2);
        ilp.setMargins(0, dp(4), 0, dp(2));
        c.addView(id, ilp);
        c.addView(tv("Every phone gets a different ID. On Proton's site, "
                + "paste this exact name in the config name box — the app "
                + "cannot type into Proton's website for you, so Copy makes "
                + "it one paste. Imported profiles are auto-named with it.",
                13, Ui.MUTED, false));
        pillButton(c, "Copy profile name: " + deviceId(), true, v -> copyDeviceId());
    }
    private void openUrl(String url) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (Exception e) { toast("Could not open browser: " + e.getMessage()); }
    }
    /** Guided own-config setup. Honest limit: the app cannot create a
     *  Proton account/config for you — that is per user on Proton's site.
     *  Each phone needs its own free config; never share a .conf.
     *  v1.6.1: full Config Guide screen in the menu — both videos embedded
     *  offline plus a 13-step checklist with working buttons. */
    private void protonGuide() { showGuide(); }

    private void playGuideVideo(int res, String title) {
        Intent i = new Intent(this, VideoActivity.class);
        i.putExtra(VideoActivity.EXTRA_RES, res);
        i.putExtra(VideoActivity.EXTRA_TITLE, title);
        startActivity(i);
    }

    private int guideMask() { return prefs.getInt("guide_done_mask", 0); }

    private void setGuideDone(int step, boolean done) {
        int mask = guideMask();
        if (Logic.guideDone(mask, step) != done)
            prefs.edit().putInt("guide_done_mask", Logic.guideToggle(mask, step)).apply();
        renderGuideSteps();
    }

    // ---- Dedicated Animation / Appearance screens (v1.9.6 diagram) ----
    // All animation work in ONE screen, all colour/UI in ONE screen,
    // serial order, live preview, back returns to Settings group.
    // Changes apply in place; the screen reopens itself after an
    // appearance rebuild so the user is never thrown out.
    private void showSubScreen(String kind) {
        if (rootFrame == null) return;
        if (subOverlay != null) hideSubScreen();
        subKind = kind;
        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(Ui.BG);
        overlay.setClickable(true); overlay.setFocusable(true);
        overlay.setElevation(dp(24));
        overlay.setContentDescription("animation".equals(kind) ? "Animation" : "Appearance");
        overlay.addView(new Ui.BgView(this), new FrameLayout.LayoutParams(-1, -1));
        // Sticky layout: header + live preview ALWAYS visible at top,
        // only the options below scroll (v1.9.6 preview fix).
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        overlay.addView(col, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout headWrap = new LinearLayout(this);
        headWrap.setOrientation(LinearLayout.VERTICAL);
        int wdp0 = getResources().getConfiguration().screenWidthDp;
        int side0 = wdp0 > 840 ? dp((wdp0 - 760) / 2) : wdp0 > 600 ? dp(64) : dp(22);
        headWrap.setPadding(side0, dp(30), side0, dp(6));
        col.addView(headWrap);
        LinearLayout previewBox = new LinearLayout(this);
        previewBox.setOrientation(LinearLayout.VERTICAL);
        previewBox.setPadding(side0, dp(4), side0, dp(8));
        col.addView(previewBox);
        LinearLayout[] holder = new LinearLayout[1];
        ScrollView scroll = pageScroll(holder);
        subScrollView = scroll;
        LinearLayout root = holder[0];
        root.setPadding(side0, dp(6), side0, dp(48));
        col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        LinearLayout head = rowOf(headWrap);
        TextView back = tv("‹  Back", 15, Ui.TEXT, true);
        back.setPadding(dp(14), dp(11), dp(16), dp(11));
        back.setBackground(Ui.rounded(this, Ui.CARD2, 14));
        back.setClickable(true); back.setContentDescription("Back to Settings");
        Ui.addRipple(back, 14);
        back.setOnClickListener(v -> { haptic(v); hideSubScreen(); });
        head.addView(back);
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(14), 0, 0, 0);
        titles.addView(tv("animation".equals(kind) ? "Animation" : "Appearance",
                24, Ui.TEXT, true));
        titles.addView(tv("animation".equals(kind)
                ? "Every motion setting, one place — tap a style, preview plays"
                : "Colour and UI style, one place — applies instantly, stays here",
                13, Ui.MUTED, false));
        head.addView(titles, new LinearLayout.LayoutParams(0, -2, 1f));
        if ("animation".equals(kind)) buildAnimationScreen(root, previewBox);
        else buildAppearanceScreen(root, previewBox);
        subOverlay = overlay;
        if (mainCol != null) mainCol.setVisibility(View.INVISIBLE);
        rootFrame.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        if (subScroll > 0) { final int sy = subScroll; subScroll = 0;
            scroll.post(() -> scroll.scrollTo(0, sy)); }
        if (Ui.animOn(this)) Ui.animateEnter(overlay, Logic.MOTION_PAGE_MS, 0, 1);
    }
    private void hideSubScreen() {
        if (subOverlay == null) return;
        View overlay = subOverlay;
        subOverlay = null; subKind = "";
        if (rootFrame != null) rootFrame.removeView(overlay);
        if (mainCol != null) mainCol.setVisibility(View.VISIBLE);
        refresh();
    }
    private interface IntCb { void onValue(int v); }
    private void sliderRow(LinearLayout parent, String label, int min, int max,
                           int value, String unit, IntCb cb, Runnable onDone) {
        TextView lab = tv(label + ": " + value + unit, 14, Ui.TEXT, true);
        parent.addView(lab);
        SeekBar bar = new SeekBar(this);
        bar.setMax(max - min);
        bar.setProgress(Math.max(0, Math.min(max - min, value - min)));
        bar.setContentDescription(label);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean user) {
                if (!user) return;
                int v = min + p;
                lab.setText(label + ": " + v + unit);
                safeAppearance(() -> cb.onValue(v));
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                if (onDone != null) safeAppearance(onDone);
            }
        });
        parent.addView(bar, new LinearLayout.LayoutParams(-1, -2));
    }
    private static final String[] PRESET_KEYS = {
            "theme", "anim_style", "anim_speed", "anim_stagger", "ui_style",
            "accent_custom", "corner_radius", "glass_opacity", "font_scale",
            "density", "drift_speed", "press_effect", "haptic_strength",
            "haptics", "custom_duration", "custom_overshoot",
            "custom_stagger_ms", "custom_direction", "custom_bg",
            "custom_surface", "custom_text"};
    private void savePreset() {
        try {
            org.json.JSONObject o = new org.json.JSONObject();
            java.util.Map<String, ?> all = prefs.getAll();
            for (String k : PRESET_KEYS) if (all.containsKey(k)) o.put(k, all.get(k));
            prefs.edit().putString("my_preset", o.toString()).apply();
            toast("My preset saved — animation + appearance together");
        } catch (Exception e) { toast("Preset save failed"); }
    }
    private void applyPreset() {
        String json = prefs.getString("my_preset", "");
        if (json.isEmpty()) { toast("No preset saved yet — customise, then Save my preset"); return; }
        safeAppearance(() -> {
            try {
                org.json.JSONObject o = new org.json.JSONObject(json);
                SharedPreferences.Editor e = prefs.edit();
                for (String k : PRESET_KEYS) if (o.has(k)) {
                    Object v = o.get(k);
                    if (v instanceof Boolean) e.putBoolean(k, (Boolean) v);
                    else e.putInt(k, o.optInt(k, 0));
                }
                e.apply();
                Ui.reloadMotion(this);
                toast("My preset applied");
                applyAppearanceInPlace();
            } catch (Exception ex) { toast("Preset could not apply"); }
        });
    }
    private void presetRows(LinearLayout parent) {
        pillButton(parent, "Save my preset (animation + appearance)", true,
                v -> savePreset());
        pillButton(parent, "Apply my preset", false, v -> applyPreset());
    }
    private void colourPicker(String title, String key, int current) {
        final int original = current;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(10), dp(18), dp(8));
        TextView sample = tv(title + " — preview", 15, Ui.TEXT, true);
        sample.setGravity(Gravity.CENTER);
        sample.setPadding(dp(12), dp(16), dp(12), dp(16));
        box.addView(sample, new LinearLayout.LayoutParams(-1, -2));
        float[] hsv = {160f, 0.6f, 0.5f};
        if (current != 0) android.graphics.Color.colorToHSV(current, hsv);
        Runnable paint = () -> {
            int c = prefs.getInt(key, 0);
            sample.setBackground(Ui.rounded(this, c != 0 ? c : Ui.CARD2, 14));
            sample.setTextColor(Logic.onAccentFor(c != 0 ? c : Ui.CARD2));
        };
        String[] labels = {"Hue", "Saturation", "Brightness"};
        int[] maxes = {360, 100, 100};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            box.addView(tv(labels[i], 13, Ui.FAINT, true));
            SeekBar bar = new SeekBar(this);
            bar.setMax(maxes[i]);
            bar.setProgress(idx == 0 ? (int) hsv[0]
                    : idx == 1 ? (int) (hsv[1] * 100) : (int) (hsv[2] * 100));
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar sb, int p, boolean user) {
                    if (!user) return;
                    hsv[idx] = idx == 0 ? p : p / 100f;
                    prefs.edit().putInt(key,
                            Logic.hsvToArgb(hsv[0], hsv[1], hsv[2])).apply();
                    paint.run();
                }
                @Override public void onStartTrackingTouch(SeekBar sb) { }
                @Override public void onStopTrackingTouch(SeekBar sb) { }
            });
            box.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        }
        AlertDialog d = dialog().setTitle(title).setView(box)
                .setPositiveButton("Apply everywhere", (dd, w) -> applyAppearanceInPlace())
                .setNeutralButton("Style default", (dd, w) -> {
                    prefs.edit().putInt(key, 0).apply(); applyAppearanceInPlace();
                })
                .setNegativeButton("Cancel", (dd, w) ->
                        prefs.edit().putInt(key, original).apply()).create();
        d.setOnCancelListener(dd -> prefs.edit().putInt(key, original).apply());
        d.show();
        paint.run();
    }

    private void buildAnimationScreen(LinearLayout root, LinearLayout previewBox) {
        LinearLayout preview = card(previewBox);
        preview.setGravity(Gravity.CENTER_HORIZONTAL);
        Ui.LogoView pvLogo = new Ui.LogoView(this);
        preview.addView(pvLogo, new LinearLayout.LayoutParams(dp(64), dp(64)));
        LinearLayout[] pvCards = new LinearLayout[3];
        for (int i = 0; i < 3; i++) {
            pvCards[i] = new LinearLayout(this);
            pvCards[i].setOrientation(LinearLayout.HORIZONTAL);
            pvCards[i].setGravity(Gravity.CENTER_VERTICAL);
            pvCards[i].setBackground(Ui.glassCard(this));
            pvCards[i].setPadding(dp(12), dp(10), dp(12), dp(10));
            String[] pvText = Logic.PREVIEW_CARDS;
            int[] pvIcons = {Ui.IconView.GLOBE, Ui.IconView.GAUGE, Ui.IconView.SHIELD};
            pvCards[i].addView(new Ui.IconView(this, pvIcons[i], Ui.ACCENT),
                    new LinearLayout.LayoutParams(dp(24), dp(24)));
            TextView t = tv(pvText[i], 14, Ui.TEXT, true);
            t.setPadding(dp(10), 0, 0, 0);
            pvCards[i].addView(t);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(0, dp(8), 0, 0);
            preview.addView(pvCards[i], lp);
        }
        TextView pvLabel = tv("", 13, Ui.MUTED, false);
        pvLabel.setGravity(Gravity.CENTER);
        preview.addView(pvLabel);
        Runnable replay = () -> safeAppearance(() -> {
            int st = settings.animStyle();
            pvLabel.setText(Logic.ANIM_NAMES[st] + " — " + Logic.ANIM_DESCS[st]
                    + (Ui.reducedMotion(this)
                        ? "\nPhone Remove-animations is ON, so motion stays off." : ""));
            if (!Ui.animOn(this)) return;
            Ui.animateEnter(pvLogo, Logic.MOTION_ENTER_MS, 0, 1);
            for (int i = 0; i < 3; i++)
                Ui.animateEnter(pvCards[i], Logic.MOTION_ENTER_MS,
                        Logic.animStaggers(st) && settings.animStagger()
                                ? Logic.staggerDelayMs(i + 1) : 0, 1);
        });
        pillButton(preview, "Replay preview", false, v -> replay.run());

        sectionTitle(root, "ANIMATION STYLE — 12 STYLES");
        LinearLayout styles = card(root);
        TextView[] rows = new TextView[Logic.ANIM_NAMES.length];
        for (int i = 0; i < Logic.ANIM_NAMES.length; i++) {
            final int idx = i;
            TextView row = tv("", 15, Ui.TEXT, true);
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            row.setClickable(true); row.setMinimumHeight(dp(52));
            Ui.addRipple(row, 14);
            row.setOnClickListener(v -> safeAppearance(() -> {
                haptic(v);
                settings.setAnimStyle(idx);
                Ui.reloadMotion(this); // in place, never exits
                for (int j = 0; j < rows.length; j++) {
                    boolean sel = j == idx;
                    rows[j].setText((sel ? "●  " : "○  ") + Logic.ANIM_NAMES[j]
                            + "\n     " + Logic.ANIM_DESCS[j]);
                    rows[j].setTextColor(sel ? Ui.ACCENT : Ui.TEXT);
                    rows[j].setBackground(sel ? Ui.outlined(this, Ui.CARD2, 14) : null);
                }
                replay.run();
            }));
            rows[i] = row;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(0, dp(6), 0, 0);
            styles.addView(row, lp);
        }
        int cur = settings.animStyle();
        for (int j = 0; j < rows.length; j++) {
            boolean sel = j == cur;
            rows[j].setText((sel ? "●  " : "○  ") + Logic.ANIM_NAMES[j]
                    + "\n     " + Logic.ANIM_DESCS[j]);
            rows[j].setTextColor(sel ? Ui.ACCENT : Ui.TEXT);
            rows[j].setBackground(sel ? Ui.outlined(this, Ui.CARD2, 14) : null);
        }

        sectionTitle(root, "SPEED & FEEL");
        LinearLayout feel = card(root);
        pillButton(feel, "Animation speed: "
                + new String[]{"Slow", "Normal", "Fast"}[settings.animSpeed()],
                false, v -> choiceDialog("Animation speed",
                        new String[]{"Slow", "Normal", "Fast"}, settings.animSpeed(),
                        which -> { settings.setAnimSpeed(which); Ui.reloadMotion(this);
                            applyAppearanceInPlace(); }));
        switchRow(feel, Ui.IconView.BOLT, "Stagger cards",
                "Cards enter one after another (where the style uses it)",
                settings.animStagger(), on -> { settings.setAnimStagger(on);
                    Ui.reloadMotion(this); replay.run(); });
        pillButton(feel, "Background drift: "
                + new String[]{"Slow", "Normal", "Fast"}[settings.driftSpeed()],
                false, v -> choiceDialog("Background drift speed",
                        new String[]{"Slow", "Normal", "Fast"}, settings.driftSpeed(),
                        which -> { settings.setDriftSpeed(which);
                            Ui.reloadMotion(this); applyAppearanceInPlace(); }));
        pillButton(feel, "Press effect: "
                + new String[]{"Follow animation style", "None", "Scale", "Fade"}[settings.pressEffect()],
                false, v -> choiceDialog("Press effect",
                        new String[]{"Follow animation style", "None", "Scale", "Fade"},
                        settings.pressEffect(),
                        which -> { settings.setPressEffect(which);
                            Ui.reloadMotion(this); applyAppearanceInPlace(); }));
        divider(feel);
        switchRow(feel, Ui.IconView.BOLT, "Haptic feedback", "Small vibration on taps",
                settings.haptics(), on -> settings.setHaptics(on));
        pillButton(feel, "Haptic strength: "
                + new String[]{"Light", "Normal", "Strong"}[settings.hapticStrength()],
                false, v -> choiceDialog("Haptic strength",
                        new String[]{"Light", "Normal", "Strong"},
                        settings.hapticStrength(),
                        which -> { settings.setHapticStrength(which); haptic(v);
                            applyAppearanceInPlace(); }));
        divider(feel);
        pillButton(feel, "Reset animation — Smooth default", false, v -> safeAppearance(() -> {
            settings.setAnimStyle(Logic.DEFAULT_ANIM_STYLE);
            settings.setAnimSpeed(1); settings.setPressEffect(0);
            settings.setAnimStagger(true); settings.setDriftSpeed(1);
            Ui.reloadMotion(this);
            toast("Animation reset — Smooth");
            applyAppearanceInPlace();
        }));
        sectionTitle(root, "CUSTOM ANIMATION — YOUR WAY");
        LinearLayout custom = card(root);
        sliderRow(custom, "Duration", 50, 200, settings.customDuration(), "%",
                v -> { settings.setCustomDuration(v); Ui.reloadMotion(this); },
                replay);
        sliderRow(custom, "Overshoot / bounce amount", 0, 200,
                settings.customOvershoot(), "%",
                v -> { settings.setCustomOvershoot(v); Ui.reloadMotion(this); },
                replay);
        sliderRow(custom, "Stagger delay", 0, 200, settings.customStaggerMs(), " ms",
                v -> { settings.setCustomStaggerMs(v); Ui.reloadMotion(this); },
                replay);
        pillButton(custom, "Direction: " + new String[]{"Auto (style)",
                "From left", "From right", "From bottom", "From top"}[settings.customDirection()],
                false, v -> choiceDialog("Animation direction",
                        new String[]{"Auto (style)", "From left", "From right",
                                "From bottom", "From top"},
                        settings.customDirection(),
                        which -> { settings.setCustomDirection(which);
                            Ui.reloadMotion(this); applyAppearanceInPlace(); }));
        divider(custom);
        presetRows(custom);
        previewBox.post(replay); // auto-play once visible on open
    }
    private void buildAppearanceScreen(LinearLayout root, LinearLayout previewBox) {
        LinearLayout preview = card(previewBox);
        preview.addView(tv("Aegis VPN", 18, Ui.TEXT, true));
        preview.addView(tv("Connected · Singapore · 42 ms", 13, Ui.MUTED, false));
        TextView pvBtn = tv("Pause VPN", 15, Ui.ON_ACCENT, true);
        pvBtn.setGravity(Gravity.CENTER);
        pvBtn.setPadding(dp(12), dp(12), dp(12), dp(12));
        pvBtn.setBackground(Ui.gradientPill(this, Ui.ACCENT2, Ui.ACCENT, 14));
        LinearLayout.LayoutParams pvLp = new LinearLayout.LayoutParams(-1, -2);
        pvLp.setMargins(0, dp(10), 0, 0);
        preview.addView(pvBtn, pvLp);
        if (Ui.animOn(this)) Ui.animateEnter(preview, Logic.MOTION_ENTER_MS, 0, 1);
        sectionTitle(root, "COLOUR & UI STYLE");
        LinearLayout look = card(root);
        String[] themes = {"System (premium dark default)", "Dark", "Light"};
        int themeIdx = Math.max(0, Math.min(2, prefs.getInt("theme", 0)));
        pillButton(look, "Theme: " + themes[themeIdx], true, v ->
                dialog().setTitle("Theme")
                        .setSingleChoiceItems(themes, prefs.getInt("theme", 0), (d, which) -> {
                            prefs.edit().putInt("theme", which).apply();
                            d.dismiss();
                            applyAppearanceInPlace();
                        }).show());
        pillButton(look, "UI design style: " + Logic.UI_NAMES[settings.uiStyle()],
                false, v -> showUiStyles());
        pillButton(look, "Accent colour: " + accentLabel(), false,
                v -> showAccentPicker());
        sectionTitle(root, "SHAPE & TEXT");
        LinearLayout shape = card(root);
        pillButton(shape, "Corner radius: "
                + new String[]{"Sharp", "Default", "Round", "Pill"}[settings.cornerRadius()],
                false, v -> choiceDialog("Corner radius",
                        new String[]{"Sharp", "Default", "Round", "Pill"},
                        settings.cornerRadius(),
                        which -> { settings.setCornerRadius(which); applyAppearanceInPlace(); }));
        pillButton(shape, "Glass opacity: " + (settings.glassOpacity() < 0
                ? "Style default" : Math.round(settings.glassOpacity() * 100f / 255f) + "%"),
                false, v -> showGlassOpacity());
        pillButton(shape, "Font size: "
                + new String[]{"Small", "Normal", "Large", "Extra large"}[settings.fontScale()],
                false, v -> choiceDialog("Font size",
                        new String[]{"Small", "Normal", "Large", "Extra large"},
                        settings.fontScale(),
                        which -> { settings.setFontScale(which); applyAppearanceInPlace(); }));
        pillButton(shape, "Density: "
                + new String[]{"Comfortable", "Compact"}[settings.density()],
                false, v -> choiceDialog("Density",
                        new String[]{"Comfortable", "Compact"}, settings.density(),
                        which -> { settings.setDensity(which); applyAppearanceInPlace(); }));
        sectionTitle(root, "CUSTOM COLOURS — YOUR WAY");
        LinearLayout colours = card(root);
        pillButton(colours, "Background colour"
                + (settings.customBg() != 0 ? " (custom)" : " (style default)"),
                false, v -> colourPicker("Background colour", "custom_bg", settings.customBg()));
        pillButton(colours, "Surface / card colour"
                + (settings.customSurface() != 0 ? " (custom)" : " (style default)"),
                false, v -> colourPicker("Surface colour", "custom_surface", settings.customSurface()));
        pillButton(colours, "Text colour"
                + (settings.customText() != 0 ? " (custom)" : " (style default)"),
                false, v -> colourPicker("Text colour", "custom_text", settings.customText()));
        pillButton(colours, "Accent colour: " + accentLabel(), false,
                v -> showAccentPicker());
        divider(colours);
        presetRows(colours);
        divider(shape);
        pillButton(shape, "Reset appearance — Aegis default", false, v -> safeAppearance(() -> {
            settings.setUiStyle(Logic.DEFAULT_UI_STYLE);
            settings.setAccentCustom(0);
            settings.setCornerRadius(1);
            settings.setGlassOpacity(-1);
            settings.setFontScale(1);
            settings.setDensity(0);
            settings.setCustomBg(0); settings.setCustomSurface(0); settings.setCustomText(0);
            toast("Appearance reset — Aegis");
            applyAppearanceInPlace();
        }));
    }

    private void showGuide() {
        if (guideOverlay != null || rootFrame == null) return;
        FrameLayout overlay = new FrameLayout(this);
        // v1.9.1: sub-screen fully replaces the tab screen — opaque base,
        // touches consumed, underlying column hidden so nothing bleeds
        // through in any animation style (Flip/Slide included).
        overlay.setBackgroundColor(Ui.BG);
        overlay.setClickable(true);
        overlay.setFocusable(true);
        overlay.setElevation(dp(24));
        overlay.setContentDescription("Config Guide");
        overlay.addView(new Ui.BgView(this), new FrameLayout.LayoutParams(-1, -1));
        LinearLayout[] holder = new LinearLayout[1];
        ScrollView scroll = pageScroll(holder);
        LinearLayout root = holder[0];
        overlay.addView(scroll, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout head = rowOf(root);
        TextView back = tv("‹  Back", 15, Ui.TEXT, true);
        back.setPadding(dp(14), dp(11), dp(16), dp(11));
        back.setBackground(Ui.rounded(this, Ui.CARD2, 14));
        back.setClickable(true);
        back.setContentDescription("Back");
        Ui.addRipple(back, 14);
        back.setOnClickListener(v -> { haptic(v); hideGuide(); });
        head.addView(back);
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(14), 0, 0, 0);
        titles.addView(tv("Config Guide", 24, Ui.TEXT, true));
        titles.addView(tv("This phone's ID: " + deviceId(), 13, Ui.MUTED, false));
        head.addView(titles, new LinearLayout.LayoutParams(0, -2, 1f));

        deviceIdCard(root);
        sectionTitle(root, "WATCH — INSIDE THE APP, OFFLINE");
        LinearLayout vids = card(root);
        pillButton(vids, "▶  Config video — get your free config (1:29)", true,
                v -> playGuideVideo(R.raw.config_guide, "Get your free config"));
        pillButton(vids, "▶  App tour A–Z — open to close (1:59)", false,
                v -> playGuideVideo(R.raw.app_tour, "Aegis VPN tour A–Z"));
        TextView vnote = tv("Videos live inside the app — they play with no "
                + "internet and no other app.", 12.5f, Ui.FAINT, false);
        LinearLayout.LayoutParams vnp = new LinearLayout.LayoutParams(-1, -2);
        vnp.setMargins(dp(4), dp(10), dp(4), 0);
        vids.addView(vnote, vnp);

        sectionTitle(root, "STEP BY STEP — TAP ✓ WHEN DONE");
        LinearLayout prog = card(root);
        guideProgressText = tv("", 15, Ui.TEXT, true);
        prog.addView(guideProgressText);
        guideProgressBar = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        guideProgressBar.setMax(Logic.GUIDE_STEP_COUNT);
        LinearLayout.LayoutParams pbp = new LinearLayout.LayoutParams(-1, dp(10));
        pbp.setMargins(0, dp(10), 0, dp(2));
        prog.addView(guideProgressBar, pbp);
        pillButton(prog, "Reset checklist", false, v -> {
            prefs.edit().putInt("guide_done_mask", 0).apply();
            toast("Checklist reset");
            renderGuideSteps();
        });
        guideStepsBox = new LinearLayout(this);
        guideStepsBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(guideStepsBox);
        TextView foot = tv("The app cannot create a Proton account or config "
                + "for you — that is per person on Proton's site, free, no card. "
                + "Never share a .conf file: it holds a private key, like a password.",
                12.5f, Ui.FAINT, false);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(-1, -2);
        flp.setMargins(dp(4), dp(14), dp(4), 0);
        root.addView(foot, flp);

        guideOverlay = overlay;
        if (mainCol != null) mainCol.setVisibility(View.INVISIBLE);
        rootFrame.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        renderGuideSteps();
        if (Ui.animOn(this)) Ui.animateEnter(overlay, Logic.MOTION_PAGE_MS, 0, 1);
    }

    private void hideGuide() {
        if (guideOverlay == null) return;
        View overlay = guideOverlay;
        guideOverlay = null;
        guideStepsBox = null;
        Ui.animateExit(overlay, Logic.MOTION_EXIT_MS, () -> {
            rootFrame.removeView(overlay);
            if (mainCol != null && guideOverlay == null) mainCol.setVisibility(View.VISIBLE);
        });
    }

    private void renderGuideSteps() {
        if (guideStepsBox == null) return;
        int mask = guideMask();
        int done = Logic.guideDoneCount(mask);
        if (guideProgressText != null)
            guideProgressText.setText(done + " of " + Logic.GUIDE_STEP_COUNT
                    + " steps done" + (done == Logic.GUIDE_STEP_COUNT
                    ? " — all done, you are protected ✓" : ""));
        if (guideProgressBar != null) guideProgressBar.setProgress(done);
        String id = deviceId();
        String[][] steps = {
            {"Open Proton account",
             "Create a free account — Free plan, no card. Or sign in.",
             "Open account"},
            {"Open Downloads page",
             "Then tap WireGuard configuration.",
             "Open Downloads"},
            {"Choose Free config — not Standard",
             "Standard servers are paid and will not connect on Free.",
             "Why?"},
            {"Platform Android, name it " + id,
             "Copy this phone's ID and use it as the config name.",
             "Copy name + open Proton"},
            {"VPN Accelerator ON, Port forwarding OFF",
             "Accelerator helps speed. Port forwarding is paid, not needed.",
             "Show me"},
            {"Pick a free server",
             "Singapore is fastest from Bangladesh. Japan / USA also free; "
             + "USA gets new tech first but ping is higher. Pick lowest load.",
             "Which one?"},
            {"Create → Download the .conf",
             "Never share it with anyone — it contains your private key.",
             "Never share"},
            {"Disconnect other VPNs first",
             "Android allows one VPN at a time. Turn Urban / others off.",
             "VPN settings"},
            {"Import the .conf here",
             "Pick the file — the app auto-detects server and country. "
             + "You can pick many files together.",
             "Import now"},
            {"Connect + check IP",
             "Tap Connect, allow the VPN permission, then check the IP "
             + "shows your server's country.",
             "Connect + IP"},
            {"Kill Switch Test — must show BLOCKED",
             "Tools → Kill Switch Test proves your real IP never leaks.",
             "Run test"},
            {"Always-on + Block connections",
             "Android Settings → VPN → Aegis VPN → Always-on ON + Block "
             + "ON. To restore internet: Block OFF there, or Disconnect — "
             + "restore internet in this app.",
             "Open settings"},
            {"Delete the .conf, keep your own config",
             "After import, delete the file from Downloads. Each phone "
             + "needs its OWN free config — sharing one kicks the other "
             + "phone off and splits the speed.",
             "Got it"},
        };
        guideStepsBox.removeAllViews();
        for (int i = 0; i < steps.length; i++) {
            final int step = i;
            boolean isDone = Logic.guideDone(mask, step);
            LinearLayout c = card(guideStepsBox);
            LinearLayout row = rowOf(c);
            TextView tick = tv(isDone ? "✓" : String.valueOf(step + 1), 15,
                    isDone ? Ui.ON_ACCENT : Ui.TEXT, true);
            tick.setGravity(Gravity.CENTER);
            tick.setBackground(isDone
                    ? Ui.gradientPill(this, Ui.ACCENT, Ui.ACCENT2, 15)
                    : Ui.rounded(this, Ui.CARD2, 15));
            tick.setClickable(true);
            tick.setContentDescription("Step " + (step + 1)
                    + (isDone ? " done, tap to undo" : ", tap to mark done"));
            Ui.addRipple(tick, 15);
            tick.setOnClickListener(v -> {
                haptic(v);
                Ui.pressFeedback(v);
                setGuideDone(step, !Logic.guideDone(guideMask(), step));
            });
            row.addView(tick, new LinearLayout.LayoutParams(dp(46), dp(46)));
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setPadding(dp(13), 0, 0, 0);
            texts.addView(tv(steps[i][0], 16, Ui.TEXT, true));
            texts.addView(tv(steps[i][1], 13, Ui.MUTED, false));
            row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
            pillButton(c, steps[i][2], step == 8, v -> guideStepAction(step));
        }
    }

    private void guideInfo(int step, String title, String msg) {
        dialog().setTitle(title).setMessage(msg)
                .setPositiveButton("Got it ✓", (d, w) -> setGuideDone(step, true))
                .setNegativeButton("Close", null).show();
    }

    private void guideStepAction(int step) {
        switch (step) {
            case 0:
                openUrl("https://account.protonvpn.com");
                setGuideDone(step, true);
                break;
            case 1:
                openUrl("https://account.protonvpn.com/downloads");
                setGuideDone(step, true);
                break;
            case 2:
                guideInfo(step, "Free config, not Standard",
                        "On the WireGuard page choose the Free config type. "
                        + "Standard servers belong to paid plans — on a free "
                        + "account they will not connect and will ask to upgrade.\n\n"
                        + "Free config still gives unlimited data with no daily limit.");
                break;
            case 3: {
                ClipboardManager cm = (ClipboardManager)
                        getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(
                        ClipData.newPlainText("device id", deviceId()));
                copyDeviceId();
                openUrl("https://account.protonvpn.com/downloads");
                setGuideDone(step, true);
                break;
            }
            case 4:
                guideInfo(step, "Accelerator ON, Port forwarding OFF",
                        "VPN Accelerator: ON — it helps speed on far servers.\n\n"
                        + "Port forwarding: OFF — it is a paid feature and a "
                        + "normal VPN connection does not need it.\n\n"
                        + "NetShield / Moderate NAT: leave as they are.");
                break;
            case 5:
                guideInfo(step, "Which server?",
                        "Singapore — closest, lowest ping, fastest. Best daily choice.\n\n"
                        + "Japan — a bit more ping, still quick.\n\n"
                        + "USA — new tech/AI features arrive first, but ping is "
                        + "much higher so pages feel slower.\n\n"
                        + "Always pick the free server with the lowest load. "
                        + "You can download configs for several countries and "
                        + "switch inside this app any time.");
                break;
            case 6:
                guideInfo(step, "Never share your .conf",
                        "Tap Create, then Download. The .conf file contains "
                        + "your private key — like a password to your connection.\n\n"
                        + "Never send it to anyone, never upload it anywhere. "
                        + "If it leaks, delete that config on Proton's site "
                        + "and make a new one.");
                break;
            case 7:
                try { startActivity(new Intent(Settings.ACTION_VPN_SETTINGS)); }
                catch (Exception e) { toast("Could not open settings: " + e.getMessage()); }
                setGuideDone(step, true);
                break;
            case 8:
                hideGuide();
                selectTab(1);
                pickFiles();
                setGuideDone(step, true);
                break;
            case 9:
                hideGuide();
                selectTab(0);
                if (ctl.isTunnelUp()) checkIp();
                else onConnectTap();
                setGuideDone(step, true);
                break;
            case 10:
                hideGuide();
                selectTab(2);
                toast("Kill Switch Test is at the top — Step 1, 2, then BLOCKED");
                setGuideDone(step, true);
                break;
            case 11:
                try { startActivity(new Intent(Settings.ACTION_VPN_SETTINGS)); }
                catch (Exception e) { toast("Could not open settings: " + e.getMessage()); }
                setGuideDone(step, true);
                break;
            default:
                guideInfo(step, "Delete it, keep it yours",
                        "After import, delete the .conf from your Downloads "
                        + "folder so the private key is not sitting there.\n\n"
                        + "Each phone needs its OWN free Proton account and "
                        + "config. Sharing one config: the second phone kicks "
                        + "the first off, speed is split, and all traffic is "
                        + "in your account's name.");
                break;
        }
    }


    // ---------------- checks & tests ----------------
    private void checkIp() {
        // Always runs — connected, paused, blocked or off. The label
        // says whose IP it is; direct IP while off is never a "leak".
        Logic.UiState state = ctl.uiState();
        ipValue.setText("Checking…");
        ipSub.setText(Logic.ipStateLabel(state, true));
        BG.execute(() -> {
            NetCheck.IpInfo info = NetCheck.publicIp();
            ui.post(() -> {
                Logic.UiState now = ctl.uiState();
                if (info.error != null || info.ip.isEmpty()) {
                    ipValue.setText(now == Logic.UiState.BLOCKED
                            ? "Blocked — no IP visible" : "IP check failed");
                    ipSub.setText(Logic.ipStateLabel(now, false)
                            + (info.error == null ? "" : " (" + info.error + ")"));
                } else {
                    ipValue.setText(info.ip);
                    ipSub.setText(Logic.ipStateLabel(now, true) + "\n"
                            + (info.country.isEmpty() ? "Location unknown" : info.country)
                            + (info.city.isEmpty() ? "" : " (" + info.city + ")")
                            + (info.org.isEmpty() ? "" : "  •  " + info.org));
                    if (now == Logic.UiState.CONNECTED)
                        maybeAutoLabelCountry(info.country);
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
        BG.execute(() -> {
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
                    AppLog.log(this, "Kill switch test step 1: VPN IP confirmed ("
                            + info.country + ")");
                    maybeAutoLabelCountry(info.country);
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
        ctl.simulateDrop();
        BG.execute(() -> {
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
                            + "\nTurn ON Android Settings → VPN → Aegis VPN → "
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
        BG.execute(() -> {
            NetCheck.IpInfo info = NetCheck.publicIp();
            String dns = NetCheck.dnsResolver();
            ProfileStore.Profile p = store.byId(store.activeId());
            String confDns = p == null ? null
                    : Logic.configValue(settings.applyTo(p.conf), "DNS");
            ui.post(() -> {
                StringBuilder sb = new StringBuilder();
                Logic.UiState st = ctl.uiState();
                sb.append("VPN: ").append(st == Logic.UiState.CONNECTED ? "Connected ✓"
                        : st == Logic.UiState.BLOCKED ? "Blocked by kill switch"
                        : st == Logic.UiState.PAUSED ? "Paused" : "Off");
                if (info.error != null || info.ip.isEmpty())
                    sb.append("\nPublic IP: none visible. ")
                      .append(Logic.ipStateLabel(st, false))
                      .append(" (").append(info.error).append(")");
                else sb.append("\nPublic IP: ").append(info.ip).append(" — ")
                        .append(info.country.isEmpty() ? "location unknown" : info.country)
                        .append(info.city.isEmpty() ? "" : " (" + info.city + ")")
                        .append(info.org.isEmpty() ? "" : "\nNetwork: " + info.org)
                        .append("\n").append(Logic.ipStateLabel(st, true))
                        .append(st == Logic.UiState.CONNECTED
                                ? "" : "\nNot a leak: the VPN is not connected, "
                                  + "so your direct IP is expected here.");
                sb.append("\n").append(dns);
                if (confDns != null) sb.append("\nConfigured DNS: ").append(confDns);
                sb.append("\nIPv6 block: ").append(settings.blockIpv6() ? "ON" : "OFF");
                leakResult.setText(sb.toString());
                AppLog.log(this, "Leak check done ("
                        + (info.ip.isEmpty() ? "IP check failed" : info.country) + ")");
            });
        });
    }

    private void speedTest() {
        speedResult.setText("Testing ping, then downloading ~10 MB…");
        BG.execute(() -> {
            long ping = NetCheck.pingMs();
            double mbps = NetCheck.downloadMbps(10_000_000);
            ui.post(() -> {
                speedResult.setText(
                        "Ping (HTTPS): " + (ping < 0 ? "failed — no internet?" : ping + " ms")
                        + "\nDownload: " + (mbps < 0 ? "failed — no internet?"
                                : String.format(Locale.US, "%.1f Mbps", mbps))
                        + "\nMeasured " + (ctl.isTunnelUp() ? "through the VPN."
                                : "without VPN (direct connection)."));
                String rec = new SimpleDateFormat("dd MMM HH:mm", Locale.US).format(new Date())
                        + "  •  " + (ping < 0 ? "ping failed" : ping + " ms") + "  •  "
                        + (mbps < 0 ? "download failed" : String.format(Locale.US, "%.1f Mbps", mbps))
                        + (ctl.isTunnelUp() ? "  •  via VPN" : "  •  direct");
                String hist = prefs.getString("speed_history", "");
                prefs.edit().putString("speed_history",
                        (rec + "\n" + (hist == null ? "" : hist)).substring(0,
                        Math.min(4000, rec.length() + 1 + (hist == null ? 0 : hist.length())))).apply();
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


    // ---------------- v1.3 additions ----------------
    private void haptic(View v) {
        if (settings == null || !settings.haptics()) return;
        int strength = settings.hapticStrength(); // 0 light, 1 normal, 2 strong
        if (strength == 2) {
            android.os.Vibrator vib = (android.os.Vibrator)
                    getSystemService(VIBRATOR_SERVICE);
            if (vib != null && vib.hasVibrator()) {
                vib.vibrate(android.os.VibrationEffect.createOneShot(28,
                        android.os.VibrationEffect.DEFAULT_AMPLITUDE));
                return;
            }
        }
        v.performHapticFeedback(strength == 0
                ? android.view.HapticFeedbackConstants.CLOCK_TICK
                : android.view.HapticFeedbackConstants.KEYBOARD_TAP);
    }
    private void moveProfile(ProfileStore.Profile p, int dir) {
        List<ProfileStore.Profile> all = store.list();
        for (int i = 0; i < all.size(); i++) { all.get(i).order = i * 10;
            try { store.save(all.get(i)); } catch (Exception ignored) { } }
        int idx = -1;
        for (int i = 0; i < all.size(); i++) if (all.get(i).id.equals(p.id)) idx = i;
        int swap = idx + dir;
        if (idx < 0 || swap < 0 || swap >= all.size()) { toast("Already at the " + (dir < 0 ? "top" : "bottom")); refresh(); return; }
        ProfileStore.Profile a = all.get(idx), b = all.get(swap);
        int t = a.order; a.order = b.order; b.order = t;
        try { store.save(a); store.save(b); } catch (Exception e) { toast(e.getMessage()); }
        refresh();
    }
    private void pauseDialog() {
        dialog().setTitle("Pause VPN")
            .setMessage("While paused your real IP is visible and Kill Switch does NOT block traffic. VPN resumes automatically.")
            .setItems(new String[]{"Pause 5 minutes","Pause 15 minutes",
                    "Pause 30 minutes","Pause 60 minutes","Custom minutes…"}, (d, w) -> {
                if (w == 4) {
                    numberDialog("Pause for how many minutes? (1-1440)", 45, val -> {
                        int mins = Math.max(1, Math.min(1440, val));
                        ctl.pauseTimed(mins);
                        toast("VPN paused " + mins + " min — real IP visible while paused");
                        ui.postDelayed(this::refresh, 600);
                    });
                    return;
                }
                int mins = w == 0 ? 5 : w == 1 ? 15 : w == 2 ? 30 : 60;
                ctl.pauseTimed(mins);
                toast("VPN paused " + mins + " min — real IP visible while paused");
                ui.postDelayed(this::refresh, 600);
            }).setNegativeButton("Cancel", null).show();
    }
    private void customDnsDialog(TextView btn) {
        EditText in = styledInput("e.g. 1.1.1.1, 1.0.0.1 (empty = preset)", settings.customDns());
        LinearLayout box = dialogBox(); box.addView(in);
        dialog().setTitle("Custom DNS").setView(box)
            .setPositiveButton("Save", (d, w) -> {
                String v = in.getText().toString().trim();
                if (!v.isEmpty() && !Logic.validDnsList(v)) { toast("Invalid DNS — use IPv4 addresses separated by commas"); return; }
                settings.setCustomDns(v);
                btn.setText("Custom DNS: " + (v.isEmpty() ? "off" : v));
                toast("Custom DNS saved — applies on next connect");
            }).setNegativeButton("Cancel", null).show();
    }
    private String lockTimeoutLabel() {
        int m = settings.appLockTimeoutMin();
        return m == 0 ? "every open" : "after " + m + " min away";
    }
    private void lockTimeoutDialog(TextView btn) {
        String[] opts = {"Every open", "After 1 min away", "After 5 min away", "After 15 min away"};
        int[] vals = {0, 1, 5, 15};
        dialog().setTitle("App lock timeout").setItems(opts, (d, w) -> {
            settings.setAppLockTimeoutMin(vals[w]);
            btn.setText("App lock timeout: " + lockTimeoutLabel());
            toast("Saved" + (prefs.getBoolean("app_lock", false) ? "" : " — enable App lock above to use it"));
        }).show();
    }
    private void shareText(String title, String text) {
        Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text);
        try { startActivity(Intent.createChooser(i, title)); }
        catch (Exception e) { toast("Could not share: " + e.getMessage()); }
    }
    private void fullReport() {
        leakResult.setText("Building full privacy report…");
        BG.execute(() -> {
            NetCheck.IpInfo info = NetCheck.publicIp();
            String dns = NetCheck.dnsResolver();
            long ping = NetCheck.pingMs();
            String report = "Aegis VPN privacy report (v" + VERSION + ")\n"
                + "VPN: " + (ctl.isTunnelUp() ? "Connected" : ctl.isBlocked() ? "Blocked by Kill Switch" : "Off") + "\n"
                + "Kill Switch: " + (ctl.isKillSwitchOn() ? "ON" : "OFF")
                + "  •  Always-on: " + (ctl.isAlwaysOn() ? "ON" : "OFF")
                + "  •  Block without VPN: " + (ctl.isLockdown() ? "ON" : "OFF") + "\n"
                + "Public IP: " + (info.error != null || info.ip.isEmpty()
                        ? "none visible — " + Logic.ipStateLabel(ctl.uiState(), false)
                        : info.ip + " — " + info.country + " — "
                          + Logic.ipStateLabel(ctl.uiState(), true)) + "\n"
                + dns + "\nIPv6 block: " + (settings.blockIpv6() ? "ON" : "OFF")
                + "\nPing: " + (ping < 0 ? "failed" : ping + " ms")
                + "\nHandshake: " + (ctl.handshakeAgeSec() < 0 ? "none" : ctl.handshakeAgeSec() + "s ago")
                + "\nNo private keys in this report.";
            ui.post(() -> { leakResult.setText(report); shareText("Aegis VPN privacy report", report); });
        });
    }
    private void speedHistory() {
        String h = prefs.getString("speed_history", "");
        dialog().setTitle("Speed test history")
            .setMessage(h == null || h.isEmpty() ? "No speed tests yet — run one first." : h)
            .setPositiveButton("Close", null)
            .setNeutralButton("Clear", (d, w) -> { prefs.edit().remove("speed_history").apply(); toast("Cleared"); })
            .show();
    }
    private void mtuProbe() {
        // Honest replacement for the old bogus UDP "probe" (garbage packets
        // to 1.1.1.1:53 proved nothing about tunnel MTU).
        dialog().setTitle("MTU and speed")
            .setMessage("Auto MTU is now 1420 (WireGuard standard). The old "
                    + "forced 1280 added packet overhead and slowed downloads.\n\n"
                    + "If some sites stall or fail to load on your network, "
                    + "set MTU 1280 in Settings → Connection. Otherwise keep "
                    + "Auto MTU on.\n\n"
                    + "Biggest speed factor is server distance: from "
                    + "Bangladesh, Singapore is usually far faster than USA.")
            .setPositiveButton("Keep Auto MTU 1420", (d, w) -> {
                settings.setMtu(0); settings.setAutoMtu(true);
                toast("Auto MTU 1420 — applies on next connect");
            })
            .setNeutralButton("Use 1280 (stall fix)", (d, w) -> {
                settings.setMtu(1280);
                toast("MTU 1280 — applies on next connect");
            })
            .setNegativeButton("Close", null).show();
    }
    private String settingsBackupJson() {
        return "{\"app\":\"AegisVPN\",\"version\":\"" + VERSION + "\""
            + ",\"dns_index\":" + settings.dnsIndex()
            + ",\"custom_dns\":\"" + settings.customDns()
                    .replace("\\", "").replace("\"", "") + "\""
            + ",\"mtu\":" + settings.mtu() + ",\"keepalive\":" + settings.keepalive()
            + ",\"lan_bypass\":" + settings.lanBypass() + ",\"block_ipv6\":" + settings.blockIpv6()
            + ",\"auto_mtu\":" + settings.autoMtu() + ",\"auto_failover\":" + settings.autoFailover()
            + ",\"start_on_boot\":" + settings.startOnBoot() + ",\"auto_wifi\":" + settings.autoWifi()
            + ",\"auto_mobile\":" + settings.autoMobile() + ",\"haptics\":" + settings.haptics()
            + ",\"data_alert_mb\":" + settings.dataAlertMb()
            + ",\"theme\":" + prefs.getInt("theme", 0)
            + ",\"anim_style\":" + settings.animStyle()
            + ",\"anim_speed\":" + settings.animSpeed()
            + ",\"anim_stagger\":" + settings.animStagger()
            + ",\"ui_style\":" + settings.uiStyle()
            + ",\"accent_custom\":" + settings.accentCustom()
            + ",\"corner_radius\":" + settings.cornerRadius()
            + ",\"glass_opacity\":" + settings.glassOpacity()
            + ",\"font_scale\":" + settings.fontScale()
            + ",\"density\":" + settings.density()
            + ",\"drift_speed\":" + settings.driftSpeed()
            + ",\"press_effect\":" + settings.pressEffect()
            + ",\"haptic_strength\":" + settings.hapticStrength()
            + ",\"battery_saver\":" + settings.batterySaver()
            + ",\"data_limit_pause\":" + settings.dataLimitPause()
            + ",\"update_notifications\":" + UpdateChecker.notificationsOn(this)
            + ",\"custom_duration\":" + settings.customDuration()
            + ",\"custom_overshoot\":" + settings.customOvershoot()
            + ",\"custom_stagger_ms\":" + settings.customStaggerMs()
            + ",\"custom_direction\":" + settings.customDirection()
            + ",\"custom_bg\":" + settings.customBg()
            + ",\"custom_surface\":" + settings.customSurface()
            + ",\"custom_text\":" + settings.customText()
            + ",\"my_preset\":\"" + prefs.getString("my_preset", "")
                    .replace("\\", "").replace("\"", "\\\"") + "\""
            + ",\"killswitch\":" + ctl.isKillSwitchOn() + "}";
    }
    private void exportBackup() {
        shareText("Aegis VPN settings backup (no private keys)", settingsBackupJson());
        toast("Settings backup ready to share/save — contains no private keys or profiles");
    }
    private void importBackup(String json) {
        if (json != null && json.trim().startsWith("AEGIS-ENC-1")) {
            EditText in = styledInput("Backup password", "");
            in.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            LinearLayout box = dialogBox(); box.addView(in);
            dialog().setTitle("Encrypted backup").setView(box)
                    .setPositiveButton("Decrypt & import", (d, w) -> {
                        String pw = in.getText().toString();
                        BG.execute(() -> {
                            try {
                                String plain = Logic.decryptBackup(json, pw);
                                ui.post(() -> importBackup(plain));
                            } catch (Exception e) {
                                ui.post(() -> toast("Decrypt failed — wrong password?"));
                            }
                        });
                    }).setNegativeButton("Cancel", null).show();
            return;
        }
        try {
            org.json.JSONObject o = new org.json.JSONObject(json);
            String appTag = o.optString("app");
            if (!"AegisVPN".equals(appTag) && !"ShahriarVPN".equals(appTag)) { toast("Not an Aegis VPN backup"); return; }
            settings.setDnsIndex(Math.max(0, Math.min(
                    AppSettings.DNS_VALUES.length - 1, o.optInt("dns_index", 0))));
            String cd = o.optString("custom_dns", "");
            if (cd.isEmpty() || Logic.validDnsList(cd)) settings.setCustomDns(cd);
            settings.setMtu(Math.max(0, Math.min(1500, o.optInt("mtu", 0))));
            settings.setKeepalive(Math.max(0, Math.min(120, o.optInt("keepalive", 0))));
            settings.setLanBypass(o.optBoolean("lan_bypass")); settings.setBlockIpv6(o.optBoolean("block_ipv6", true));
            settings.setAutoMtu(o.optBoolean("auto_mtu", true)); settings.setAutoFailover(o.optBoolean("auto_failover", true));
            settings.setStartOnBoot(o.optBoolean("start_on_boot")); settings.setAutoWifi(o.optBoolean("auto_wifi"));
            settings.setAutoMobile(o.optBoolean("auto_mobile")); settings.setHaptics(o.optBoolean("haptics", true));
            settings.setDataAlertMb(o.optInt("data_alert_mb", 0));
            prefs.edit().putInt("theme",
                    Math.max(0, Math.min(2, o.optInt("theme", 0)))).apply();
            settings.setAnimStyle(o.optInt("anim_style", Logic.ANIM_SMOOTH));
            settings.setAnimSpeed(o.optInt("anim_speed", 1));
            settings.setAnimStagger(o.optBoolean("anim_stagger", true));
            settings.setUiStyle(o.optInt("ui_style", 0));
            settings.setAccentCustom(o.optInt("accent_custom", 0));
            settings.setCornerRadius(o.optInt("corner_radius", 1));
            settings.setGlassOpacity(o.optInt("glass_opacity", -1));
            settings.setFontScale(o.optInt("font_scale", 1));
            settings.setDensity(o.optInt("density", 0));
            settings.setDriftSpeed(o.optInt("drift_speed", 1));
            settings.setPressEffect(o.optInt("press_effect", 0));
            settings.setHapticStrength(o.optInt("haptic_strength", 1));
            settings.setCustomDuration(o.optInt("custom_duration", 100));
            settings.setCustomOvershoot(o.optInt("custom_overshoot", 100));
            settings.setCustomStaggerMs(o.optInt("custom_stagger_ms", 45));
            settings.setCustomDirection(o.optInt("custom_direction", 0));
            settings.setCustomBg(o.optInt("custom_bg", 0));
            settings.setCustomSurface(o.optInt("custom_surface", 0));
            settings.setCustomText(o.optInt("custom_text", 0));
            if (o.has("my_preset")) prefs.edit()
                    .putString("my_preset", o.optString("my_preset", "")).apply();
            settings.setBatterySaver(o.optBoolean("battery_saver", false));
            settings.setDataLimitPause(o.optBoolean("data_limit_pause", false));
            UpdateChecker.setNotificationsOn(this,
                    o.optBoolean("update_notifications", true));
            Ui.reloadMotion(this);
            WifiMonitorService.sync(this);
            AppLog.log(this, "Settings backup imported");
            toast("Settings imported — profiles untouched. Reconnect to apply.");
            recreateKeepingTab(); // imported styles/theme apply everywhere
        } catch (Exception e) { toast("Import failed: " + e.getMessage()); }
    }

    private interface ChoiceCb { void onChoice(int which); }
    private void choiceDialog(String title, String[] items, int current, ChoiceCb cb) {
        AlertDialog d = dialog().setTitle(title)
                .setSingleChoiceItems(items, current, (dd, which) -> {
                    dd.dismiss(); safeAppearance(() -> cb.onChoice(which));
                }).create();
        d.show();
        if (d.getWindow() != null)
            Ui.animateEnter(d.getWindow().getDecorView(), Logic.MOTION_PAGE_MS, 0, 1);
    }
    private String accentLabel() {
        int c = settings.accentCustom();
        if (c == 0) return "Style default";
        for (int i = 1; i < Logic.ACCENT_SWATCHES.length; i++)
            if (Logic.ACCENT_SWATCHES[i] == c) return Logic.ACCENT_NAMES[i];
        return String.format("#%06X", c & 0xFFFFFF);
    }

    /** UI design style picker: tap a style, preview repaints instantly in
     *  that palette/surface; Done applies it everywhere. */
    private void showUiStyles() {
        final int originalStyle = settings.uiStyle();
        ScrollView scroll = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(8), dp(18), dp(12));
        scroll.addView(box);
        // Live preview mini-screen painted from the chosen palette
        LinearLayout preview = new LinearLayout(this);
        preview.setOrientation(LinearLayout.VERTICAL);
        preview.setPadding(dp(16), dp(16), dp(16), dp(16));
        TextView pvTitle = tv("Aegis VPN", 18, Ui.TEXT, true);
        TextView pvSub = tv("Connected · Singapore · 42 ms", 13, Ui.MUTED, false);
        TextView pvBtn = tv("Pause VPN", 15, Ui.ON_ACCENT, true);
        pvBtn.setGravity(Gravity.CENTER);
        pvBtn.setPadding(dp(12), dp(12), dp(12), dp(12));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
        blp.setMargins(0, dp(12), 0, 0);
        TextView pvCard = tv("Kill Switch on · All-day mode", 13.5f, Ui.TEXT, false);
        pvCard.setPadding(dp(12), dp(12), dp(12), dp(12));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.setMargins(0, dp(10), 0, 0);
        preview.addView(pvTitle); preview.addView(pvSub);
        preview.addView(pvBtn, blp); preview.addView(pvCard, clp);
        box.addView(preview, new LinearLayout.LayoutParams(-1, -2));
        Runnable paintPreview = () -> {
            int st = settings.uiStyle();
            int[] pal = Logic.uiPalette(st, Ui.dark);
            float r = 18f * Logic.UI_RADIUS[st];
            android.graphics.drawable.GradientDrawable bg =
                    new android.graphics.drawable.GradientDrawable();
            bg.setColor(pal[0]); bg.setCornerRadius(r * getResources()
                    .getDisplayMetrics().density);
            bg.setStroke(Math.max(1, dp(1)), pal[4]);
            preview.setBackground(bg);
            pvTitle.setTextColor(pal[5]); pvSub.setTextColor(pal[6]);
            int accent = settings.accentCustom() != 0
                    ? settings.accentCustom() : pal[8];
            android.graphics.drawable.GradientDrawable btn =
                    new android.graphics.drawable.GradientDrawable();
            btn.setColor(accent);
            btn.setCornerRadius(14f * Logic.UI_RADIUS[st]
                    * getResources().getDisplayMetrics().density);
            pvBtn.setBackground(btn);
            pvBtn.setTextColor(Logic.onAccentFor(accent));
            android.graphics.drawable.GradientDrawable cardBg =
                    new android.graphics.drawable.GradientDrawable();
            cardBg.setColor(Ui.withAlpha(pal[2], Logic.UI_CARD_ALPHA[st]));
            cardBg.setCornerRadius(r * getResources().getDisplayMetrics().density);
            cardBg.setStroke(Math.max(1, dp(1)), pal[4]);
            pvCard.setBackground(cardBg);
            pvCard.setTextColor(pal[5]);
            if (Ui.animOn(this))
                Ui.animateEnter(preview, Logic.MOTION_ENTER_MS, 0, 1);
        };
        TextView[] rows = new TextView[Logic.UI_NAMES.length];
        for (int i = 0; i < Logic.UI_NAMES.length; i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            row.setClickable(true);
            row.setMinimumHeight(dp(56));
            Ui.addRipple(row, 14);
            // palette swatches: bg, card, accent, accent2
            int[] pal = Logic.uiPalette(idx, Ui.dark);
            for (int sw : new int[]{pal[0], pal[2], pal[8], pal[9]}) {
                View dot = new View(this);
                android.graphics.drawable.GradientDrawable g =
                        new android.graphics.drawable.GradientDrawable();
                g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
                g.setColor(sw);
                g.setStroke(Math.max(1, dp(1)), Ui.STROKE);
                dot.setBackground(g);
                LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(dp(22), dp(22));
                dl.setMargins(0, 0, dp(5), 0);
                row.addView(dot, dl);
            }
            TextView label = tv("", 15, Ui.TEXT, true);
            label.setPadding(dp(8), 0, 0, 0);
            row.addView(label, new LinearLayout.LayoutParams(0, -2, 1f));
            rows[i] = label;
            row.setOnClickListener(v -> {
                haptic(v);
                settings.setUiStyle(idx);
                for (int j = 0; j < rows.length; j++) {
                    boolean sel = j == idx;
                    rows[j].setText((sel ? "●  " : "○  ") + Logic.UI_NAMES[j]
                            + "\n     " + Logic.UI_DESCS[j]);
                    rows[j].setTextColor(sel ? Ui.ACCENT : Ui.TEXT);
                    ((View) rows[j].getParent()).setBackground(sel
                            ? Ui.outlined(this, Ui.CARD2, 14) : null);
                }
                paintPreview.run();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(0, dp(6), 0, 0);
            box.addView(row, lp);
        }
        int cur = settings.uiStyle();
        for (int j = 0; j < rows.length; j++) {
            boolean sel = j == cur;
            rows[j].setText((sel ? "●  " : "○  ") + Logic.UI_NAMES[j]
                    + "\n     " + Logic.UI_DESCS[j]);
            rows[j].setTextColor(sel ? Ui.ACCENT : Ui.TEXT);
            ((View) rows[j].getParent()).setBackground(sel
                    ? Ui.outlined(this, Ui.CARD2, 14) : null);
        }
        AlertDialog d = dialog().setTitle("UI design style").setView(scroll)
                .setPositiveButton("Apply everywhere", (dd, w) -> recreateKeepingTab())
                .setNegativeButton("Cancel", (dd, w) -> {
                    settings.setUiStyle(originalStyle); // Cancel really cancels
                }).create();
        d.setOnCancelListener(dd -> settings.setUiStyle(originalStyle));
        d.show();
        if (d.getWindow() != null)
            Ui.animateEnter(d.getWindow().getDecorView(), Logic.MOTION_PAGE_MS, 0, 1);
        paintPreview.run();
    }

    /** Accent colour: preset swatches + custom HSV sliders, live preview. */
    private void showAccentPicker() {
        final int originalAccent = settings.accentCustom();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(10), dp(18), dp(8));
        TextView previewBtn = tv("Connect — preview", 15, Ui.ON_ACCENT, true);
        previewBtn.setGravity(Gravity.CENTER);
        previewBtn.setPadding(dp(12), dp(13), dp(12), dp(13));
        box.addView(previewBtn, new LinearLayout.LayoutParams(-1, -2));
        Runnable paint = () -> {
            int accent = settings.accentCustom() != 0 ? settings.accentCustom()
                    : Logic.uiPalette(settings.uiStyle(), Ui.dark)[8];
            previewBtn.setBackground(Ui.rounded(this, accent, 14));
            previewBtn.setTextColor(Logic.onAccentFor(accent));
            previewBtn.setText("Connect — " + accentLabel());
            if (Ui.animOn(this))
                Ui.animateEnter(previewBtn, Logic.MOTION_MICRO_MS, 0, 1);
        };
        LinearLayout swRow = new LinearLayout(this);
        swRow.setOrientation(LinearLayout.HORIZONTAL);
        swRow.setGravity(Gravity.CENTER);
        for (int i = 0; i < Logic.ACCENT_SWATCHES.length; i++) {
            final int idx = i;
            View dot = new View(this);
            android.graphics.drawable.GradientDrawable g =
                    new android.graphics.drawable.GradientDrawable();
            g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            g.setColor(idx == 0 ? Logic.uiPalette(settings.uiStyle(), Ui.dark)[8]
                    : Logic.ACCENT_SWATCHES[idx]);
            g.setStroke(Math.max(1, dp(1)), Ui.STROKE);
            dot.setBackground(g);
            dot.setContentDescription(Logic.ACCENT_NAMES[idx]);
            dot.setClickable(true);
            dot.setOnClickListener(v -> {
                haptic(v);
                settings.setAccentCustom(Logic.ACCENT_SWATCHES[idx]);
                paint.run();
            });
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(dp(34), dp(34));
            dl.setMargins(dp(3), dp(12), dp(3), dp(4));
            swRow.addView(dot, dl);
        }
        box.addView(swRow);
        box.addView(tv("Custom colour — hue / saturation / brightness",
                13, Ui.MUTED, false));
        float[] hsv = {160f, 0.75f, 0.9f};
        String[] labels = {"Hue", "Saturation", "Brightness"};
        int[] maxes = {360, 100, 100};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView lab = tv(labels[i], 13, Ui.FAINT, true);
            box.addView(lab);
            SeekBar bar = new SeekBar(this);
            bar.setMax(maxes[i]);
            bar.setProgress(idx == 0 ? 160 : idx == 1 ? 75 : 90);
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar sb, int p, boolean user) {
                    if (!user) return;
                    hsv[idx] = idx == 0 ? p : p / 100f;
                    settings.setAccentCustom(Logic.hsvToArgb(hsv[0], hsv[1], hsv[2]));
                    paint.run();
                }
                @Override public void onStartTrackingTouch(SeekBar sb) { }
                @Override public void onStopTrackingTouch(SeekBar sb) { }
            });
            box.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        }
        AlertDialog d = dialog().setTitle("Accent colour").setView(box)
                .setPositiveButton("Apply everywhere", (dd, w) -> recreateKeepingTab())
                .setNegativeButton("Cancel", (dd, w) ->
                        settings.setAccentCustom(originalAccent)).create();
        d.setOnCancelListener(dd -> settings.setAccentCustom(originalAccent));
        d.show();
        if (d.getWindow() != null)
            Ui.animateEnter(d.getWindow().getDecorView(), Logic.MOTION_PAGE_MS, 0, 1);
        paint.run();
    }

    private void showGlassOpacity() {
        final int originalGlass = settings.glassOpacity();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(10), dp(18), dp(8));
        TextView sample = tv("Glass card sample — text stays readable",
                14.5f, Ui.TEXT, true);
        sample.setPadding(dp(14), dp(16), dp(14), dp(16));
        box.addView(sample, new LinearLayout.LayoutParams(-1, -2));
        TextView lab = tv("", 13, Ui.MUTED, false);
        box.addView(lab);
        SeekBar bar = new SeekBar(this);
        bar.setMax(195);
        int cur = settings.glassOpacity() < 0
                ? Logic.UI_CARD_ALPHA[settings.uiStyle()] : settings.glassOpacity();
        bar.setProgress(cur - 60);
        Runnable paint = () -> {
            int alpha = settings.glassOpacity() < 0
                    ? Logic.UI_CARD_ALPHA[settings.uiStyle()]
                    : settings.glassOpacity();
            android.graphics.drawable.GradientDrawable g =
                    new android.graphics.drawable.GradientDrawable();
            g.setColor(Ui.withAlpha(Ui.CARD, alpha));
            g.setCornerRadius(16f * Ui.radiusFactor
                    * getResources().getDisplayMetrics().density);
            g.setStroke(Math.max(1, dp(1)), Ui.STROKE);
            sample.setBackground(g);
            lab.setText("Opacity " + Math.round(alpha * 100f / 255f) + "%");
        };
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean user) {
                if (!user) return;
                settings.setGlassOpacity(60 + p);
                paint.run();
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { }
            @Override public void onStopTrackingTouch(SeekBar sb) { }
        });
        box.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        AlertDialog d = dialog().setTitle("Glass opacity").setView(box)
                .setPositiveButton("Apply everywhere", (dd, w) -> recreateKeepingTab())
                .setNeutralButton("Style default", (dd, w) -> {
                    settings.setGlassOpacity(-1); recreateKeepingTab();
                })
                .setNegativeButton("Cancel", (dd, w) ->
                        settings.setGlassOpacity(originalGlass)).create();
        d.setOnCancelListener(dd -> settings.setGlassOpacity(originalGlass));
        d.show();
        paint.run();
    }

    private void importZip(Uri uri) {
        toast("Reading ZIP…");
        BG.execute(() -> {
            List<String[]> items = new ArrayList<>();
            try (InputStream in = getContentResolver().openInputStream(uri);
                 java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(in)) {
                java.util.zip.ZipEntry e;
                int count = 0;
                while ((e = zip.getNextEntry()) != null && count < 50) {
                    if (!Logic.zipEntryIsConf(e.getName())) continue;
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n, total = 0;
                    while ((n = zip.read(buf)) > 0) {
                        total += n;
                        if (total > 262144) throw new Exception("config too large");
                        bos.write(buf, 0, n);
                    }
                    String name = e.getName();
                    name = name.substring(name.lastIndexOf('/') + 1);
                    items.add(new String[]{name,
                            bos.toString(StandardCharsets.UTF_8.name()), null});
                    count++;
                }
            } catch (Exception ex) {
                ui.post(() -> toast("ZIP import failed: " + ex.getMessage()));
                return;
            }
            if (items.isEmpty()) {
                ui.post(() -> toast("No .conf files found in that ZIP"));
                return;
            }
            ui.post(() -> multiImportPreview(items));
        });
    }

    private void tagDialog(ProfileStore.Profile p) {
        EditText in = styledInput("Tag / group, e.g. Work, Fast, Family", p.tag);
        LinearLayout box = dialogBox(); box.addView(in);
        dialog().setTitle("Tag for " + p.name).setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    p.tag = in.getText().toString().trim();
                    try { store.save(p); } catch (Exception e) { toast(e.getMessage()); }
                    toast(p.tag.isEmpty() ? "Tag cleared" : "Tagged #" + p.tag
                            + " — search the tag to filter");
                    refresh();
                }).setNegativeButton("Cancel", null).show();
    }

    private void pingHistoryDialog(ProfileStore.Profile p) {
        long[] hist = Logic.parsePingHistory(prefs.getString("pinghist_" + p.id, ""));
        LinearLayout box = dialogBox();
        if (hist.length == 0) {
            box.addView(tv("No ping history yet — tap Ping all or ping this "
                    + "server and the graph will build up here.", 14, Ui.MUTED, false));
        } else {
            Ui.GraphView g = new Ui.GraphView(this);
            String[] labels = new String[hist.length];
            long min = Long.MAX_VALUE, max = 0, sum = 0;
            for (int i = 0; i < hist.length; i++) {
                labels[i] = i % 5 == 0 ? String.valueOf(hist[i]) : "";
                min = Math.min(min, hist[i]); max = Math.max(max, hist[i]);
                sum += hist[i];
            }
            g.setData(hist, labels);
            box.addView(g, new LinearLayout.LayoutParams(-1, dp(170)));
            box.addView(tv("Last " + hist.length + " pings · best " + min
                    + " ms · average " + (sum / hist.length) + " ms · worst "
                    + max + " ms", 13.5f, Ui.MUTED, false));
        }
        AlertDialog d = dialog().setTitle("Ping history — " + p.name).setView(box)
                .setPositiveButton("Ping now", (dd, w) -> {
                    toast("Pinging " + p.name + "…");
                    BG.execute(() -> {
                        long ms = pingProfile(p);
                        savePing(p, ms);
                        ui.post(() -> {
                            toast(ms < 0 ? "No reply" : p.name + ": " + ms + " ms");
                            pingHistoryDialog(p);
                        });
                    });
                })
                .setNegativeButton("Close", null).create();
        d.show();
        if (d.getWindow() != null)
            Ui.animateEnter(d.getWindow().getDecorView(), Logic.MOTION_PAGE_MS, 0, 1);
    }

    private void protocolInfo() {
        dialog().setTitle("Protocol & security")
            .setMessage("Protocol: WireGuard — modern, audited, fast.\n"
                + "Encryption: ChaCha20-Poly1305, Curve25519 key exchange, "
                + "BLAKE2s hashing. Forward secrecy: session keys rotate.\n\n"
                + "Kill switch: fail-closed. If the tunnel drops, traffic is "
                + "blocked (blackhole) so your real IP never shows. Prove it "
                + "in Tools → Kill Switch Test.\n\n"
                + "DNS: resolved through the tunnel only. IPv6 can be blocked "
                + "to stop leaks. LAN bypass is optional and off by default.\n\n"
                + "Obfuscation / stealth — honest limit: hiding that you use "
                + "a VPN from a censor needs server-side support (Proton "
                + "Stealth, Mullvad bridges). A client alone cannot fake it, "
                + "so Aegis does not pretend to. Your traffic content is "
                + "always encrypted; the network can see a WireGuard "
                + "connection exists.\n\n"
                + "No ads, no tracking, no account. Profiles and keys stay "
                + "in app-private storage on this phone.")
            .setPositiveButton("OK", null).show();
    }

    private void exportEncryptedBackup() {
        EditText in = styledInput("Backup password (remember it!)", "");
        in.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout box = dialogBox(); box.addView(in);
        box.addView(tv("Settings only — no private keys or profiles. "
                + "AES-256-GCM, password never stored.", 13, Ui.MUTED, false));
        dialog().setTitle("Encrypted backup").setView(box)
                .setPositiveButton("Encrypt & share", (d, w) -> {
                    String pw = in.getText().toString();
                    if (pw.length() < 6) {
                        toast("Use at least 6 characters");
                        return;
                    }
                    BG.execute(() -> {
                        try {
                            String enc = Logic.encryptBackup(
                                    settingsBackupJson(), pw);
                            ui.post(() -> shareText(
                                    "Aegis VPN encrypted settings backup", enc));
                        } catch (Exception e) {
                            ui.post(() -> toast("Encrypt failed: " + e.getMessage()));
                        }
                    });
                }).setNegativeButton("Cancel", null).show();
    }

    // ---- Update system v1.9.2: big box on launch, in-app download ----
    private boolean updateBoxShowing = false;

    /** Manual check (Settings): always answers, even if version skipped. */
    private void checkUpdate() {
        toast("Checking GitHub for updates…");
        BG.execute(() -> {
            UpdateChecker.Release rel = UpdateChecker.fetch(this);
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (rel == null) {
                    dialog().setTitle("Updates")
                            .setMessage("Update check failed — check internet/VPN "
                                    + "and retry.")
                            .setPositiveButton("OK", null).show();
                    return;
                }
                int decision = Logic.updateDecision(VERSION, rel.tag,
                        UpdateChecker.skippedTag(this), "", 0,
                        System.currentTimeMillis(), true, false);
                if (decision == Logic.UPDATE_SHOW_BOX) showUpdateBox(rel);
                else dialog().setTitle("Updates")
                        .setMessage("You are on the latest version (v" + VERSION + ").")
                        .setPositiveButton("OK", null).show();
            });
        });
    }

    /** Launch/notification check: throttled, silent on failure, big box
     *  when a newer (not skipped) version exists. */
    private void maybeAutoUpdateCheck(boolean fromNotification) {
        if (lockPending || updateBoxShowing) return;
        if (!fromNotification && !Logic.updateCheckDue(
                UpdateChecker.lastCheckMs(this), System.currentTimeMillis()))
            return;
        BG.execute(() -> {
            UpdateChecker.Release rel = UpdateChecker.fetch(this);
            if (rel == null) return;
            int decision = Logic.updateDecision(VERSION, rel.tag,
                    UpdateChecker.skippedTag(this), "", 0,
                    System.currentTimeMillis(), fromNotification, false);
            if (decision == Logic.UPDATE_SHOW_BOX)
                ui.post(() -> {
                    if (!isFinishing() && !isDestroyed() && !lockPending)
                        showUpdateBox(rel);
                });
        });
    }

    /** The BIG update box: version, size, changelog, Update now / Later /
     *  Skip this version. */
    private void showUpdateBox(UpdateChecker.Release rel) {
        if (updateBoxShowing) return;
        updateBoxShowing = true;
        ScrollView scroll = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(26), dp(24), dp(20));
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        // logo in a soft ring disc
        FrameLayout disc = new FrameLayout(this);
        disc.setBackground(Ui.outlined(this, Ui.CARD2, 40));
        Ui.LogoView logo = new Ui.LogoView(this);
        FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(dp(58), dp(58));
        llp.gravity = Gravity.CENTER;
        disc.addView(logo, llp);
        box.addView(disc, new LinearLayout.LayoutParams(dp(88), dp(88)));
        TextView title = tv("Update available", 25, Ui.TEXT, true);
        title.setGravity(Gravity.CENTER);
        title.setLetterSpacing(0.01f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.setMargins(0, dp(18), 0, 0);
        box.addView(title, tlp);
        TextView pill = tv("Aegis VPN " + rel.tag + "  ·  you have v" + VERSION
                + (rel.apkSize > 0 ? "\n" + Logic.formatUpdateBytes(rel.apkSize) + " download" : ""),
                13, Ui.ACCENT, true);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(14), dp(7), dp(14), dp(7));
        pill.setBackground(Ui.rounded(this, Ui.CARD2, 20));
        LinearLayout.LayoutParams plp2 = new LinearLayout.LayoutParams(-2, -2);
        plp2.gravity = Gravity.CENTER_HORIZONTAL;
        plp2.setMargins(0, dp(12), 0, 0);
        box.addView(pill, plp2);
        String notes = rel.body == null ? "" : rel.body.trim();
        if (notes.length() > 1600) notes = notes.substring(0, 1600) + "…";
        LinearLayout notesCard = new LinearLayout(this);
        notesCard.setOrientation(LinearLayout.VERTICAL);
        notesCard.setBackground(Ui.outlined(this, Ui.CARD, 16));
        notesCard.setPadding(dp(16), dp(14), dp(16), dp(14));
        TextView notesHead = tv("WHAT'S NEW", 11, Ui.FAINT, true);
        notesHead.setLetterSpacing(0.14f);
        notesCard.addView(notesHead);
        TextView body = tv(notes.isEmpty()
                ? "A new version was published. Your profiles and settings stay."
                : notes, 14, Ui.MUTED, false);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
        blp.setMargins(0, dp(8), 0, 0);
        notesCard.addView(body, blp);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-1, -2);
        nlp.setMargins(0, dp(18), 0, dp(4));
        box.addView(notesCard, nlp);
        scroll.addView(box);
        AlertDialog d = dialog().setView(scroll).create();
        d.setOnDismissListener(dd -> updateBoxShowing = false);
        // actions inside the box: primary full-width, Later/Skip quiet row
        pillButton(box, rel.hasApk() ? "Update now" : "Open release", true, v -> {
            d.dismiss();
            if (rel.hasApk()) startUpdateDownload(rel);
            else {
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(rel.pageUrl))); }
                catch (Exception e) { toast(e.getMessage()); }
            }
        });
        TextView backup = tv("Back up settings first (optional)", 14.5f, Ui.ACCENT, true);
        backup.setGravity(Gravity.CENTER);
        backup.setPadding(dp(18), dp(13), dp(18), dp(4));
        backup.setClickable(true);
        backup.setOnClickListener(v -> { haptic(v); exportBackup(); });
        box.addView(backup);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        TextView later = tv("Later", 14.5f, Ui.MUTED, true);
        later.setGravity(Gravity.CENTER);
        later.setPadding(dp(18), dp(13), dp(18), dp(13));
        later.setClickable(true);
        later.setOnClickListener(v -> { haptic(v); d.dismiss(); });
        TextView skip = tv("Skip this version", 14.5f, Ui.MUTED, true);
        skip.setGravity(Gravity.CENTER);
        skip.setPadding(dp(18), dp(13), dp(18), dp(13));
        skip.setClickable(true);
        skip.setOnClickListener(v -> {
            haptic(v);
            UpdateChecker.skip(this, rel.tag);
            toast("Skipped " + rel.tag + " — manual check still shows it");
            d.dismiss();
        });
        row.addView(later);
        row.addView(skip);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.setMargins(0, dp(6), 0, 0);
        box.addView(row, rlp);
        d.show();
        if (d.getWindow() != null) {
            d.getWindow().setLayout(
                    (int) (getResources().getDisplayMetrics().widthPixels * 0.92),
                    android.view.WindowManager.LayoutParams.WRAP_CONTENT);
            Ui.animateEnter(d.getWindow().getDecorView(), Logic.MOTION_PAGE_MS, 0, 1);
        }
        Ui.animateEnter(logo, Logic.MOTION_ENTER_MS, 0, 1);
    }

    /** Shown once after an update installs and the app reopens. */
    private void showWhatsNew() {
        if (isFinishing() || isDestroyed() || lockPending) return;
        String notes = Logic.CHANGELOG;
        int cut = notes.indexOf("\n\n");
        if (cut > 0) notes = notes.substring(0, cut);
        dialog().setTitle("Updated to Aegis VPN v" + VERSION)
                .setMessage(notes + "\n\nYour profiles, settings, Device ID "
                        + "and guide progress were kept — nothing to set up again.")
                .setPositiveButton("Got it", null).show();
    }

    private void startUpdateDownload(UpdateChecker.Release rel) {
        if (!UpdateChecker.canInstall(this)) {
            dialog().setTitle("Allow installing updates")
                    .setMessage("Android needs your permission for Aegis VPN to "
                            + "install its own update. Tap Allow, turn on "
                            + "\"Allow from this source\", come back and tap "
                            + "Update now again — the download is kept.")
                    .setPositiveButton("Allow", (d, w) -> {
                        try { startActivity(
                                UpdateChecker.installPermissionIntent(this)); }
                        catch (Exception e) { toast(e.getMessage()); }
                    })
                    .setNegativeButton("Later", null).show();
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(14), dp(22), dp(8));
        TextView label = tv("Downloading Aegis VPN " + rel.tag + "…", 15, Ui.TEXT, true);
        box.addView(label);
        ProgressBar bar = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-1, -2);
        plp.setMargins(0, dp(14), 0, dp(6));
        box.addView(bar, plp);
        TextView pct = tv("0%", 13, Ui.MUTED, false);
        box.addView(pct);
        AlertDialog d = dialog().setTitle("Updating").setView(box)
                .setNegativeButton("Cancel", (dd, w) -> UpdateChecker.cancelDownload())
                .setCancelable(false).create();
        d.show();
        BG.execute(() -> {
            java.io.File apk = UpdateChecker.download(this, rel, (done, total) ->
                    ui.post(() -> {
                        int pc = total > 0 ? (int) (done * 100 / total) : 0;
                        bar.setProgress(pc);
                        pct.setText(pc + "%  •  " + Logic.formatUpdateBytes(done)
                                + " / " + Logic.formatUpdateBytes(total));
                    }));
            ui.post(() -> {
                if (d.isShowing()) d.dismiss();
                if (isFinishing() || isDestroyed()) return;
                if (apk == null) {
                    dialog().setTitle("Download failed")
                            .setMessage("The update could not be downloaded or "
                                    + "did not verify. Check internet/VPN and retry.")
                            .setPositiveButton("Retry", (dd, w) -> startUpdateDownload(rel))
                            .setNegativeButton("Later", null).show();
                    return;
                }
                toast("Downloaded — opening installer");
                UpdateChecker.savePendingState(this, VERSION, rel.version(), tab);
                try { startActivity(UpdateChecker.installIntent(this, apk)); }
                catch (Exception e) { toast("Installer failed: " + e.getMessage()); }
            });
        });
    }

    private void showOnboarding() { onboardingPage(0); }

    private void onboardingPage(int page) {
        if (isFinishing() || isDestroyed() || lockPending) return;
        String[] titles = {"Welcome to Aegis VPN",
                "Your server, your choice", "Prove your IP never leaks"};
        String[] bodies = {
            "This phone's ID: " + deviceId() + "\n\n"
                + "Real WireGuard, no ads, no tracking, no account. "
                + "Profiles and private keys stay only on this phone.",
            "Add a free Proton config with the guided setup (video + "
                + "13 steps in the menu). Each phone needs its OWN config — "
                + "never share a .conf file.\n\n"
                + "Pick Singapore, Japan, USA yourself — nothing random. "
                + "Fastest-server auto-select and failover keep you connected.",
            "Kill Switch ON: if the VPN drops, all internet stops so your "
                + "real IP never shows. Prove it yourself in Tools → "
                + "Kill Switch Test — it must show BLOCKED.\n\n"
                + "For maximum protection also turn ON Android Settings → "
                + "VPN → Aegis VPN → Always-on + Block connections."};
        AlertDialog.Builder b = dialog()
                .setTitle(titles[page] + "  (" + (page + 1) + "/3)")
                .setMessage(bodies[page]);
        if (page < 2) {
            b.setPositiveButton("Next →", (d, w) -> onboardingPage(page + 1));
            b.setNegativeButton("Skip", (d, w) ->
                    prefs.edit().putBoolean("onboarded", true).apply());
        } else {
            b.setPositiveButton("Get started", (d, w) -> {
                prefs.edit().putBoolean("onboarded", true).apply();
                if (store.list().isEmpty()) protonGuide();
            });
            b.setNeutralButton("Watch guide video", (d, w) -> {
                prefs.edit().putBoolean("onboarded", true).apply();
                playGuideVideo(R.raw.config_guide, "Get your free config");
            });
        }
        b.show();
    }
    private void showHelp() {
        dialog().setTitle("Help & FAQ")
            .setMessage("VPN will not connect?\n• Disconnect any other VPN (Android allows one at a time).\n• Allow the Android VPN permission.\n• Try Fastest server, or another country.\n\n"
                + "No internet / blocked?\nThat is Kill Switch protecting you so your real IP never leaks. On Home tap Reconnect, or tap the big Disconnect — restore internet button (also in the notification, widget and Quick Settings tile). Emergency: Settings → VPN → Aegis VPN → Block connections without VPN OFF.\n\n"
                + "Net breaks in other apps?\nEnable battery exemption + autostart guide in Settings → Background reliability.\n\n"
                + "Is data unlimited?\nWith Proton free profiles, yes — no daily cap, one connection at a time. Speed depends on the free server load and your line.\n\n"
                + "Make it yours?\nSettings → Appearance & Motion: 12 UI design styles, 12 animation styles (each moves differently), accent colour, corner radius, glass opacity, font size and density — all with live preview.\n\n"
                + "What is NOT included?\nSecure Core, streaming servers, port forwarding and dedicated IP need paid servers — this app never fakes them.")
            .setPositiveButton("Close", null)
            .setNeutralButton("Proton guide", (d, w) -> protonGuide()).show();
    }
    private void showAbout() {
        dialog().setTitle("About Aegis VPN")
            .setMessage("Version " + VERSION + "\nThis phone's ID: " + deviceId()
                + "\nEngineered by Shahriar Hasan\n\n"
                + "Real WireGuard tunnel, fail-closed Kill Switch with built-in proof test, fastest-server auto-select, failover, split tunneling, leak/speed tests.\n\n"
                + "No ads. No tracking. No account. Profiles and private keys never leave this phone.")
            .setPositiveButton("Close", null)
            .setNeutralButton("What's new", (d, w) -> showChangelog()).show();
    }

    private void showChangelog() {
        dialog().setTitle("What's new").setMessage(Logic.CHANGELOG)
                .setPositiveButton("Close", null)
                .setNeutralButton("Check updates", (d, w) -> checkUpdate()).show();
    }

    private void connectionDetails() {
        ProfileStore.Profile active = store.byId(store.activeId());
        long age = ctl.handshakeAgeSec();
        Statistics st = ctl.statistics();
        String data = st == null ? "—"
                : "↓ " + Logic.formatBytes(st.totalRx())
                + "   ↑ " + Logic.formatBytes(st.totalTx());
        String ep = active == null ? null : Logic.configValue(active.conf, "Endpoint");
        dialog().setTitle("Connection details")
            .setMessage("Status: " + (ctl.isTunnelUp() ? "Connected"
                    : ctl.isBlocked() ? "Blocked (Kill Switch)" : "Disconnected")
                + "\nProtocol: WireGuard (UDP)"
                + "\nServer: " + (active == null ? "none selected"
                    : active.name + (active.country.isEmpty() ? "" : " — " + active.country))
                + "\nEndpoint: " + Logic.maskEndpoint(ep)
                + "\nHandshake: " + (age < 0 ? "none yet" : age + "s ago")
                + "\nSession data: " + data
                + "\nDNS: " + AppSettings.DNS_NAMES[settings.dnsIndex()]
                + "\nKill Switch: " + (ctl.isKillSwitchOn() ? "ON (fail-closed)" : "OFF")
                + "\nAlways-on: " + (ctl.isAlwaysOn() ? "yes" : "no")
                + "   Block without VPN: " + (ctl.isLockdown() ? "yes" : "no")
                + "\nNetwork: " + ctl.networkType()
                + "\nDevice ID: " + deviceId())
            .setPositiveButton("Close", null)
            .setNeutralButton("Check IP", (d, w) -> { selectTab(0); checkIp(); })
            .show();
    }

    private void manageTrusted() {
        List<String> trusted = new ArrayList<>(settings.trustedSsids());
        java.util.Collections.sort(trusted);
        if (trusted.isEmpty()) {
            dialog().setTitle("Trusted networks")
                .setMessage("No trusted networks yet. On your home Wi-Fi, "
                        + "tap \u201cTrust current Wi-Fi\u201d — the VPN will "
                        + "pause there and auto-connect on untrusted Wi-Fi.")
                .setPositiveButton("Got it", null).show();
            return;
        }
        dialog().setTitle("Trusted networks — tap to remove")
            .setItems(trusted.toArray(new String[0]), (d, which) -> {
                Set<String> s = settings.trustedSsids();
                s.remove(trusted.get(which));
                settings.setTrustedSsids(s);
                toast("Removed trusted: " + trusted.get(which));
                refreshWifiStatus();
                manageTrusted();
            })
            .setNegativeButton("Close", null).show();
    }

    private void diagnostics() {
        ProfileStore.Profile active = store.byId(store.activeId());
        String report = "Aegis VPN diagnostics\n"
                + "Version: " + VERSION + "\n"
                + "Device ID: " + deviceId() + "\n"
                + "Android: " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")\n"
                + "Servers saved: " + store.list().size() + "\n"
                + "Active server: " + (active == null ? "none"
                    : active.name + " (" + active.country + ") endpoint "
                    + Logic.maskEndpoint(Logic.configValue(active.conf, "Endpoint"))) + "\n"
                + "Tunnel up: " + ctl.isTunnelUp() + "  Blocked: " + ctl.isBlocked() + "\n"
                + "Kill Switch: " + ctl.isKillSwitchOn()
                + "  Always-on: " + ctl.isAlwaysOn() + "  Lockdown: " + ctl.isLockdown() + "\n"
                + "Handshake age: " + ctl.handshakeAgeSec() + "s\n"
                + "Network: " + ctl.networkType() + "\n"
                + "DNS: " + AppSettings.DNS_NAMES[settings.dnsIndex()]
                + "  MTU: " + (settings.mtu() > 0 ? settings.mtu() : "auto 1420") + "\n"
                + "Battery exempt: " + isBatteryExempt() + "\n"
                + "Last error: " + (ctl.lastError() == null ? "none" : ctl.lastError()) + "\n"
                + "No private keys, IPs, SSIDs or traffic in this report.";
        dialog().setTitle("Diagnostics report").setMessage(report)
                .setPositiveButton("Share", (d, w) ->
                        shareText("Aegis VPN diagnostics", report))
                .setNegativeButton("Close", null).show();
    }

    private void scanQrCamera() {
        try {
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME,
                    "shahriar-vpn-qr-" + System.currentTimeMillis() + ".jpg");
            cv.put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            qrCamUri = getContentResolver().insert(
                    android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            Intent i = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
            if (qrCamUri != null)
                i.putExtra(android.provider.MediaStore.EXTRA_OUTPUT, qrCamUri);
            startActivityForResult(i, REQ_QR_CAM);
        } catch (Exception e) {
            toast("Camera not available: " + e.getMessage()
                    + " — use QR image import instead");
        }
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
