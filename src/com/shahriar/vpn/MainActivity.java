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
import android.widget.CheckBox;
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

import java.io.ByteArrayInputStream;
import java.io.InputStream;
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
    public static final String VERSION = "1.9.8";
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
    private boolean lockPromptInFlight = false;
    private int pendingTab = -1, pendingScroll = 0;
    private boolean suppressSplash = false;
    private Uri qrCamUri;
    private java.io.File qrCamFile;
    private boolean pendingConnect = false;
    // App-lock opaque overlay: content is never visible before credential.
    private View lockOverlay;
    private long pausedAtMs = 0;
    private boolean suppressLockOnce = false;
    private String pendingIntentTab = null;
    private boolean pendingShowUpdate = false;
    private boolean pendingKillTest = false;
    // Launch prompts (onboarding / What's New / update box) deferred
    // behind the app lock, run once after unlock.
    private boolean deferredLaunchPrompts = false;
    private boolean pendingWhatsNew = false;
    private boolean whatsNewQueuedOrShowing = false;
    // Downloaded update waiting on install permission / unlock.
    private java.io.File pendingInstallFile = null;
    private UpdateChecker.Release pendingInstallRelease = null;
    private boolean awaitingInstallPerm = false;
    private int downloadGeneration = 0;
    private AlertDialog updateDialog = null;
    private AlertDialog whatsNewDialog = null;
    private AlertDialog onboardingDialog = null;
    // VPN consent purpose: result must do ONLY what the user asked for.
    private static final int VPN_NONE = 0, VPN_CONNECT = 1, VPN_KILL = 2, VPN_TEST = 3;
    private int vpnPurpose = VPN_NONE;
    private String pendingProfileId = null;
    // Home/settings dynamic refs refreshed in place
    private TextView homeKillChip, sessionSectionTitle, pauseBtn, dnsBtn, customDnsBtn, dnsEffective;
    private ScrollView pageScrollView;
    private final int[] tabScroll = new int[4];
    private final List<String> visibleProfileIds = new ArrayList<>();
    private final Map<String, List<TextView>> pingViewLists = new HashMap<>();
    // Async guards + stored results (survive tab rebuilds)
    private boolean fastestInFlight = false, pingInFlight = false;
    private boolean ipInFlight = false, ksInFlight = false, leakInFlight = false,
            speedInFlight = false, reportInFlight = false;
    private int ipGen = 0, ksGen = 0, leakGen = 0, speedGen = 0;
    private String storedIpValue = null, storedIpSub = null;
    private String storedKs = "", storedLeak = "", storedSpeed = "";
    private int storedKsColor = 0;
    private int zipTruncated = 0;
    private int importDropped = 0;
    private boolean previewCollapsedAnim = false;
    private boolean previewCollapsedAppear = false;
    // App-lock gate: EVERY dialog is tracked so locking dismisses any
    // open one (QR/private-key, import, delete, backup...), and async
    // completions queue behind the lock instead of showing over it.
    private final java.util.Set<AlertDialog> openDialogs =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    private final List<Runnable> deferredUnlockActions = new ArrayList<>();
    private boolean dialogClosedByLock = false;
    private boolean buildingShell = false;
    private static final int MAX_IMPORT_CHARS = 262144;
    private static final int MAX_IMPORT_FILES = 50;
    /** Run now if unlocked, else once after the next successful unlock. */
    private void runWhenUnlocked(Runnable r) {
        if (r == null) return;
        if (!lockPending) { r.run(); return; }
        if (deferredUnlockActions.size() < 24) deferredUnlockActions.add(r);
    }
    /** Async completion: post to UI, but queue behind app lock. */
    private void postUnlocked(Runnable r) {
        ui.post(() -> runWhenUnlocked(r));
    }
    private void drainDeferredUnlockActions() {
        if (lockPending || deferredUnlockActions.isEmpty()) return;
        List<Runnable> run = new ArrayList<>(deferredUnlockActions);
        deferredUnlockActions.clear();
        for (Runnable r : run) {
            if (lockPending) { deferredUnlockActions.add(r); continue; }
            try { r.run(); } catch (Throwable ignored) { }
        }
    }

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
            if (changed) ui.post(() -> { if (!lockPending) refresh(); });
        });
        ctl.setListener(() -> ui.post(() -> { connecting = false;
                if (!lockPending) refresh(); }));
        WifiMonitorService.sync(this);
        lockPending = prefs.getBoolean("app_lock", false);
        buildShell();
        publishDynamicShortcuts();
        UpdateChecker.schedule(this);
        handleIntent(getIntent());
        if (settings.screenshotProtect())
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        refresh();
        startPolling();
        maybeAppLock();
        if (lockPending) deferredLaunchPrompts = true;
        else runLaunchPrompts();
    }

    /** Onboarding (fresh install) or What's New + launch update check
     *  (returning user). Deferred behind the app lock and run after
     *  unlock, so a locked launch never loses them. */
    private void runLaunchPrompts() {
        if (lockPending) { deferredLaunchPrompts = true; return; }
        deferredLaunchPrompts = false;
        if (!prefs.getBoolean("onboarded", false)) {
            ui.postDelayed(this::showOnboarding, 1200);
            return;
        }
        // Just updated: reopened as new — What's New once, same tab
        // (restore_tab already applied in buildShell), data kept.
        String lastSeen = prefs.getString("last_seen_version", "");
        boolean whatsNew = Logic.showWhatsNew(lastSeen, VERSION, true);
        // last_seen_version is written only when What's New is actually
        // shown (showWhatsNew onShow), never before: a kill/lock between
        // here and the delayed show must not lose it forever.
        if (!whatsNew) {
            prefs.edit().putString("last_seen_version", VERSION).apply();
            UpdateChecker.clearPendingState(this);
        }
        if (whatsNew) {
            whatsNewQueuedOrShowing = true;
            ui.postDelayed(this::showWhatsNew, 900);
        } else if (pendingShowUpdate) {
            consumePendingShowUpdate();
        } else {
            ui.postDelayed(() -> maybeAutoUpdateCheck(false), 1600);
        }
    }
    private void consumePendingShowUpdate() {
        if (!pendingShowUpdate || lockPending || whatsNewQueuedOrShowing)
            return;
        pendingShowUpdate = false;
        ui.postDelayed(() -> maybeAutoUpdateCheck(true), 600);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (prefs.getBoolean("app_lock", false) && lockDue()) lockPending = true;
        handleIntent(intent);
        if (lockPending) { showLockOverlay(); maybeAppLock(); }
    }
    /** Lock is due when timeout elapsed since leaving (0 = every return,
     *  except the return from the credential prompt itself). */
    private boolean lockDue() {
        if (suppressLockOnce) return false;
        int tmo = settings.appLockTimeoutMin();
        if (pausedAtMs == 0) return lastUnlockMs == 0;
        return tmo == 0
                || System.currentTimeMillis() - pausedAtMs > tmo * 60000L;
    }

    private static boolean extraTrue(Intent intent, String key) {
        return intent != null && intent.getExtras() != null
                && Logic.intentExtraTrue(intent.getExtras().get(key));
    }
    private void handleIntent(Intent intent) {
        if (intent == null) return;
        String t = intent.getStringExtra("tab");
        // MainActivity is exported (launcher): EVERY extra (tab,
        // kill_test, connect, show_update) is honoured ONLY with our
        // per-install token (notification / dynamic shortcut). An
        // untrusted app must not steer the UI to Servers/Tools/Settings
        // or queue navigation behind the app lock.
        boolean trusted = UpdateChecker.tokenOk(this, intent);
        if (!trusted) t = null;
        boolean showUpdate = trusted && extraTrue(intent, "show_update");
        boolean connect = trusted && extraTrue(intent, "connect");
        boolean killTest = trusted && extraTrue(intent, "kill_test");
        if (lockPending) {
            // Nothing navigates/connects behind the lock screen.
            if (t != null) pendingIntentTab = t;
            if (showUpdate) pendingShowUpdate = true;
            if (connect) pendingConnect = true;
            if (killTest) pendingKillTest = true;
            return;
        }
        applyIntentTab(t);
        if (killTest) applyKillTest();
        if (showUpdate) {
            pendingShowUpdate = true;
            // What's New (queued at launch) goes first; its dismiss
            // consumes this. Otherwise this consumes it directly.
            ui.postDelayed(this::consumePendingShowUpdate, 1000);
        }
        if (connect) ui.postDelayed(this::onConnectTap, 400);
    }
    /** Kill Switch Test shortcut: land on Tools at the test itself. */
    private void applyKillTest() {
        selectTab(2);
        if (pageScrollView != null)
            pageScrollView.post(() -> pageScrollView.scrollTo(0, 0));
        toast("Kill Switch Test \u2014 start with Step 1");
    }
    /** Dynamic Connect shortcut: a real boolean extra + token. (Static
     *  shortcut XML extras are always Strings, so a static
     *  connect="true" never satisfied getBooleanExtra \u2014 and could not
     *  carry the token anyway. Servers/Kill-test stay static.) */
    private void publishDynamicShortcuts() {
        try {
            android.content.pm.ShortcutManager sm =
                    getSystemService(android.content.pm.ShortcutManager.class);
            if (sm == null) return;
            String token = UpdateChecker.intentToken(this);
            List<android.content.pm.ShortcutInfo> shortcuts = new ArrayList<>();
            shortcuts.add(shortcut(sm, "connect",
                    R.string.sc_connect_short, R.string.sc_connect_long,
                    new Intent(this, MainActivity.class)
                            .setAction(Intent.ACTION_VIEW)
                            .putExtra("connect", true)
                            .putExtra(UpdateChecker.EXTRA_TOKEN, token)));
            shortcuts.add(shortcut(sm, "servers_dyn",
                    R.string.sc_servers_short, R.string.sc_servers_long,
                    new Intent(this, MainActivity.class)
                            .setAction(Intent.ACTION_VIEW)
                            .putExtra("tab", "profiles")
                            .putExtra(UpdateChecker.EXTRA_TOKEN, token)));
            shortcuts.add(shortcut(sm, "killtest_dyn",
                    R.string.sc_kill_short, R.string.sc_kill_long,
                    new Intent(this, MainActivity.class)
                            .setAction(Intent.ACTION_VIEW)
                            .putExtra("tab", "tools")
                            .putExtra("kill_test", true)
                            .putExtra(UpdateChecker.EXTRA_TOKEN, token)));
            sm.setDynamicShortcuts(shortcuts);
        } catch (Exception ignored) { }
    }
    private android.content.pm.ShortcutInfo shortcut(
            android.content.pm.ShortcutManager sm, String id,
            int shortLabel, int longLabel, Intent intent) {
        return new android.content.pm.ShortcutInfo.Builder(this, id)
                .setShortLabel(getString(shortLabel))
                .setLongLabel(getString(longLabel))
                .setIcon(android.graphics.drawable.Icon
                        .createWithResource(this, R.mipmap.ic_launcher))
                .setIntent(intent)
                .build();
    }
    private void applyIntentTab(String t) {
        if ("profiles".equals(t)) selectTab(1);
        else if ("tools".equals(t)) selectTab(2);
        else if ("settings".equals(t)) selectTab(3);
    }

    @Override protected void onResume() {
        super.onResume();
        if (prefs.getBoolean("app_lock", false) && !lockPending && lockDue())
            lockPending = true;
        suppressLockOnce = false;
        if (lockPending) { showLockOverlay(); maybeAppLock(); return; }
        resumePendingInstall(false);
        refresh(); startPolling();
        // Labels that can change outside (battery exemption, animation
        // entry, Wi-Fi counts) refresh on return to Settings.
        if (tab == 3 && subOverlay == null && guideOverlay == null)
            rebuildCurrentTabKeepingScroll();
        refreshWifiStatus();
    }
    private void rebuildCurrentTabKeepingScroll() {
        if (pageScrollView != null) pendingScroll = pageScrollView.getScrollY();
        selectTab(tab);
    }
    @Override public void onRequestPermissionsResult(int req,
            String[] perms, int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (prefs != null && prefs.getBoolean("app_lock", false)
                && !lockPending && lockDue()) lockPending = true;
        if (lockPending) {
            // Result arrived while the lock is due: no toast/rebuild
            // over the lock screen; replay once after unlock.
            final String[] p2 = perms; final int[] r2 = results;
            runWhenUnlocked(() -> onRequestPermissionsResult(req, p2, r2));
            showLockOverlay(); maybeAppLock();
            return;
        }
        if (req == 6 && results.length > 0
                && results[0] != PackageManager.PERMISSION_GRANTED)
            toast("Notifications blocked \u2014 status/update notifications "
                    + "will not show. Enable them in Settings \u2192 Automation.");
        // Notification permission just granted/denied: force re-post so
        // a previously denied status notification is not cache-suppressed.
        Notify.forceRefresh(this);
        if (ctl != null) ctl.notifyState(true);
        // Location/notification results change Settings labels + Wi-Fi
        // status: refresh everything visible, evaluate Wi-Fi now.
        WifiMonitorService.sync(this);
        refresh();
        refreshWifiStatus();
        if (tab == 3 && subOverlay == null && guideOverlay == null && !lockPending)
            rebuildCurrentTabKeepingScroll();
    }
    @Override protected void onPause() {
        pausedAtMs = System.currentTimeMillis();
        polling = false; pollGeneration++; super.onPause();
    }
    @Override protected void onDestroy() { polling = false; pollGeneration++;
        if (ctl != null) ctl.setListener(null); super.onDestroy(); }

    @Override public void onBackPressed() {
        if (lockPending) return; // locked: back never reveals content
        if (subOverlay != null) { hideSubScreen(); return; }
        if (guideOverlay != null) { hideGuide(); return; }
        if (tab != 0) { selectTab(0); return; }
        super.onBackPressed();
    }

    /** Opaque lock screen over everything until credential succeeds. */
    private void showLockOverlay() {
        // Launch dialogs live in their own window above the overlay:
        // dismiss and defer them so nothing shows over the lock.
        if (updateDialog != null && updateDialog.isShowing()) {
            pendingShowUpdate = true;
            updateDialog.dismiss();
        }
        if (whatsNewDialog != null && whatsNewDialog.isShowing()) {
            pendingWhatsNew = true;
            whatsNewDialog.dismiss();
        }
        if (onboardingDialog != null && onboardingDialog.isShowing()) {
            deferredLaunchPrompts = true;
            onboardingDialog.dismiss();
        }
        // EVERY other open dialog (export QR/private key, copy config,
        // import preview, delete, backup, split tunnel, pickers...)
        // lives in its own window above the overlay: dismiss it so the
        // lock cannot be bypassed through it. It is NOT re-shown after
        // unlock (stale/sensitive); the user is told it was closed.
        for (AlertDialog d : new ArrayList<>(openDialogs)) {
            if (d == updateDialog || d == whatsNewDialog
                    || d == onboardingDialog) continue;
            try {
                if (d.isShowing()) { dialogClosedByLock = true; d.dismiss(); }
            } catch (Exception ignored) { }
        }
        openDialogs.removeIf(d -> !d.isShowing());
        if (subOverlay != null) subOverlay.setVisibility(View.INVISIBLE);
        if (guideOverlay != null) guideOverlay.setVisibility(View.INVISIBLE);
        if (rootFrame == null) return;
        if (mainCol != null) mainCol.setVisibility(View.INVISIBLE);
        if (lockOverlay != null) { lockOverlay.bringToFront(); return; }
        LinearLayout lock = new LinearLayout(this);
        lock.setOrientation(LinearLayout.VERTICAL);
        lock.setGravity(Gravity.CENTER);
        lock.setBackgroundColor(Ui.BG);
        lock.setClickable(true); lock.setFocusable(true);
        lock.setContentDescription("Aegis VPN locked");
        lock.addView(new Ui.LogoView(this), new LinearLayout.LayoutParams(dp(96), dp(96)));
        TextView t = tv("Aegis VPN is locked", 20, Ui.TEXT, true);
        t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-2, -2);
        tlp.setMargins(0, dp(16), 0, dp(6));
        lock.addView(t, tlp);
        TextView sub = tv("Confirm your PIN / pattern / fingerprint to open.",
                14, Ui.MUTED, false);
        sub.setGravity(Gravity.CENTER);
        lock.addView(sub);
        LinearLayout btnBox = new LinearLayout(this);
        btnBox.setOrientation(LinearLayout.VERTICAL);
        btnBox.setPadding(dp(40), dp(10), dp(40), 0);
        pillButton(btnBox, "Unlock", true, v -> maybeAppLock());
        lock.addView(btnBox, new LinearLayout.LayoutParams(-1, -2));
        lockOverlay = lock;
        rootFrame.addView(lock, new FrameLayout.LayoutParams(-1, -1));
        if (mainCol != null) mainCol.setVisibility(View.INVISIBLE);
    }
    private void hideLockOverlay() {
        if (lockOverlay != null && rootFrame != null) rootFrame.removeView(lockOverlay);
        lockOverlay = null;
        if (subOverlay != null) subOverlay.setVisibility(View.VISIBLE);
        if (guideOverlay != null) guideOverlay.setVisibility(View.VISIBLE);
        if (mainCol != null && subOverlay == null && guideOverlay == null)
            mainCol.setVisibility(View.VISIBLE);
    }
    private void maybeAppLock() {
        if (!prefs.getBoolean("app_lock", false)) { lockPending = false; hideLockOverlay(); return; }
        lockPending = true;
        showLockOverlay();
        if (lockPromptInFlight) return; // one credential prompt only
        KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        if (km == null || !km.isDeviceSecure()) {
            // Fail closed, never open: no credential exists to verify.
            toastAlways("App lock is ON but this phone has no PIN/fingerprint — "
                    + "set one in Android Settings, then reopen Aegis VPN");
            finish();
            return;
        }
        Intent i = km.createConfirmDeviceCredentialIntent(
                "Unlock Aegis VPN", "Confirm it's you to open the app");
        if (i == null) {
            toastAlways("Could not open the unlock prompt — Aegis VPN stays locked");
            finish();
            return;
        }
        lockPromptInFlight = true;
        startActivityForResult(i, REQ_LOCK);
    }
    /** Request VPN consent for ONE purpose; true if prompt was shown. */
    private boolean requestVpnConsent(int purpose, String profileId) {
        Intent consent = VpnService.prepare(this);
        if (consent == null) return false;
        vpnPurpose = purpose;
        pendingProfileId = profileId;
        startActivityForResult(consent, REQ_VPN);
        return true;
    }
    /** Connect a profile, asking consent first if needed (no surprise
     *  auto-connect for any other purpose). Remembers recent on all paths. */
    private void connectProfile(ProfileStore.Profile p) {
        if (p == null) return;
        store.setActive(p.id);
        rememberRecent(p.id);
        if (requestVpnConsent(VPN_CONNECT, p.id)) {
            toast("Allow the Android VPN permission to connect to " + p.name);
            return;
        }
        connecting = true;
        ctl.connect(p);
        ui.postDelayed(() -> { connecting = false; refresh(); }, 6000);
        refresh();
    }

    // ---------------- shell / navigation ----------------
    private int dp(int v) { return Math.round(v * Ui.densityFactor * getResources().getDisplayMetrics().density); }

    private void buildShell() {
        buildingShell = true;
        try { buildShellImpl(); } finally { buildingShell = false; }
    }
    private void buildShellImpl() {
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
            TextView label = tv(Logic.NAV_TABS[i], 11.5f, Ui.MUTED, false);
            label.setGravity(Gravity.CENTER);
            item.addView(label);
            item.setContentDescription(Logic.NAV_TABS[i] + " tab");
            item.setMinimumHeight(dp(56));
            Ui.addRipple(item, 16);
            item.setOnClickListener(v -> { haptic(v); Ui.pressFeedback(v); selectTab(idx); });
            navItems.add(item);
            navBar.addView(item, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        LinearLayout.LayoutParams navLp = new LinearLayout.LayoutParams(-1, -2);
        navLp.setMargins(dp(16), dp(4), dp(16), dp(14));
        col.addView(navBar, navLp);
        setContentView(root);
        int restoreTab = pendingTab >= 0 ? pendingTab : -1;
        if (pendingTab < 0) {
            // Restore ONLY if the install actually happened (running
            // version == pending target, newer than saver). A cancelled
            // install clears all pending keys together instead of
            // hijacking this or a later cold launch.
            int saved = prefs.getInt("restore_tab", -1);
            if (saved >= 0 && Logic.shouldRestoreTab(
                    UpdateChecker.pendingFrom(this),
                    UpdateChecker.pendingTo(this), VERSION,
                    UpdateChecker.pendingMs(this),
                    System.currentTimeMillis()))
                restoreTab = saved;
            if (saved >= 0 || !UpdateChecker.pendingTo(this).isEmpty())
                UpdateChecker.clearPendingState(this);
        }
        boolean restored = restoreTab >= 0;
        pendingTab = -1;
        selectTab(restored ? Math.max(0, Math.min(3, restoreTab)) : 0);
        // brief identity splash, fades out
        LinearLayout splash = new LinearLayout(this);
        splash.setOrientation(LinearLayout.VERTICAL);
        splash.setGravity(Gravity.CENTER);
        splash.setBackgroundColor(Ui.BG);
        splash.setClickable(true); splash.setFocusable(true); // consumes touch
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
        if (lockPending) showLockOverlay();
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
        if (lockPending) { runWhenUnlocked(this::applyAppearanceInPlace); return; }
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
                resetAppearanceFull(true);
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
        lockOverlay = null; // buildShell re-adds it if still locked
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
        if (lockPending && !buildingShell) {
            // Async/intent navigation never moves the UI behind the lock.
            pendingIntentTab = idx == 1 ? "profiles" : idx == 2 ? "tools"
                    : idx == 3 ? "settings" : null;
            if (idx == 0) runWhenUnlocked(() -> selectTab(0));
            return;
        }
        if (guideOverlay != null) hideGuide();
        int prev = tab;
        if (pageScrollView != null && prev >= 0 && prev < 4)
            tabScroll[prev] = pageScrollView.getScrollY();
        if (idx != 1 && selectMode) { selectMode = false; selectedIds.clear(); }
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
        pageScrollView = page instanceof ScrollView ? (ScrollView) page : null;
        final int sy = pendingScroll > 0 ? pendingScroll
                : (idx == prev ? 0 : tabScroll[idx]);
        pendingScroll = 0;
        if (sy > 0 && page instanceof ScrollView)
            page.post(() -> ((ScrollView) page).scrollTo(0, sy));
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
        toggle.setLabel(label);
        toggle.setMinimumWidth(dp(56)); toggle.setMinimumHeight(dp(48));
        toggle.setListener(on -> { haptic(toggle); cb.onToggle(on); });
        row.addView(toggle);
        row.setMinimumHeight(dp(56));
        row.setClickable(true);
        row.setContentDescription(label + (checked ? " on" : " off")
                + ". Tap to toggle.");
        Ui.addRipple(row, 14);
        row.setOnClickListener(v -> {
            haptic(v); Ui.pressFeedback(v);
            toggle.setOn(!toggle.isOn(), true);
            row.setContentDescription(label + (toggle.isOn() ? " on" : " off")
                    + ". Tap to toggle.");
        });
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    private void divider(LinearLayout parent) {
        View v = new View(this);
        v.setBackgroundColor(Ui.STROKE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1) / 2));
        lp.setMargins(dp(38), 0, 0, 0);
        parent.addView(v, lp);
    }

    /** Builder that tracks every dialog and gates show() behind the
     *  app lock: a dialog requested while locked is queued and shown
     *  only after unlock, never over the lock screen. */
    private final class GuardedBuilder extends AlertDialog.Builder {
        GuardedBuilder() {
            super(MainActivity.this,
                    Ui.dark ? R.style.AppDialog : R.style.AppDialogLight);
        }
        @Override public AlertDialog create() {
            AlertDialog d = super.create();
            openDialogs.add(d);
            return d;
        }
        @Override public AlertDialog show() {
            if (lockPending) {
                runWhenUnlocked(() -> {
                    if (!isFinishing() && !isDestroyed()) show();
                });
                return null;
            }
            AlertDialog d = create();
            showTracked(d);
            return d;
        }
    }
    private AlertDialog.Builder dialog() { return new GuardedBuilder(); }
    /** Show a create()d dialog through the same lock gate + tracking. */
    private void showTracked(AlertDialog d) {
        if (d == null) return;
        openDialogs.add(d);
        if (lockPending) { runWhenUnlocked(() -> showTracked(d)); return; }
        if (!isFinishing() && !isDestroyed()) d.show();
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

    private void toast(String s) {
        // Toasts float over the lock screen and can leak profile/IP
        // details from async completions: suppressed while locked.
        if (lockPending) return;
        toastAlways(s);
    }
    private void toastAlways(String s) {
        if (s == null || s.isEmpty()) return;
        try { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
        catch (Exception ignored) { }
    }
    /** Wrap a dialog body so long content scrolls instead of clipping. */
    private ScrollView scrollable(View body) {
        ScrollView sv = new ScrollView(this);
        sv.addView(body);
        return sv;
    }
    /** Single ping threshold helper (matches Logic.pingLabel bands). */
    private int pingColor(long ms) {
        return ms < 0 ? Ui.DANGER : ms < 60 ? Ui.ACCENT2
                : ms < 120 ? Ui.ACCENT : ms < 220 ? Ui.AMBER : Ui.DANGER;
    }
    private void setPingViews(String id, long ms) {
        List<TextView> vs = pingViewLists.get(id);
        if (vs == null) return;
        for (TextView v : vs) {
            v.setText(ms < 0 ? "no reply" : ms + " ms\n" + Logic.pingLabel(ms));
            v.setTextColor(pingColor(ms));
        }
    }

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
        homeKillChip = tv(killSwitchChipText(),
                11.5f, ctl.killSwitchSetting() ? Ui.ACCENT2 : Ui.MUTED, true);
        homeKillChip.setPadding(dp(11), dp(6), dp(11), dp(6));
        homeKillChip.setBackground(Ui.rounded(this, Ui.CARD2, 20));
        head.addView(homeKillChip);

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
                v -> {
                    ProfileStore.Profile ap = currentProfile();
                    if (ap != null && requestVpnConsent(VPN_CONNECT, ap.id)) {
                        toast("Allow the Android VPN permission to reconnect");
                        return;
                    }
                    toast("Reconnecting…");
                    if (ap != null) { store.setActive(ap.id); rememberRecent(ap.id); }
                    ctl.reconnectNow(); refresh();
                });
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
        sessionSectionTitle = sectionTitle(root, "LIVE SESSION");
        LinearLayout grid1 = rowOf(root);
        statDown = statCard(grid1, Ui.IconView.DOWN, "Download");
        statUp = statCard(grid1, Ui.IconView.UP, "Upload");
        LinearLayout grid2 = rowOf(root);
        statSession = statCard(grid2, Ui.IconView.CLOCK, "Session");
        statHandshake = statCard(grid2, Ui.IconView.BOLT, "Handshake");
        pillButton(root, "Reset usage stats", false, v -> dialog()
                .setTitle("Reset usage stats?")
                .setMessage("Recorded session history and totals on this "
                        + "phone will be cleared. The VPN connection is not affected.")
                .setPositiveButton("Reset stats", (d, w) -> {
                    new Usage(this).clear();
                    lastUsageRefreshMs = 0;
                    toast("Usage stats reset");
                    refresh();
                }).setNegativeButton("Cancel", null).show());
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
        ipValue = tv(storedIpValue == null ? "Public IP not checked" : storedIpValue,
                17, Ui.TEXT, true);
        ipSub = tv(storedIpSub == null
                ? "Tap check to see the IP the world sees" : storedIpSub,
                13, Ui.MUTED, false);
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
        // Toggle = the saved setting. Armed/blocking RIGHT NOW is a
        // separate truth (chip + text below): while explicitly
        // disconnected the setting can be ON yet suspended until the
        // next connect, and the UI must say so, not "fail-closed now".
        killToggle = new Ui.ToggleView(this, ctl.killSwitchSetting());
        killToggle.setLabel("Kill Switch");
        killToggle.setListener(on -> {
            if (on && requestVpnConsent(VPN_KILL, null)) {
                // Not armed until consent is granted: revert the toggle,
                // and granting consent must NOT auto-connect.
                killToggle.setOn(ctl.killSwitchSetting(), false);
                toast("Allow the Android VPN permission to arm Kill Switch");
                return;
            }
            boolean wasBlocked = ctl.isBlocked();
            ctl.setKillSwitch(on);
            toast(on ? killSwitchArmedText(true)
                    : wasBlocked ? "Kill Switch OFF — internet unblocked"
                    : "Kill Switch OFF — it will not block if the VPN drops");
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
        badge.setTextSize(13f * Ui.fontScale);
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
                    12.5f, savedPing < 0 ? Ui.MUTED : pingColor(savedPing), true);
            ping.setGravity(Gravity.END);
            pingViews.put(p.id, ping);
            pingViewLists.computeIfAbsent(p.id, k -> new ArrayList<>()).add(ping);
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
        Ui.addRipple(row, 18);
        row.setOnClickListener(v -> {
            haptic(v); Ui.pressFeedback(v);
            if (selectMode) {
                if (!selectedIds.remove(p.id)) selectedIds.add(p.id);
                refresh();
            } else if (ctl.uiState() == Logic.UiState.PAUSED
                    && !p.id.equals(ctl.currentProfileId())) {
                store.setActive(p.id);
                rememberRecent(p.id);
                toast(p.name + " selected — VPN stays paused and will "
                        + "use it on resume");
                refresh();
            } else if ((ctl.isTunnelUp() || ctl.isBlocked()
                    || ctl.uiState() == Logic.UiState.WARNING
                    || ctl.uiState() == Logic.UiState.RECONNECTING)
                    && !p.id.equals(ctl.currentProfileId())) {
                toast("Switching to " + p.name + "…");
                connectProfile(p);
            } else {
                store.setActive(p.id);
                rememberRecent(p.id);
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
            rebuildCurrentTabKeepingScroll();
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
        String[] sortNames = {"All (manual order)", "Favourites", "Fastest", "Country"};
        int sortMode = Math.max(0, Math.min(3, prefs.getInt("server_sort", 0)));
        for (int r = 0; r < 2; r++) {
            LinearLayout sortRow = rowOf(root);
            for (int c = 0; c < 2; c++) {
                final int mode = r * 2 + c;
                TextView chip = pillButton(sortRow, sortNames[mode], mode == sortMode, v -> {
                    prefs.edit().putInt("server_sort", mode).apply();
                    rebuildCurrentTabKeepingScroll();
                });
                sortRow.removeView(chip);
                chip.setTextSize(13.5f * Ui.fontScale);
                sortRow.addView(chip, weight(1f, 8));
            }
        }
        root.addView(tv(sortMode == 0
                ? "Manual order: long-press a server → Move up / Move down."
                : "Sorted by " + sortNames[sortMode].toLowerCase(Locale.US)
                        + " — manual Move up/down order shows in All.",
                12.5f, Ui.FAINT, false));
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
        sectionTitle(root, Logic.TOOLS_SECTIONS[0]);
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
        ksResult = tv(storedKs, 15, storedKsColor == 0 ? Ui.TEXT : storedKsColor, true);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.setMargins(0, dp(14), 0, 0);
        ks.addView(ksResult, rlp);

        sectionTitle(root, Logic.TOOLS_SECTIONS[1]);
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
        leakResult = tv(storedLeak, 14.5f, Ui.MUTED, false);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(-1, -2);
        llp.setMargins(0, dp(14), 0, 0);
        leak.addView(leakResult, llp);

        LinearLayout speed = card(root);
        speed.addView(tv("Speed & Ping Test", 17, Ui.TEXT, true));
        speed.addView(tv("Real measurement through your current connection. "
                + "Downloads about 10 MB.", 13.5f, Ui.MUTED, false));
        pillButton(speed, "Run speed test", true, v -> speedTest());
        pillButton(speed, "Speed test history", false, v -> speedHistory());
        pillButton(speed, "MTU help — why speed can stall", false, v -> mtuProbe());
        speedResult = tv(storedSpeed, 14.5f, Ui.MUTED, false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.setMargins(0, dp(14), 0, 0);
        speed.addView(speedResult, slp);

        sectionTitle(root, Logic.TOOLS_SECTIONS[2]);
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

        sectionTitle(root, Logic.TOOLS_SECTIONS[3]);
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
        root.addView(tv("Aegis VPN v" + VERSION
                + " — everything in one serial order. Applied when you connect, unless noted.",
                14, Ui.MUTED, false));

        // 4.1 CONNECTION
        sectionTitle(root, Logic.SETTINGS_GROUPS[0]);
        LinearLayout set = card(root);
        switchRow(set, Ui.IconView.SHIELD, "Block ads & trackers",
                "ON by default. Forces AdGuard ad-blocking DNS through "
                + "the tunnel, so ad domains inside other apps stop "
                + "loading. Honest limit: ads served from the same "
                + "domain as the content (YouTube, Facebook) and apps "
                + "with their own encrypted DNS can still show ads.",
                settings.adBlock(), on -> {
                    settings.setAdBlock(on);
                    syncDnsButtons();
                    AppLog.log(this, "Ad-block " + (on ? "ON" : "OFF"));
                    toast("Ad-block " + (on ? "ON" : "OFF")
                            + " — applies on next connect");
                });
        String pdns = privateDnsWarning();
        if (!pdns.isEmpty()) {
            LinearLayout.LayoutParams pdlp =
                    new LinearLayout.LayoutParams(-1, -2);
            pdlp.setMargins(dp(4), dp(8), dp(4), 0);
            set.addView(tv(pdns, 13.5f, Ui.AMBER, true), pdlp);
            pillButton(set, "Open Private DNS settings", false, v -> {
                try {
                    startActivity(new android.content.Intent(
                            "android.settings.PRIVATE_DNS_SETTINGS"));
                } catch (Exception e) {
                    try {
                        startActivity(new android.content.Intent(
                                android.provider.Settings
                                        .ACTION_WIRELESS_SETTINGS));
                    } catch (Exception e2) {
                        toast("Open Settings > Network > Private DNS "
                                + "and set it to Automatic");
                    }
                }
            });
        }
        divider(set);
        dnsBtn = pillButton(set, dnsButtonLabel(), false, v ->
                dialog().setTitle("Choose DNS")
                        .setSingleChoiceItems(AppSettings.DNS_NAMES,
                                Math.max(0, Math.min(AppSettings.DNS_NAMES.length - 1,
                                        settings.dnsIndex())),
                                (d, which) -> {
                                    settings.setDnsIndex(which); // clears custom
                                    syncDnsButtons();
                                    AppLog.log(this, "DNS set to "
                                            + AppSettings.DNS_NAMES[which]);
                                    d.dismiss();
                                    toast("DNS saved — applies on next connect");
                                }).show());
        customDnsBtn = pillButton(set, customDnsButtonLabel(), false,
                v -> customDnsDialog((TextView) v));
        dnsEffective = tv(effectiveDnsText(), 13, Ui.MUTED, false);
        LinearLayout.LayoutParams delp = new LinearLayout.LayoutParams(-1, -2);
        delp.setMargins(dp(4), dp(10), dp(4), 0);
        set.addView(dnsEffective, delp);
        pillButton(set, "MTU: " + (settings.mtu() > 0 ? settings.mtu() : "auto (1420 if profile silent)"),
                false, v -> numberDialog("MTU — 0 = auto (1420 only if the profile "
                                + "does not set MTU); use 1280 only if pages stall",
                        settings.mtu(), 0, 1500, val -> {
                            settings.setMtu(val);
                            ((TextView) v).setText("MTU: "
                                    + (settings.mtu() > 0 ? settings.mtu()
                                            : "auto (1420 if profile silent)"));
                        }));
        switchRow(set, Ui.IconView.GAUGE, "Auto MTU (1420 — faster)",
                "Avoids fragmentation blackholes on mobile/PPPoE paths",
                settings.autoMtu(), on -> {
                    settings.setAutoMtu(on);
                    toast("Auto MTU " + (on ? "ON" : "OFF") + " — next connect");
                });
        divider(set);
        pillButton(set, "Persistent keepalive: "
                + (settings.keepalive() > 0 ? settings.keepalive() + "s"
                        : "profile value (25s if profile silent)"),
                false, v -> numberDialog(
                        "Persistent keepalive seconds — 0 = keep the profile's "
                                + "value (25s is added only if the profile has none)",
                        settings.keepalive(), 0, 600, val -> {
                            settings.setKeepalive(val);
                            ((TextView) v).setText("Persistent keepalive: "
                                    + (settings.keepalive() > 0 ? settings.keepalive() + "s"
                                            : "profile value (25s if profile silent)"));
                        }));
        switchRow(set, Ui.IconView.BOLT, "Automatic failover",
                "If a server dies, switch to the next fastest saved server. "
                        + "Kill Switch blocks traffic during the switch.",
                settings.autoFailover(), on -> {
                    settings.setAutoFailover(on);
                    toast("Failover " + (on ? "ON" : "OFF"));
                    syncAllDayFromComponents(on);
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
                "Block screenshots/recording of this app (applies immediately)",
                settings.screenshotProtect(), on -> { settings.setScreenshotProtect(on);
                    if (on) getWindow().addFlags(
                            android.view.WindowManager.LayoutParams.FLAG_SECURE);
                    else getWindow().clearFlags(
                            android.view.WindowManager.LayoutParams.FLAG_SECURE);
                    toast("Screenshot protection " + (on ? "ON" : "OFF") + " — applied now"); });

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
                    if (on && notificationsBlocked())
                        toast("Notifications blocked \u2014 allow them below "
                                + "under Status notification");
                    if (on && !isBatteryExempt()) requestBatteryExempt();
                    rebuildCurrentTabKeepingScroll(); // sync component switches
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
                    toast("Auto Wi-Fi protection " + (on ? "ON" : "OFF"));
                    evaluateWifiNow();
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
            Set<String> a = settings.alwaysSsids();
            if (a.remove(ssid)) settings.setAlwaysSsids(a); // exclusive
            AppLog.log(this, "Trusted Wi-Fi added");
            toast("Trusted: " + ssid);
            evaluateWifiNow();
            refreshWifiStatus();
            rebuildCurrentTabKeepingScroll();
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
            evaluateWifiNow();
            toast("Always protect: " + ssid + " — VPN auto-connects here");
            refreshWifiStatus();
            rebuildCurrentTabKeepingScroll();
        });
        pillButton(auto, "Manage trusted networks ("
                + settings.trustedSsids().size() + ")", false, v -> manageTrusted());
        pillButton(auto, "Clear always-protect list ("
                + settings.alwaysSsids().size() + ")", false, v -> {
            settings.setAlwaysSsids(new HashSet<>());
            evaluateWifiNow();
            toast("Always-protect list cleared");
            refreshWifiStatus();
            rebuildCurrentTabKeepingScroll();
        });
        pillButton(auto, "Clear trusted Wi-Fi list ("
                + settings.trustedSsids().size() + ")", false, v -> {
            settings.setTrustedSsids(new HashSet<>());
            evaluateWifiNow();
            toast("Trusted list cleared");
            refreshWifiStatus();
            rebuildCurrentTabKeepingScroll();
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
                    if (on) ctl.evaluateAutoMobile("setting-enabled");
                    toast("Mobile auto-connect " + (on ? "ON" : "OFF")); });
        divider(auto);
        switchRow(auto, Ui.IconView.CLOCK, "Start on boot",
                "Reconnect last server after restart, Kill Switch first",
                settings.startOnBoot(), on -> {
                    settings.setStartOnBoot(on);
                    toast("Start on boot " + (on ? "ON" : "OFF"));
                    syncAllDayFromComponents(on);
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
        pauseBtn = pillButton(auto, pauseButtonLabel(), false, v -> pauseDialog());
        pillButton(auto, "Data-usage alert: " + (settings.dataAlertMb() > 0
                ? settings.dataAlertMb() + " MB" : "off"), false, v ->
                numberDialog("Alert after VPN data today (MB, 0 = off)", settings.dataAlertMb(), 0, 1000000, val -> {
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
                    Notify.forceRefresh(this);
                    ctl.notifyState(true);
                    if (on) requestNotificationPermission(
                            "The live status notification (with its "
                            + "Disconnect \u2014 restore internet action)");
                    if (!on) Notify.cancel(this);
                    else refresh();
                    toast("Status notification " + (on ? "ON" : "OFF"));
                    syncAllDayFromComponents(on);
                    rebuildCurrentTabKeepingScroll();
                });
        if (prefs.getBoolean("status_notification", true))
            addNotificationWarning(auto,
                    "the live status notification");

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
            resetAppearanceFull(true);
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
                v -> pickFile("*/*", REQ_BACKUP));

        // 4.7 UPDATES
        sectionTitle(root, Logic.SETTINGS_GROUPS[6]);
        LinearLayout upd = card(root);
        switchRow(upd, Ui.IconView.BOLT, "Update notifications",
                "Daily background check — told as soon as a new version is published",
                UpdateChecker.notificationsOn(this), on -> {
                    UpdateChecker.setNotificationsOn(this, on);
                    if (on) requestNotificationPermission(
                            "Update notifications (told when a new "
                            + "version is published)");
                    toast("Update notifications " + (on ? "ON" : "OFF"));
                    rebuildCurrentTabKeepingScroll();
                });
        if (UpdateChecker.notificationsOn(this))
            addNotificationWarning(upd, "update notifications");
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

    // ---- notification permission: asked in context, warned in-app ----
    private boolean notificationsBlocked() {
        boolean perm = Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        == PackageManager.PERMISSION_GRANTED;
        android.app.NotificationManager nm = (android.app.NotificationManager)
                getSystemService(NOTIFICATION_SERVICE);
        boolean enabled = nm == null || nm.areNotificationsEnabled();
        return Logic.notificationsBlocked(Build.VERSION.SDK_INT, perm, enabled);
    }
    /** Ask in context (the toggle/connect that needs notifications).
     *  If Android will no longer show the prompt, explain honestly and
     *  offer the system notification settings instead of silence. */
    private void requestNotificationPermission(String why) {
        if (!notificationsBlocked()) return;
        boolean permDenied = Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED;
        if (permDenied && (!prefs.getBoolean("notif_prompted", false)
                || shouldShowRequestPermissionRationale(
                        Manifest.permission.POST_NOTIFICATIONS))) {
            prefs.edit().putBoolean("notif_prompted", true).apply();
            requestPermissions(new String[]{
                    Manifest.permission.POST_NOTIFICATIONS}, 6);
            return;
        }
        dialog().setTitle("Notifications are blocked")
            .setMessage(why + "\n\nAndroid is blocking Aegis VPN "
                    + "notifications, so they will not show until you "
                    + "allow them in system settings.")
            .setPositiveButton("Open notification settings", (d, w) -> {
                try {
                    startActivity(new Intent(
                            Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE,
                                    getPackageName()));
                } catch (Exception e) {
                    try {
                        startActivity(new Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + getPackageName())));
                    } catch (Exception e2) {
                        toast("Open Settings \u2192 Apps \u2192 Aegis VPN "
                                + "\u2192 Notifications");
                    }
                }
            })
            .setNegativeButton("Later", null).show();
    }
    private void addNotificationWarning(LinearLayout parent, String why) {
        if (!notificationsBlocked()) return;
        TextView warn = tv("\u26a0 Notifications are blocked \u2014 " + why
                + " will not show.", 13.5f, Ui.AMBER, true);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(-1, -2);
        wlp.setMargins(dp(4), dp(10), dp(4), 0);
        parent.addView(warn, wlp);
        pillButton(parent, "Allow notifications", true,
                v -> requestNotificationPermission(why));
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

    private String dnsButtonLabel() {
        return "DNS: " + AppSettings.DNS_NAMES[settings.dnsIndex()]
                + (settings.customDns().isEmpty() ? "" : " (custom DNS overrides)");
    }
    private String customDnsButtonLabel() {
        return "Custom DNS: " + (settings.customDns().isEmpty()
                ? "off" : settings.customDns());
    }
    /** Android Private DNS with a named provider bypasses the
     *  tunnel's DNS entirely, so ad-blocking (and DNS leak
     *  protection) silently stops working. Warn, never hide it. */
    private String privateDnsWarning() {
        try {
            String mode = android.provider.Settings.Global.getString(
                    getContentResolver(), "private_dns_mode");
            if ("hostname".equals(mode)) {
                String host = android.provider.Settings.Global.getString(
                        getContentResolver(), "private_dns_specifier");
                return "Warning: Android Private DNS is set to "
                        + (host == null || host.isEmpty() ? "a provider" : host)
                        + " — it bypasses the VPN's DNS, so ads will NOT "
                        + "be blocked. Set Private DNS to Automatic.";
            }
        } catch (Exception ignored) { }
        return "";
    }

    private String effectiveDnsText() {
        ProfileStore.Profile active = store.byId(store.activeId());
        String profileDns = active == null ? null
                : Logic.configValue(active.conf, "DNS");
        String eff = Logic.effectiveDns(settings.adBlock(),
                settings.dnsValue(), profileDns);
        String source = settings.adBlock()
                ? (Logic.isAdBlockingDns(settings.dnsValue())
                        ? "ad-block, your AdGuard choice"
                        : "ad-block ON — overrides other DNS")
                : (!settings.customDns().isEmpty() ? "custom"
                        : settings.dnsIndex() > 0 ? "preset"
                        : profileDns != null && !profileDns.isEmpty()
                                ? "profile" : "fallback");
        return "Effective DNS on next connect: " + eff + " (" + source + ")"
                + (ctl.isTunnelUp() ? "\nCurrent tunnel keeps its DNS until reconnect." : "");
    }
    private void syncDnsButtons() {
        if (dnsBtn != null) dnsBtn.setText(dnsButtonLabel());
        if (customDnsBtn != null) customDnsBtn.setText(customDnsButtonLabel());
        if (dnsEffective != null) dnsEffective.setText(effectiveDnsText());
    }
    /** Turning any all-day component off turns the all-day switch off. */
    private void syncAllDayFromComponents(boolean componentOn) {
        if (!componentOn && settings.allDayMode()) {
            settings.setAllDayMode(false);
            toast("All-day mode OFF (a component was turned off)");
            if (tab == 3) rebuildCurrentTabKeepingScroll();
        }
    }
    private String pauseButtonLabel() {
        long left = Logic.pauseRemainingMs(ctl.pauseUntilMs(), System.currentTimeMillis());
        if (left > 0) return "VPN paused — resumes in " + formatCountdown(left)
                + " (tap to change)";
        if (ctl.uiState() == Logic.UiState.PAUSED)
            return "VPN paused on trusted Wi-Fi (tap to resume/change)";
        Logic.UiState st = ctl.uiState();
        return (st == Logic.UiState.CONNECTED || st == Logic.UiState.RECONNECTING
                || st == Logic.UiState.BLOCKED)
                ? "Pause VPN (5 / 15 / 30 / 60 / custom)"
                : "Pause VPN (connect first)";
    }
    private String formatCountdown(long ms) {
        long sec = Math.max(0, ms / 1000);
        return String.format(Locale.US, "%d:%02d", sec / 60, sec % 60);
    }
    /** Full appearance reset: every appearance/motion key, no leftovers. */
    private void resetAppearanceFull(boolean includeAnim) {
        prefs.edit().putInt("theme", 0).apply();
        settings.setUiStyle(Logic.DEFAULT_UI_STYLE);
        settings.setAccentCustom(0);
        settings.setCornerRadius(1);
        settings.setGlassOpacity(-1);
        settings.setFontScale(1);
        settings.setDensity(0);
        settings.setCustomBg(0); settings.setCustomSurface(0); settings.setCustomText(0);
        if (includeAnim) {
            settings.setAnimStyle(Logic.DEFAULT_ANIM_STYLE);
            settings.setAnimSpeed(1);
            settings.setPressEffect(0);
            settings.setAnimStagger(true);
            settings.setDriftSpeed(1);
            settings.setCustomDuration(100); settings.setCustomOvershoot(100);
            settings.setCustomStaggerMs(45); settings.setCustomDirection(0);
            settings.setHaptics(true); settings.setHapticStrength(1);
        }
        Ui.reloadMotion(this);
    }

    // ---------------- refresh / state ----------------
    /** Profile the tunnel is actually on (failover/switch may differ
     *  from the selected/active one). Falls back to selected. */
    private ProfileStore.Profile currentProfile() {
        ProfileStore.Profile p = store.byId(ctl.currentProfileId());
        return p != null ? p : store.byId(store.activeId());
    }
    private String stateLabel(Logic.UiState st) {
        switch (st) {
            case CONNECTED: return "Connected";
            case RECONNECTING: return "Reconnecting";
            case BLOCKED: return "Blocked by Kill Switch";
            case PAUSED: return ctl.isTrustedPause()
                    && Logic.pauseRemainingMs(ctl.pauseUntilMs(),
                            System.currentTimeMillis()) <= 0
                    ? "Paused on trusted Wi-Fi" : "Paused";
            case WARNING: return "Kill Switch warning — NOT blocked";
            default: return "Off";
        }
    }
    private void refresh() {
        boolean up = ctl.isTunnelUp();
        ProfileStore.Profile active = store.byId(store.activeId());
        if (hero != null) {
            // Hero/status derive from ctl.uiState() ONLY (single source
            // of truth): trusted-Wi-Fi pause has no pause_until, so the
            // old health/pauseLeft derivation showed it as OFF.
            Logic.UiState uiState = ctl.uiState();
            boolean warning = uiState == Logic.UiState.WARNING;
            boolean paused = uiState == Logic.UiState.PAUSED;
            long pauseLeft = Logic.pauseRemainingMs(ctl.pauseUntilMs(), System.currentTimeMillis());
            boolean trustedPause = paused && pauseLeft <= 0;
            ProfileStore.Profile current = currentProfile();
            ProfileStore.Profile shown = uiState == Logic.UiState.OFF
                    ? active : current;
            hero.setState(paused ? Ui.HeroView.PAUSED
                    : warning ? Ui.HeroView.WARNING
                    : uiState == Logic.UiState.CONNECTED ? Ui.HeroView.ON
                    : uiState == Logic.UiState.BLOCKED ? Ui.HeroView.BLOCKED
                    : uiState == Logic.UiState.RECONNECTING ? Ui.HeroView.CONNECTING
                    : Ui.HeroView.OFF);
            hero.setContentDescription(warning
                    ? "Kill Switch warning — VPN down and not blocked. Tap to reconnect."
                    : paused ? "VPN paused — real IP visible. Tap to resume or disconnect."
                    : "Connect or disconnect VPN");
            String newStatus = paused ? "Paused"
                    : warning ? "Kill Switch warning"
                    : uiState == Logic.UiState.CONNECTED ? "Connected"
                    : uiState == Logic.UiState.RECONNECTING ? "Reconnecting…"
                    : uiState == Logic.UiState.BLOCKED ? "Blocked"
                    : "Disconnected";
            if (!newStatus.equals(statusTitle.getText().toString())) {
                statusTitle.setText(newStatus);
                if (Ui.animOn(this))
                    Ui.animateEnter(statusTitle, Logic.MOTION_PAGE_MS, 0, 1);
            }
            statusTitle.setTextColor(uiState == Logic.UiState.CONNECTED ? Ui.ACCENT2
                    : warning || uiState == Logic.UiState.BLOCKED ? Ui.DANGER
                    : paused || uiState == Logic.UiState.RECONNECTING
                            ? Ui.AMBER : Ui.TEXT);
            if (homeKillChip != null) {
                homeKillChip.setText(killSwitchChipText());
                homeKillChip.setTextColor(warning ? Ui.DANGER
                        : ctl.killSwitchSetting() ? Ui.ACCENT2 : Ui.MUTED);
            }
            if (healthText != null) {
                long age = ctl.handshakeAgeSec();
                long ping = shown == null ? -1 : prefs.getLong("ping_" + shown.id, -1);
                int score = uiState == Logic.UiState.CONNECTED
                        ? Logic.healthScore(Math.max(0, age), ping, 1) : 0;
                healthText.setText(
                        "State: " + (warning ? "WARNING — VPN down and NOT blocked; "
                                        + "real IP may be visible, reconnect now"
                                : uiState == Logic.UiState.CONNECTED ? "Healthy"
                                : uiState == Logic.UiState.RECONNECTING
                                        ? "Reconnecting — server not answering yet"
                                : uiState == Logic.UiState.BLOCKED ? "Blocked by Kill Switch"
                                : trustedPause ? "Paused on trusted Wi-Fi — real IP visible"
                                : paused ? "Paused — real IP visible" : "Off")
                        + (shown == null || uiState == Logic.UiState.OFF ? ""
                                : "\nServer: " + shown.name)
                        + "\nHandshake: " + (age < 0 ? "none yet" : age + "s ago")
                        + "   •   Ping: " + (ping < 0 ? "not measured" : ping + " ms")
                        + "\nNetwork: " + ctl.networkType()
                        + "   •   Last reconnect: " + (ctl.lastReconnectMs() == 0 ? "never"
                                : new SimpleDateFormat("HH:mm:ss", Locale.US)
                                        .format(new Date(ctl.lastReconnectMs())))
                        + (uiState == Logic.UiState.CONNECTED
                                ? "\nHealth score: " + score + "/100" : ""));
            }
            statusSub.setText(shown == null
                    ? "Import a server profile to get started"
                    : warning
                        ? "VPN is down and traffic is NOT blocked — your real IP "
                          + "may be visible. Tap Reconnect now, or Disconnect "
                          + "below to restore internet on purpose."
                    : trustedPause
                        ? "Paused on trusted Wi-Fi"
                          + (current == null ? "" : " (" + current.name + ")")
                          + " — your real IP is visible here. It resumes "
                          + "when you leave this network, or tap Resume."
                    : paused
                        ? "Resumes in " + formatCountdown(pauseLeft)
                          + " — your real IP is visible while paused."
                    : uiState == Logic.UiState.BLOCKED
                        ? "Internet is blocked on purpose so your real IP never "
                          + "leaks. Tap Reconnect, or Disconnect below to restore internet."
                    : uiState == Logic.UiState.CONNECTED
                        ? "Protected via " + shown.name
                          + (shown.country.isEmpty() ? "" : "  •  " + shown.country)
                    : uiState == Logic.UiState.RECONNECTING
                        ? "Connecting via " + shown.name
                          + " — not protected until it shows Connected."
                    : "Tap the ring to connect via " + shown.name
                      + (shown.country.isEmpty() ? "" : "  •  " + shown.country));
            // Last-session stats when not live (label says which it is)
            if (sessionSectionTitle != null && statDown != null) {
                if (up) sessionSectionTitle.setText("LIVE SESSION");
                else {
                    sessionSectionTitle.setText("LAST SESSION (RECORDED)");
                    List<Usage.Session> ss = new Usage(this).sessions();
                    if (ss.isEmpty()) {
                        statDown.setText("—"); statUp.setText("—");
                        statSession.setText("—");
                        if (ctl.lastError() == null) statHandshake.setText("—");
                    } else {
                        Usage.Session last = ss.get(ss.size() - 1);
                        statDown.setText(Logic.formatBytes(last.rx));
                        statUp.setText(Logic.formatBytes(last.tx));
                        long secs = Math.max(0, (last.endMs - last.startMs) / 1000);
                        statSession.setText(String.format(Locale.US, "%02d:%02d:%02d",
                                secs / 3600, (secs % 3600) / 60, secs % 60));
                        if (ctl.lastError() == null) statHandshake.setText("—");
                    }
                }
            }
            renderHomeActions();
            if (killToggle != null
                    && killToggle.isOn() != ctl.killSwitchSetting())
                killToggle.setOn(ctl.killSwitchSetting(), false);
            boolean revoked = prefs.getBoolean("kill_revoked", false);
            if (uiState == Logic.UiState.BLOCKED || revoked || warning) {
                killBanner.setVisibility(View.VISIBLE);
                killState.setText(warning
                        ? "Kill Switch warning: the VPN is down and traffic is "
                          + "NOT blocked, so your real IP may be visible right "
                          + "now. Tap Reconnect, or Disconnect to restore "
                          + "internet on purpose."
                        : uiState == Logic.UiState.BLOCKED
                        ? "Why is internet blocked? The VPN is down and Kill Switch "
                          + "is protecting you, so your real IP cannot leak. "
                          + "Choose Reconnect, or Disconnect to restore internet "
                          + "(your real IP will then be visible)."
                        : "Warning: another VPN/system removed the Kill Switch. "
                          + "Enable Block connections without VPN in Android settings.");
            } else killBanner.setVisibility(View.GONE);
            if (ctl.isAlwaysOn() && ctl.isLockdown()
                    && !Logic.guideDone(guideMask(), 11))
                setGuideDone(11, true);
            alwaysOnText.setText(killSwitchArmedText(false)
                    + "\nAndroid Always-on: " + (ctl.isAlwaysOn() ? "ON" : "OFF")
                    + "   •   Block without VPN: " + (ctl.isLockdown() ? "ON" : "OFF")
                    + "\nFor best protection keep both ON.");
            if (speedTip != null && shown != null) {
                boolean nearExists = false;
                for (ProfileStore.Profile pp : store.list())
                    if (Logic.countryRank(pp.country) <= 3) nearExists = true;
                boolean warn = Logic.farServerWarning(shown.country, nearExists);
                speedTip.setVisibility(warn ? View.VISIBLE : View.GONE);
                if (warn) speedTip.setText("Speed tip: " + shown.country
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
                    .append(selectMode).append(selectedIds)
                    .append(prefs.getInt("server_sort", 0));
            for (ProfileStore.Profile pp : store.list())
                sig.append('|').append(pp.id).append(pp.name).append(pp.country)
                   .append(pp.favourite).append(pp.inPool).append(pp.order)
                   .append(pp.tag).append(Logic.configValue(pp.conf, "Endpoint"))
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
        if (pauseBtn != null && tab == 3) {
            pauseBtn.setText(pauseButtonLabel());
            Logic.UiState st = ctl.uiState();
            boolean canPause = st == Logic.UiState.CONNECTED
                    || st == Logic.UiState.RECONNECTING || st == Logic.UiState.BLOCKED
                    || st == Logic.UiState.PAUSED;
            pauseBtn.setAlpha(canPause ? 1f : 0.45f);
        }
        ctl.notifyState();
    }

    private void renderHomeProfiles(ProfileStore.Profile active) {
        if (homeProfiles == null) return;
        // Rebuilding every chip on every refresh (watchdog tick) wasted
        // CPU/battery; rebuild only when the list/active actually changes.
        StringBuilder sig = new StringBuilder(active == null ? "-" : active.id);
        for (ProfileStore.Profile pp : store.list())
            sig.append('|').append(pp.id).append(pp.name).append(pp.country)
               .append(pp.favourite).append(pp.inPool).append(pp.order).append(pp.tag)
               .append(Logic.configValue(pp.conf, "Endpoint"));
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
        final int keepScroll = pageScrollView == null ? 0 : pageScrollView.getScrollY();
        visibleProfileIds.clear();
        renderBatchBar();
        profileList.removeAllViews();
        pingViews.clear();
        pingViewLists.clear();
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
                if (!visibleProfileIds.contains(rp.id)) visibleProfileIds.add(rp.id);
                profileList.addView(profileChip(rp,
                        active != null && active.id.equals(rp.id), true));
            }
            if (anyRecent) profileList.addView(tv("ALL SERVERS", 12, Ui.FAINT, true));
        }
        int shown = 0;
        for (ProfileStore.Profile p : ordered) {
            if (sortMode == 1 && !p.favourite) continue;
            if (!Logic.matchesSearch(p.name + " " + p.country + " " + p.tag, profileQuery)) continue;
            if (!visibleProfileIds.contains(p.id)) visibleProfileIds.add(p.id);
            profileList.addView(profileChip(p, active != null && active.id.equals(p.id), true));
            shown++;
        }
        if (shown == 0) profileList.addView(emptyState(sortMode == 1 ? "No favourites yet" : "No match",
                sortMode == 1 ? "Long-press a server and mark it favourite."
                : "No server matches your search. Clear the search to see all."));
        TextView hint = tv("Ping = TCP reachability to port 443 on the server "
                + "host from your current network (not a WireGuard UDP ping; "
                + "lower is better).", 12.5f, Ui.FAINT, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(dp(4), dp(10), dp(4), 0);
        profileList.addView(hint, lp);
        if (keepScroll > 0 && pageScrollView != null)
            pageScrollView.post(() -> pageScrollView.scrollTo(0, keepScroll));
        renderBatchBar(); // visible-count label now accurate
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

    /** Evaluate Wi-Fi rules right now after a trust/always change
     *  (the monitor service also re-evaluates, but its SSID de-dupe can
     *  skip a same-network rule change). Never fights timed pause or
     *  explicit Disconnect-restore. */
    private void evaluateWifiNow() {
        WifiMonitorService.sync(this);
        String ssid = WifiMonitorService.currentSsid(this);
        if (ssid == null) return;
        if (Logic.pauseRemainingMs(ctl.pauseUntilMs(),
                System.currentTimeMillis()) > 0) return;
        boolean desired = prefs.getBoolean("desired_connected", false);
        boolean explicitlyOff = (prefs.getBoolean("kill_suspended", false) && !desired)
                || ctl.autoSuppressed();
        boolean always = settings.alwaysSsids().contains(ssid);
        boolean trusted = !always && settings.trustedSsids().contains(ssid);
        if (trusted && (ctl.isTunnelUp() || ctl.isConnecting() || desired)) {
            ctl.pauseForTrustedWifi();
            toast("Trusted Wi-Fi — VPN paused here");
        } else if (!trusted && (always || settings.autoWifi())
                && !explicitlyOff && !ctl.isTunnelUp() && !ctl.isBlocked()) {
            ProfileStore.Profile ap = store.byId(store.activeId());
            if (ap != null && VpnService.prepare(this) == null) {
                toast(always ? "Always-protect Wi-Fi — connecting"
                        : "Untrusted Wi-Fi — connecting");
                connectProfile(ap);
            }
        } else if (!trusted && ctl.isTrustedPause() && desired && !explicitlyOff) {
            ctl.resumeNow();
            toast("No longer trusted — VPN resuming");
        }
        refresh();
    }
    private void refreshWifiStatus() {
        if (wifiStatus == null) return;
        String ssid = WifiMonitorService.currentSsid(this);
        Set<String> trusted = settings.trustedSsids();
        Set<String> always = settings.alwaysSsids();
        String cls = ssid == null ? ""
                : always.contains(ssid) ? " — always protect"
                : trusted.contains(ssid) ? " — trusted (VPN pauses here)"
                : " — untrusted";
        wifiStatus.setText("Current Wi-Fi: "
                + (ssid == null ? "(unknown / not on Wi-Fi)" : ssid + cls)
                + "\nTrusted (" + trusted.size() + "): "
                + (trusted.isEmpty() ? "(none)" : AppSettings.joinSsids(trusted))
                + "\nAlways protect (" + always.size() + "): "
                + (always.isEmpty() ? "(none)" : AppSettings.joinSsids(always)));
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
                    ui.post(() -> { if (polling && !lockPending) refresh(); });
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
                    case RECONNECT: {
                        ProfileStore.Profile ap = currentProfile();
                        if (ap != null && requestVpnConsent(VPN_CONNECT, ap.id)) {
                            toast("Allow the Android VPN permission to reconnect");
                            break;
                        }
                        toast("Reconnecting…");
                        if (ap != null) { store.setActive(ap.id); rememberRecent(ap.id); }
                        ctl.reconnectNow(); refresh(); break;
                    }
                    case RESUME: {
                        ProfileStore.Profile ap = store.byId(store.activeId());
                        if (ap != null && requestVpnConsent(VPN_CONNECT, ap.id)) {
                            toast("Allow the Android VPN permission to resume");
                            break;
                        }
                        if (ap != null) rememberRecent(ap.id);
                        ctl.resumeNow(); toast("Resuming VPN…"); refresh(); break;
                    }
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
        if (requestVpnConsent(VPN_CONNECT, active.id)) {
            toast("Allow the Android VPN permission to connect");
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
        if (notificationsBlocked()) {
            if (!prefs.getBoolean("notif_prompted", false))
                requestNotificationPermission(
                        "The live status notification (with its "
                        + "Disconnect \u2014 restore internet action)");
            else
                toast("Notifications blocked \u2014 the status/disconnect "
                        + "notification will not show. Allow them in "
                        + "Settings \u2192 Automation.");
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
        if (pingInFlight) { toast("Ping already running…"); return; }
        pingInFlight = true;
        toast("Pinging " + all.size() + " servers (TCP reachability)…");
        // Parallel: sequential pinging with timeouts took 20s+ for 4 servers.
        java.util.concurrent.ExecutorService pool =
                Executors.newFixedThreadPool(Math.max(1, Math.min(8, all.size())));
        java.util.concurrent.atomic.AtomicInteger left =
                new java.util.concurrent.atomic.AtomicInteger(all.size());
        for (ProfileStore.Profile p : all) pool.execute(() -> {
                long ms = pingProfile(p);
                savePing(p, ms);
                ui.post(() -> {
                    setPingViews(p.id, ms);
                    if (left.decrementAndGet() == 0) {
                        pingInFlight = false;
                        profileListSig = "";
                        refresh();
                    }
                });
        });
        pool.shutdown();
    }

    private void fastestServer(boolean fromHome) {
        if (fastestInFlight) { toast("Already finding the fastest server…"); return; }
        List<ProfileStore.Profile> all = new ArrayList<>();
        for (ProfileStore.Profile p : store.list()) if (p.inPool) all.add(p);
        if (all.isEmpty()) {
            toast(store.list().isEmpty() ? "Import a server profile first"
                    : "No server is in the auto pool — tick some in Servers → Select");
            selectTab(1);
            return;
        }
        fastestInFlight = true;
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
                ui.post(() -> setPingViews(p.id, ms));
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
            postUnlocked(() -> {
                fastestInFlight = false;
                if (isFinishing() || isDestroyed()) return;
                if (chosen == null) {
                    toast("No server replied — check your internet and try again");
                    return;
                }
                boolean same = chosen.id.equals(ctl.currentProfileId());
                store.setActive(chosen.id);
                rememberRecent(chosen.id);
                AppLog.log(this, "Fastest server: " + chosen.name
                        + " (" + (chosenMs < 0 ? "nearest by distance" : chosenMs + " ms") + ")");
                if (same && ctl.isTunnelUp()) {
                    toast("Already on the fastest server: " + chosen.name
                            + (chosenMs < 0 ? "" : " — " + chosenMs + " ms"));
                } else if (ctl.uiState() == Logic.UiState.PAUSED) {
                    toast("Fastest is " + chosen.name
                            + " — selected; VPN stays paused and will use it on resume");
                } else {
                    toast(chosenMs < 0
                            ? "No server replied to ping — using nearest: " + chosen.name
                            : "Fastest: " + chosen.name + " — " + chosenMs + " ms");
                    if (ctl.isTunnelUp() || ctl.isBlocked()
                            || ctl.uiState() == Logic.UiState.WARNING
                            || ctl.uiState() == Logic.UiState.RECONNECTING) {
                        toast("Switching to " + chosen.name + "…");
                        connectProfile(chosen);
                    }
                }
                if (fromHome) selectTab(0); else refresh();
            });
        });
    }

    // ---------------- import / profiles ----------------
    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req == REQ_LOCK) {
            lockPromptInFlight = false;
            if (result != RESULT_OK) { finish(); return; }
            lockPending = false;
            lastUnlockMs = System.currentTimeMillis();
            pausedAtMs = 0;
            suppressLockOnce = true;
            hideLockOverlay();
            refresh(); startPolling();
            if (dialogClosedByLock) {
                dialogClosedByLock = false;
                toast("A dialog was closed by the app lock for safety — "
                        + "open it again if you still need it");
            }
            if (pendingIntentTab != null) {
                applyIntentTab(pendingIntentTab); pendingIntentTab = null;
            }
            if (pendingKillTest) { pendingKillTest = false; applyKillTest(); }
            drainDeferredUnlockActions();
            if (deferredLaunchPrompts) runLaunchPrompts();
            if (pendingWhatsNew) {
                pendingWhatsNew = false;
                whatsNewQueuedOrShowing = true;
                ui.postDelayed(this::showWhatsNew, 600);
            }
            consumePendingShowUpdate();
            resumePendingInstall(true);
            if (pendingConnect) {
                pendingConnect = false;
                ui.postDelayed(this::onConnectTap, 300);
            }
            return;
        }
        if (prefs.getBoolean("app_lock", false) && !lockPending && lockDue())
            lockPending = true;
        if (lockPending) {
            // Returning from picker/consent/camera while the lock is due:
            // the result (import/connect) must not run behind/over the
            // lock. Queue the exact result, replay after unlock.
            final Intent data2 = data;
            runWhenUnlocked(() -> onActivityResult(req, result, data2));
            showLockOverlay(); maybeAppLock();
            return;
        }
        if (req == REQ_VPN) {
            int purpose = vpnPurpose;
            String pid = pendingProfileId;
            vpnPurpose = VPN_NONE; pendingProfileId = null;
            if (result == RESULT_OK) {
                if (purpose == VPN_KILL) {
                    // Arming only — never a surprise auto-connect.
                    ctl.setKillSwitch(true);
                    toast(killSwitchArmedText(true));
                } else if (purpose == VPN_TEST) {
                    toast("VPN permission allowed — reconnecting for the test");
                    ksStep4();
                } else if (purpose == VPN_CONNECT) {
                    ProfileStore.Profile ap = pid == null
                            ? store.byId(store.activeId()) : store.byId(pid);
                    if (ap != null) { toast("VPN permission allowed — connecting…"); doConnect(ap); }
                }
            } else {
                if (purpose == VPN_KILL) {
                    if (killToggle != null) killToggle.setOn(ctl.killSwitchSetting(), false);
                    toast("VPN permission denied — Kill Switch was NOT turned on");
                } else if (purpose == VPN_TEST) {
                    setKsResult("Step 4 stopped: VPN permission denied — "
                            + "the test cannot reconnect without it.", Ui.DANGER);
                    toast("VPN permission denied — test not reconnected");
                } else {
                    toast("VPN permission denied — VPN cannot connect or block traffic");
                }
            }
            refresh();
            return;
        }
        if (req == REQ_QR_CAM) {
            if (result == RESULT_OK && data != null && data.getExtras() != null
                    && data.getExtras().get("data") instanceof Bitmap) {
                decodeQrBitmap((Bitmap) data.getExtras().get("data"));
            } else if (result == RESULT_OK && qrCamUri != null) {
                decodeQr(qrCamUri);
            } else {
                deleteQrCamFile();
                toast("QR scan cancelled");
            }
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
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) throw new Exception("could not open file");
            java.io.ByteArrayOutputStream bos =
                    new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n, total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > MAX_IMPORT_CHARS)
                    throw new Exception("file too large (max 256 KB)");
                bos.write(buf, 0, n);
            }
            return bos.toString(StandardCharsets.UTF_8.name());
        }
    }

    private void readMultiple(List<Uri> allUris) {
        // Cap count up front: unlimited picks = unlimited reads/memory.
        importDropped = Math.max(0, allUris.size() - MAX_IMPORT_FILES);
        List<Uri> uris = allUris.size() > MAX_IMPORT_FILES
                ? new ArrayList<>(allUris.subList(0, MAX_IMPORT_FILES))
                : allUris;
        toast("Reading " + uris.size() + " file(s)…"
                + (importDropped > 0 ? " (" + importDropped
                        + " over the 50-file limit not read)" : ""));
        BG.execute(() -> {
            List<String[]> items = new ArrayList<>(); // filename, conf or null, error
            for (Uri uri : uris) {
                String name = displayName(uri);
                try { items.add(new String[]{name, readUriText(uri), null}); }
                catch (Exception e) {
                    items.add(new String[]{name, null, "could not read file"});
                }
            }
            postUnlocked(() -> { if (!isFinishing() && !isDestroyed()) multiImportPreview(items); });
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
            try {
                String text = readUriText(uri);
                postUnlocked(() -> { if (!isFinishing() && !isDestroyed()) cb.onText(text); });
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
                postUnlocked(() -> { if (!isFinishing() && !isDestroyed()) importConf(text); });
            } catch (Exception e) {
                ui.post(() -> toast("Could not read QR — use a clearer image or the .conf file"));
            } finally {
                if (bmp != null) bmp.recycle();
                deleteQrCamFile(); // cache photo never lingers / no gallery copy
            }
        });
    }
    private void deleteQrCamFile() {
        try { if (qrCamFile != null) qrCamFile.delete(); } catch (Exception ignored) { }
        qrCamFile = null; qrCamUri = null;
    }
    /** Camera thumbnail -> cacheDir temp file -> decode -> delete. The
     *  photo never enters the gallery (it holds a private key). */
    private void decodeQrBitmap(Bitmap bmp) {
        BG.execute(() -> {
            try {
                qrCamFile = new java.io.File(getCacheDir(),
                        "qr-scan-" + System.currentTimeMillis() + ".jpg");
                try (java.io.FileOutputStream out =
                        new java.io.FileOutputStream(qrCamFile)) {
                    bmp.compress(Bitmap.CompressFormat.JPEG, 95, out);
                }
                decodeQr(Uri.fromFile(qrCamFile));
            } catch (Exception e) {
                deleteQrCamFile();
                ui.post(() -> toast("Could not read QR — use QR image import instead"));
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
        if (text.length() > MAX_IMPORT_CHARS) {
            toast("Clipboard text is too large to be a config (max 256 KB)");
            return;
        }
        importConf(text.toString());
    }

    private void pasteDialog() {
        EditText input = styledInput("[Interface]\nPrivateKey = ...\n[Peer]\n...", "");
        input.setFilters(new android.text.InputFilter[]{
                new android.text.InputFilter.LengthFilter(MAX_IMPORT_CHARS)});
        input.setMinLines(8);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        LinearLayout box = dialogBox();
        box.addView(input);
        dialog().setTitle("Paste WireGuard config").setView(scrollable(box))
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

    /** After import while connected/blocked/paused: truthful choice —
     *  switch now, or keep the current tunnel and just select for later. */
    private void afterImport(ProfileStore.Profile p, boolean replacedCurrent) {
        setGuideDone(8, true);
        boolean busy = ctl.uiState() != Logic.UiState.OFF;
        boolean isCurrent = p.id.equals(ctl.currentProfileId());
        if (!busy) {
            store.setActive(p.id);
            toast("Profile added — tap the ring to connect");
            selectTab(0);
            return;
        }
        if (isCurrent && replacedCurrent) {
            dialog().setTitle("Profile replaced")
                    .setMessage("The running tunnel still uses the old config. "
                            + "Reconnect to apply the new one?")
                    .setPositiveButton("Reconnect now", (d, w) -> connectProfile(p))
                    .setNegativeButton("Later", (d, w) -> refresh()).show();
            return;
        }
        ProfileStore.Profile cur = store.byId(ctl.currentProfileId());
        dialog().setTitle("Profile added")
                .setMessage("You are currently "
                        + stateLabel(ctl.uiState()).toLowerCase(Locale.US)
                        + (cur == null ? "" : " via " + cur.name)
                        + ". Switch to " + p.name + " now, or keep the "
                        + "current connection and use " + p.name + " next time?")
                .setPositiveButton("Switch now", (d, w) -> connectProfile(p))
                .setNegativeButton("Keep current", (d, w) -> {
                    store.setActive(p.id);
                    toast("Kept current connection — " + p.name
                            + " is selected for next connect");
                    refresh();
                }).show();
    }

    /** Import preview: auto-detected server/country shown before saving. */
    private void importConf(String conf, String filename) {
        if (conf == null || conf.length() > MAX_IMPORT_CHARS) {
            toast("Config too large (max 256 KB) — not imported");
            return;
        }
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
        AlertDialog.Builder b = dialog().setTitle("Import server").setView(scrollable(box))
                .setPositiveButton(dup == null ? "Save" : "Keep both", (d, w) -> {
                    try {
                        String nm = nameIn.getText().toString().trim();
                        ProfileStore.Profile p = store.add(
                                nm.isEmpty() ? Logic.profileNameFor(deviceId(), det, filename) : nm,
                                chosenCountry[0], conf);
                        AppLog.log(this, "Imported " + p.name
                                + (det.known() ? " (detected " + det.country + ")" : " (unknown server)"));
                        afterImport(p, false);
                    } catch (Exception e) { toast("Save failed: " + e.getMessage()); }
                })
                .setNegativeButton("Cancel", null);
        if (dup != null) b.setNeutralButton("Replace existing", (d, w) -> {
            try {
                String nm = nameIn.getText().toString().trim();
                if (!nm.isEmpty()) dup.name = nm; // empty keeps existing name
                dup.country = chosenCountry[0];
                dup.conf = conf;
                store.save(dup);
                toast("Replaced \"" + dup.name + "\"");
                afterImport(dup, true);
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
    private void multiImportPreview(List<String[]> allItems) {
        if (allItems.size() > MAX_IMPORT_FILES)
            importDropped += allItems.size() - MAX_IMPORT_FILES;
        final List<String[]> items = allItems.size() > MAX_IMPORT_FILES
                ? new ArrayList<>(allItems.subList(0, MAX_IMPORT_FILES))
                : allItems;
        if (items.size() == 1 && items.get(0)[1] != null) {
            importConf(items.get(0)[1], items.get(0)[0]);
            return;
        }
        java.util.Set<String> batchKeys = new java.util.HashSet<>();
        List<Logic.Detected> dets = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        List<String> countries = new ArrayList<>();
        boolean[] checked = new boolean[items.size()];
        for (int i = 0; i < items.size(); i++) {
            String name = items.get(i)[0], conf = items.get(i)[1], err = items.get(i)[2];
            Logic.Detected det = conf == null ? new Logic.Detected()
                    : Logic.detectServer(conf, name);
            dets.add(det);
            countries.add(det.country);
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
            if (problem == null && dup != null)
                problem = "already saved as \"" + dup.name + "\"";
            errors.add(problem);
            checked[i] = problem == null;
        }
        LinearLayout box = dialogBox();
        if (importDropped > 0) {
            box.addView(tv("⚠ Only the first " + MAX_IMPORT_FILES
                    + " files are shown; " + importDropped
                    + " over the limit were not read. Import the rest "
                    + "in a second batch.", 13.5f, Ui.AMBER, true));
            importDropped = 0;
        }
        if (zipTruncated > 0) {
            box.addView(tv("⚠ This ZIP had more than 50 .conf files — only "
                    + "the first 50 are shown; " + zipTruncated
                    + " were not read. Import the rest in a second ZIP.",
                    13.5f, Ui.AMBER, true));
            zipTruncated = 0;
        }
        for (int i = 0; i < items.size(); i++) {
            final int idx = i;
            String name = items.get(i)[0];
            Logic.Detected det = dets.get(i);
            String problem = errors.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(6), 0, dp(6));
            CheckBox tick = new CheckBox(this);
            tick.setChecked(checked[i]);
            tick.setEnabled(problem == null); // invalid/duplicate cannot tick
            tick.setContentDescription(name);
            tick.setOnCheckedChangeListener((b, on) -> checked[idx] = on);
            row.addView(tick);
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.addView(tv((det.known() ? det.country
                            + (det.serverLabel.isEmpty() ? "" : " · " + det.serverLabel)
                            : "Unknown server") + "\n" + name
                    + (det.endpoint.isEmpty() ? "" : "  •  " + det.endpoint)
                    + (problem != null ? "\n✗ " + problem : ""),
                    14, problem != null ? Ui.DANGER : Ui.TEXT, false));
            if (!det.known() && problem == null) {
                TextView pick = tv("Country: Unknown — tap to choose",
                        13.5f, Ui.ACCENT, true);
                pick.setPadding(0, dp(6), 0, dp(6));
                pick.setClickable(true);
                pick.setOnClickListener(v -> pickCountry(c -> {
                    countries.set(idx, c);
                    pick.setText("Country: " + c + " — tap to change");
                }));
                texts.addView(pick);
            }
            row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
            box.addView(row);
        }
        dialog().setTitle("Import " + items.size() + " files — tick servers to add")
                .setView(scrollable(box))
                .setPositiveButton("Import ticked", (d, w) -> {
                    int imported = 0, skipped = 0, failed = 0;
                    StringBuilder summary = new StringBuilder();
                    ProfileStore.Profile last = null;
                    for (int i = 0; i < items.size(); i++) {
                        String name = items.get(i)[0], conf = items.get(i)[1];
                        if (!checked[i] || errors.get(i) != null) {
                            if (errors.get(i) != null && checked[i]) failed++;
                            else skipped++;
                            summary.append("• ").append(name).append(" — skipped")
                                    .append(errors.get(i) != null
                                            ? " (" + errors.get(i) + ")" : "").append("\n");
                            continue;
                        }
                        try {
                            Logic.Detected det = dets.get(i);
                            String nm = Logic.profileNameFor(deviceId(), det, name);
                            last = store.add(nm, countries.get(i), conf);
                            imported++;
                            summary.append("✓ ").append(nm)
                                    .append(" (").append(name).append(")\n");
                        } catch (Exception e) {
                            failed++;
                            summary.append("✗ ").append(name)
                                    .append(" — save failed\n");
                        }
                    }
                    if (imported > 0) setGuideDone(8, true);
                    boolean busy = ctl.uiState() != Logic.UiState.OFF;
                    if (last != null && !busy
                            && store.byId(store.activeId()) == null)
                        store.setActive(last.id);
                    if (busy && imported > 0)
                        summary.append("\nCurrent connection kept — imported "
                                + "servers are ready for next connect.");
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

    /** Delete profiles truthfully: active/current deletion disconnects
     *  and restores first (backend), then next server is auto-selected. */
    private void deleteProfiles(List<ProfileStore.Profile> sel) {
        boolean wasActive = false;
        for (ProfileStore.Profile p : sel)
            if (p.id.equals(store.activeId())
                    || p.id.equals(ctl.currentProfileId())) wasActive = true;
        int deleted = 0;
        for (ProfileStore.Profile p : sel) if (ctl.deleteProfile(p)) deleted++;
        selectedIds.clear();
        List<ProfileStore.Profile> rest = store.list();
        if (wasActive && !rest.isEmpty()) {
            store.setActive(rest.get(0).id);
            toast(deleted + " deleted — " + rest.get(0).name
                    + " selected next (not connected)");
        } else {
            toast(deleted + " deleted");
        }
        profileListSig = ""; homeProfilesSig = "";
        refresh();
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
            boolean activeIn = false;
            for (ProfileStore.Profile p : sel)
                if (p.id.equals(store.activeId())
                        || p.id.equals(ctl.currentProfileId())) activeIn = true;
            dialog().setTitle("Delete " + sel.size() + " servers?")
                    .setMessage("Ticked profiles will be deleted from this phone."
                            + (activeIn ? "\n\nThe active/connected server is "
                                + "included: the VPN will disconnect and "
                                + "internet will be restored first, then the "
                                + "next server is selected (not connected)." : ""))
                    .setPositiveButton("Delete", (d, w) -> deleteProfiles(sel))
                    .setNegativeButton("Cancel", null).show();
        });
        del.setTextColor(Ui.DANGER);
        r2.removeView(del); r2.addView(del, weight(1f, 10));
        boolean allVisible = !visibleProfileIds.isEmpty()
                && selectedIds.containsAll(visibleProfileIds);
        TextView all = pillButton(card, allVisible
                ? "Deselect visible (" + visibleProfileIds.size() + ")"
                : "Select all visible (" + visibleProfileIds.size() + ")", false, v -> {
            if (selectedIds.containsAll(visibleProfileIds)
                    && !visibleProfileIds.isEmpty())
                selectedIds.removeAll(visibleProfileIds);
            else selectedIds.addAll(visibleProfileIds);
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
                if (ctl.uiState() == Logic.UiState.PAUSED
                        && !p.id.equals(ctl.currentProfileId())) {
                    store.setActive(p.id); rememberRecent(p.id);
                    toast(p.name + " selected — VPN stays paused and "
                            + "will use it on resume");
                    refresh();
                } else if ((ctl.isTunnelUp() || ctl.isBlocked()
                        || ctl.uiState() == Logic.UiState.WARNING
                        || ctl.uiState() == Logic.UiState.RECONNECTING)
                        && !p.id.equals(ctl.currentProfileId())) connectProfile(p);
                else { store.setActive(p.id); rememberRecent(p.id); refresh(); }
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
            else {
                boolean active = p.id.equals(store.activeId())
                        || p.id.equals(ctl.currentProfileId());
                boolean busy = ctl.uiState() != Logic.UiState.OFF;
                dialog().setTitle("Delete profile?")
                    .setMessage(p.name + " profile will be deleted."
                            + (active && busy ? "\n\nThis is the active/"
                                + "connected server: the VPN will disconnect "
                                + "and internet will be restored first, then "
                                + "the next server is selected (not connected)."
                                : active ? "\n\nThe next server will be "
                                + "selected automatically." : ""))
                    .setPositiveButton("Delete", (dd, w) ->
                            deleteProfiles(java.util.Collections.singletonList(p)))
                    .setNegativeButton("Cancel", null).show();
            }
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
                        ClipData clip = ClipData.newPlainText(
                                "WireGuard config (contains private key)", p.conf);
                        if (Build.VERSION.SDK_INT >= 33) {
                            android.os.PersistableBundle extras =
                                    new android.os.PersistableBundle();
                            extras.putBoolean(
                                    "android.content.extra.IS_SENSITIVE", true);
                            clip.getDescription().setExtras(extras);
                        }
                        cm.setPrimaryClip(clip);
                        toast("Config copied (marked sensitive) — paste it, then "
                                + "clear your clipboard; auto-clear in 60s "
                                + "only while this app stays open");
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
        dialog().setTitle("Rename / country").setView(scrollable(box))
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
            List<String> names = new ArrayList<>(), pkgs = new ArrayList<>();
            // Launcher apps PLUS every other app Android lets us see
            // (non-launcher apps were silently dropped before, and
            // saving then erased them from the profile).
            Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            for (ResolveInfo ri : pm.queryIntentActivities(main, 0)) {
                String pkg = ri.activityInfo.packageName;
                if (pkg.equals(getPackageName()) || pkgs.contains(pkg)) continue;
                pkgs.add(pkg);
                names.add(ri.loadLabel(pm).toString());
            }
            try {
                for (android.content.pm.ApplicationInfo ai
                        : pm.getInstalledApplications(0)) {
                    String pkg = ai.packageName;
                    if (pkg == null || pkg.equals(getPackageName())
                            || pkgs.contains(pkg)) continue;
                    pkgs.add(pkg);
                    CharSequence label = ai.loadLabel(pm);
                    names.add(label == null ? pkg : label.toString());
                }
            } catch (Exception ignored) { }
            // Existing split choices Android will not show us (package
            // visibility) are kept as rows, ticked, never dropped on save.
            List<String> existing0 = inverse ? Logic.includedApps(p.conf)
                    : Logic.excludedApps(p.conf);
            int hiddenKept = 0;
            for (String pkg : existing0) {
                if (pkg == null || pkg.isEmpty() || pkgs.contains(pkg))
                    continue;
                pkgs.add(pkg);
                names.add(pkg + " (kept — not visible in app list)");
                hiddenKept++;
            }
            final int hiddenKeptFinal = hiddenKept;
            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < names.size(); i++) order.add(i);
            final List<String> names0 = names;
            order.sort((a, b) -> names0.get(a).compareToIgnoreCase(names0.get(b)));
            List<String> sNames = new ArrayList<>(), sPkgs = new ArrayList<>();
            for (int i : order) { sNames.add(names.get(i)); sPkgs.add(pkgs.get(i)); }
            names.clear(); names.addAll(sNames); pkgs.clear(); pkgs.addAll(sPkgs);
            List<String> existing = inverse ? Logic.includedApps(p.conf)
                    : Logic.excludedApps(p.conf);
            boolean[] checked = new boolean[pkgs.size()];
            for (int i = 0; i < pkgs.size(); i++) checked[i] = existing.contains(pkgs.get(i));
            postUnlocked(() -> {
                if (isFinishing() || isDestroyed()) return;
                LinearLayout box = dialogBox();
                box.addView(tv((inverse
                        ? "Only ticked apps use the VPN; everything else bypasses it."
                        : "Ticked apps bypass the VPN; everything else is protected.")
                        + (hiddenKeptFinal > 0
                                ? "\n" + hiddenKeptFinal + " saved app(s) are "
                                        + "not visible to the app list "
                                        + "(Android package visibility) — "
                                        + "kept ticked at the end, untick to remove."
                                : "\nAndroid may hide some apps from this "
                                        + "list; saved choices are always kept."),
                        13.5f, Ui.MUTED, false));
                EditText search = styledInput("Search apps (name or package)", "");
                search.setSingleLine(true);
                box.addView(search);
                LinearLayout listBox = new LinearLayout(this);
                listBox.setOrientation(LinearLayout.VERTICAL);
                box.addView(listBox);
                Runnable render = () -> {
                    listBox.removeAllViews();
                    String q = search.getText().toString().trim()
                            .toLowerCase(Locale.US);
                    int shown = 0;
                    for (int i = 0; i < pkgs.size(); i++) {
                        if (!q.isEmpty() && !names.get(i).toLowerCase(Locale.US).contains(q)
                                && !pkgs.get(i).toLowerCase(Locale.US).contains(q))
                            continue;
                        final int idx = i;
                        LinearLayout row = new LinearLayout(this);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setMinimumHeight(dp(52));
                        CheckBox tick = new CheckBox(this);
                        tick.setChecked(checked[idx]);
                        tick.setContentDescription(names.get(idx));
                        tick.setOnCheckedChangeListener((b, on) -> checked[idx] = on);
                        row.addView(tick);
                        LinearLayout texts = new LinearLayout(this);
                        texts.setOrientation(LinearLayout.VERTICAL);
                        texts.addView(tv(names.get(idx), 15, Ui.TEXT, true));
                        texts.addView(tv(pkgs.get(idx), 12, Ui.FAINT, false));
                        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
                        row.setClickable(true);
                        row.setOnClickListener(v -> tick.setChecked(!tick.isChecked()));
                        listBox.addView(row);
                        shown++;
                    }
                    if (shown == 0)
                        listBox.addView(tv("No app matches your search.",
                                14, Ui.MUTED, false));
                };
                search.addTextChangedListener(new android.text.TextWatcher() {
                    public void beforeTextChanged(CharSequence c,int a,int b,int d){}
                    public void onTextChanged(CharSequence c,int a,int b,int d){ render.run(); }
                    public void afterTextChanged(android.text.Editable e){}
                });
                render.run();
                Runnable save = () -> {
                    List<String> sel = new ArrayList<>();
                    for (int i = 0; i < pkgs.size(); i++)
                        if (checked[i]) sel.add(pkgs.get(i));
                    p.conf = inverse ? Logic.withIncludedApps(p.conf, sel)
                            : Logic.withExcludedApps(p.conf, sel);
                    try {
                        Config.parse(new ByteArrayInputStream(
                                p.conf.getBytes(StandardCharsets.UTF_8)));
                        store.save(p);
                        boolean current = p.id.equals(ctl.currentProfileId())
                                && (ctl.isTunnelUp() || ctl.isBlocked());
                        if (current) {
                            dialog().setTitle("Split tunnel saved")
                                    .setMessage(sel.size() + (inverse
                                            ? " apps will use the VPN."
                                            : " apps excluded from VPN.")
                                            + "\n\nThe running tunnel still uses "
                                            + "the old list. Reconnect to apply?")
                                    .setPositiveButton("Reconnect now",
                                            (d, w) -> connectProfile(p))
                                    .setNegativeButton("Later",
                                            (d, w) -> refresh()).show();
                        } else {
                            toast(sel.size() + (inverse
                                    ? " apps will use the VPN, others bypass. "
                                    : " apps excluded from VPN. ")
                                    + "Applies from the next connection.");
                            refresh();
                        }
                    } catch (Exception e) { toast("Save failed: " + e.getMessage()); }
                };
                AlertDialog dlg = dialog().setTitle(inverse
                                ? "Only these apps use the VPN"
                                : "Apps that bypass the VPN")
                        .setView(scrollable(box))
                        .setPositiveButton("Save", null)
                        .setNegativeButton("Cancel", null).create();
                dlg.setOnShowListener(d -> dlg.getButton(AlertDialog.BUTTON_POSITIVE)
                        .setOnClickListener(v -> {
                            int count = 0;
                            for (boolean c : checked) if (c) count++;
                            if (inverse && count == 0) {
                                dialog().setTitle("No apps chosen")
                                        .setMessage("With an empty list, NO app "
                                                + "will use the VPN — you would "
                                                + "not be protected at all. "
                                                + "Save anyway, or go back and "
                                                + "tick at least one app?")
                                        .setPositiveButton("Save anyway — no protection",
                                                (dd, w) -> { dlg.dismiss(); save.run(); })
                                        .setNegativeButton("Go back", null).show();
                            } else if (!inverse && count == pkgs.size() && count > 0) {
                                dialog().setTitle("All apps excluded")
                                        .setMessage("Every app would bypass the "
                                                + "VPN — you would not be "
                                                + "protected. Save anyway?")
                                        .setPositiveButton("Save anyway",
                                                (dd, w) -> { dlg.dismiss(); save.run(); })
                                        .setNegativeButton("Go back", null).show();
                            } else { dlg.dismiss(); save.run(); }
                        }));
                showTracked(dlg);
            });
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
        if (lockPending) { runWhenUnlocked(() -> openUrl(url)); return; }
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
        if (lockPending) { runWhenUnlocked(() -> playGuideVideo(res, title)); return; }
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
    private void setUnderlyingBgPaused(boolean paused) {
        if (rootFrame != null && rootFrame.getChildCount() > 0
                && rootFrame.getChildAt(0) instanceof Ui.BgView)
            ((Ui.BgView) rootFrame.getChildAt(0)).setPaused(paused);
    }
    private void showSubScreen(String kind) {
        if (lockPending && !buildingShell) {
            runWhenUnlocked(() -> showSubScreen(kind)); return;
        }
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
        back.setOnClickListener(v -> { haptic(v); Ui.pressFeedback(v); hideSubScreen(); });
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
        setUnderlyingBgPaused(true);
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
        Ui.animateExit(overlay, Logic.MOTION_EXIT_MS, () -> {
            if (rootFrame != null) rootFrame.removeView(overlay);
            setUnderlyingBgPaused(false);
            if (!lockPending && mainCol != null && subOverlay == null
                    && guideOverlay == null)
                mainCol.setVisibility(View.VISIBLE);
        });
        // Entry labels (Animation/Appearance names) refresh on return.
        if (tab == 3) rebuildCurrentTabKeepingScroll();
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
            // Effective values for EVERY key, even ones never touched
            // (absent pref = default, and the preset must capture it).
            org.json.JSONObject o = new org.json.JSONObject();
            o.put("theme", Math.max(0, Math.min(2, prefs.getInt("theme", 0))));
            o.put("anim_style", settings.animStyle());
            o.put("anim_speed", settings.animSpeed());
            o.put("anim_stagger", settings.animStagger());
            o.put("ui_style", settings.uiStyle());
            o.put("accent_custom", settings.accentCustom());
            o.put("corner_radius", settings.cornerRadius());
            o.put("glass_opacity", settings.glassOpacity());
            o.put("font_scale", settings.fontScale());
            o.put("density", settings.density());
            o.put("drift_speed", settings.driftSpeed());
            o.put("press_effect", settings.pressEffect());
            o.put("haptic_strength", settings.hapticStrength());
            o.put("haptics", settings.haptics());
            o.put("custom_duration", settings.customDuration());
            o.put("custom_overshoot", settings.customOvershoot());
            o.put("custom_stagger_ms", settings.customStaggerMs());
            o.put("custom_direction", settings.customDirection());
            o.put("custom_bg", settings.customBg());
            o.put("custom_surface", settings.customSurface());
            o.put("custom_text", settings.customText());
            prefs.edit().putString("my_preset", o.toString()).apply();
            toast("My preset saved — animation + appearance together");
        } catch (Exception e) { toast("Preset save failed"); }
    }
    private int clampPresetInt(String k, int v) {
        switch (k) {
            case "theme": return Math.max(0, Math.min(2, v));
            case "anim_style": return Logic.clampAnimStyle(v);
            case "ui_style": return Logic.clampUiStyle(v);
            case "anim_speed": case "drift_speed": case "haptic_strength":
                return Math.max(0, Math.min(2, v));
            case "corner_radius": case "font_scale": case "press_effect":
                return Math.max(0, Math.min(3, v));
            case "density": return Math.max(0, Math.min(1, v));
            case "glass_opacity": return v < 0 ? -1 : Math.max(60, Math.min(255, v));
            case "custom_duration": return Logic.clampCustom(v, 50, 200);
            case "custom_overshoot": return Logic.clampCustom(v, 0, 200);
            case "custom_stagger_ms": return Logic.clampCustom(v, 0, 200);
            case "custom_direction": return Logic.clampCustom(v, 0, 4);
            default: return v; // colours: any ARGB
        }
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
                    else if (v instanceof Number)
                        e.putInt(k, clampPresetInt(k, ((Number) v).intValue()));
                }
                e.apply();
                Ui.reloadMotion(this);
                toast("My preset applied");
                applyAppearanceInPlace();
            } catch (Exception ex) { toast("Preset could not apply"); }
        });
    }
    private void presetRows(LinearLayout parent) {
        parent.addView(tv("My preset — one shared preset, also on the "
                + ("animation".equals(subKind) ? "Appearance" : "Animation")
                + " screen (same preset, cross-linked).", 13, Ui.MUTED, false));
        pillButton(parent, "Save my preset (animation + appearance)", true,
                v -> savePreset());
        pillButton(parent, "Apply my preset", false, v -> applyPreset());
    }
    /** Collapsible preview header shared by Animation/Appearance. */
    private LinearLayout previewCard(LinearLayout previewBox, String label) {
        final boolean animScreen = "animation".equals(subKind);
        boolean previewCollapsed = animScreen ? previewCollapsedAnim : previewCollapsedAppear;
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        TextView toggle = tv((previewCollapsed ? "Show preview ▸  " : "Hide preview ▾  ")
                + label, 13.5f, Ui.ACCENT, true);
        toggle.setPadding(dp(4), dp(8), dp(4), dp(2));
        toggle.setClickable(true);
        toggle.setMinimumHeight(dp(48));
        toggle.setContentDescription((previewCollapsed ? "Show" : "Hide") + " preview");
        Ui.addRipple(toggle, 12);
        wrap.addView(toggle);
        LinearLayout preview = card(wrap);
        preview.setVisibility(previewCollapsed ? View.GONE : View.VISIBLE);
        toggle.setOnClickListener(v -> {
            haptic(v); Ui.pressFeedback(v);
            if (animScreen) previewCollapsedAnim = !previewCollapsedAnim;
            else previewCollapsedAppear = !previewCollapsedAppear;
            boolean nowCollapsed = animScreen ? previewCollapsedAnim : previewCollapsedAppear;
            preview.setVisibility(nowCollapsed ? View.GONE : View.VISIBLE);
            toggle.setText((nowCollapsed ? "Show preview ▸  " : "Hide preview ▾  ")
                    + label);
        });
        previewBox.addView(wrap);
        return preview;
    }
    private void colourPicker(String title, String key, int current) {
        // Pending value only: prefs are written on Apply/Style-default,
        // never while sliding — Cancel (or lock/kill mid-picker) truly
        // leaves the saved colour untouched.
        final int[] pending = {current};
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(10), dp(18), dp(8));
        TextView sample = tv(title + " — preview", 15, Ui.TEXT, true);
        sample.setGravity(Gravity.CENTER);
        sample.setPadding(dp(12), dp(16), dp(12), dp(16));
        box.addView(sample, new LinearLayout.LayoutParams(-1, -2));
        float[] hsv = {160f, 0.6f, 0.5f};
        if (current != 0) android.graphics.Color.colorToHSV(current, hsv);
        TextView warn = tv("", 13, Ui.AMBER, true);
        Runnable paint = () -> {
            int c = pending[0];
            int bg = c != 0 ? c : Ui.CARD2;
            sample.setBackground(Ui.rounded(this, bg, 14));
            sample.setTextColor(Logic.onAccentFor(bg));
            // Contrast guard: text on this colour must stay readable.
            int against = "custom_text".equals(key) ? Ui.BG : Ui.TEXT;
            double ratio = c == 0 ? 99 : Logic.contrastRatio(c, against);
            warn.setText(ratio < 3.0
                    ? "⚠ Low contrast (" + String.format(Locale.US, "%.1f", ratio)
                            + ":1) — text may be hard to read. "
                            + "Style default below resets it any time."
                    : ratio < 4.5
                    ? "Contrast " + String.format(Locale.US, "%.1f", ratio)
                            + ":1 — readable for large text, weak for small text."
                    : "");
            warn.setVisibility(ratio < 4.5 ? View.VISIBLE : View.GONE);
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
                    pending[0] = Logic.hsvToArgb(hsv[0], hsv[1], hsv[2]);
                    paint.run();
                }
                @Override public void onStartTrackingTouch(SeekBar sb) { }
                @Override public void onStopTrackingTouch(SeekBar sb) { }
            });
            box.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        }
        box.addView(warn);
        AlertDialog d = dialog().setTitle(title).setView(scrollable(box))
                .setPositiveButton("Apply everywhere", null)
                .setNeutralButton("Style default", (dd, w) -> {
                    prefs.edit().putInt(key, 0).apply(); applyAppearanceInPlace();
                })
                .setNegativeButton("Cancel", null).create();
        d.setOnShowListener(dd -> d.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    int c = pending[0];
                    int against = "custom_text".equals(key) ? Ui.BG : Ui.TEXT;
                    if (c != 0 && Logic.contrastRatio(c, against) < 2.0) {
                        toast("Too low contrast — text would be unreadable. "
                                + "Adjust it, or use Style default to reset.");
                        return; // guard: dialog stays open, reset reachable
                    }
                    prefs.edit().putInt(key, pending[0]).apply();
                    d.dismiss();
                    applyAppearanceInPlace();
                }));
        showTracked(d);
        paint.run();
    }

    private void buildAnimationScreen(LinearLayout root, LinearLayout previewBox) {
        LinearLayout preview = previewCard(previewBox, "animation preview (not buttons)");
        preview.setGravity(Gravity.CENTER_HORIZONTAL);
        preview.setPadding(dp(14), dp(10), dp(14), dp(10));
        Ui.LogoView pvLogo = new Ui.LogoView(this);
        preview.addView(pvLogo, new LinearLayout.LayoutParams(dp(44), dp(44)));
        LinearLayout[] pvCards = new LinearLayout[3];
        for (int i = 0; i < 3; i++) {
            pvCards[i] = new LinearLayout(this);
            pvCards[i].setOrientation(LinearLayout.HORIZONTAL);
            pvCards[i].setGravity(Gravity.CENTER_VERTICAL);
            pvCards[i].setBackground(Ui.glassCard(this));
            pvCards[i].setPadding(dp(10), dp(7), dp(10), dp(7));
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
                                ? Math.round(settings.customStaggerMs() * (i + 1)
                                        * Logic.animSpeedFactor(settings.animSpeed()))
                                : 0, 1);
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
            // Custom animation values reset too — no leftovers.
            settings.setCustomDuration(100); settings.setCustomOvershoot(100);
            settings.setCustomStaggerMs(45); settings.setCustomDirection(0);
            settings.setHaptics(true); settings.setHapticStrength(1);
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
        LinearLayout preview = previewCard(previewBox, "appearance preview (not buttons)");
        preview.setPadding(dp(14), dp(10), dp(14), dp(10));
        preview.addView(tv("Aegis VPN — preview", 16, Ui.TEXT, true));
        preview.addView(tv("Connected · Singapore · 42 ms", 13, Ui.MUTED, false));
        TextView pvBtn = tv("Pause VPN (preview)", 15, Ui.ON_ACCENT, true);
        pvBtn.setClickable(false);
        pvBtn.setGravity(Gravity.CENTER);
        pvBtn.setPadding(dp(12), dp(12), dp(12), dp(12));
        pvBtn.setBackground(Ui.gradientPill(this, Ui.ACCENT2, Ui.ACCENT, 14));
        LinearLayout.LayoutParams pvLp = new LinearLayout.LayoutParams(-1, -2);
        pvLp.setMargins(0, dp(10), 0, 0);
        preview.addView(pvBtn, pvLp);
        if (Ui.animOn(this)) Ui.animateEnter(preview, Logic.MOTION_ENTER_MS, 0, 1);
        sectionTitle(root, "COLOUR & UI STYLE");
        LinearLayout look = card(root);
        String[] themes = {"System (follow phone)", "Dark", "Light"};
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
        pillButton(colours, "Reset custom colours", false, v -> safeAppearance(() -> {
            settings.setCustomBg(0); settings.setCustomSurface(0);
            settings.setCustomText(0); settings.setAccentCustom(0);
            toast("Custom colours reset — style defaults");
            applyAppearanceInPlace();
        }));
        divider(colours);
        presetRows(colours);
        // Reset is LAST on the screen, after every option it resets.
        sectionTitle(root, "RESET");
        LinearLayout resetCard = card(root);
        pillButton(resetCard, "Reset appearance — Aegis default", false,
                v -> safeAppearance(() -> {
                    resetAppearanceFull(false);
                    toast("Appearance reset — Aegis");
                    applyAppearanceInPlace();
                }));
    }

    private void showGuide() {
        if (lockPending) { runWhenUnlocked(this::showGuide); return; }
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
        back.setOnClickListener(v -> { haptic(v); Ui.pressFeedback(v); hideGuide(); });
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
        setUnderlyingBgPaused(true);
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
            if (rootFrame != null) rootFrame.removeView(overlay);
            setUnderlyingBgPaused(false);
            if (!lockPending && mainCol != null && guideOverlay == null
                    && subOverlay == null)
                mainCol.setVisibility(View.VISIBLE);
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
                toast("After creating/signing in, tap the step number to tick it");
                break;
            case 1:
                openUrl("https://account.protonvpn.com/downloads");
                toast("After opening WireGuard configuration, tap the step number to tick it");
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
                toast("Name the config " + deviceId() + ", then tap the step number to tick it");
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
                toast("After disconnecting other VPNs, tap the step number to tick it");
                break;
            case 8:
                hideGuide();
                selectTab(1);
                pickFiles(); // ticked automatically only after a real import
                break;
            case 9:
                hideGuide();
                selectTab(0);
                if (ctl.isTunnelUp()) checkIp(); // ticks on verified VPN IP
                else { onConnectTap(); toast("Connect, then Check my IP — the step ticks when the VPN IP is verified"); }
                break;
            case 10:
                hideGuide();
                selectTab(2);
                toast("Kill Switch Test is at the top — the step ticks only when it shows BLOCKED");
                break;
            case 11:
                try { startActivity(new Intent(Settings.ACTION_VPN_SETTINGS)); }
                catch (Exception e) { toast("Could not open settings: " + e.getMessage()); }
                toast("Turn Always-on + Block ON — the step ticks itself when both are on");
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
    private void setKsResult(String text, int color) {
        storedKs = text; storedKsColor = color;
        if (ksResult != null) { ksResult.setText(text); ksResult.setTextColor(color); }
    }
    private boolean isSplitConfig(ProfileStore.Profile p) {
        if (p == null) return false;
        String allowed = Logic.configValue(p.conf, "AllowedIPs");
        return (allowed != null && !allowed.contains("0.0.0.0/0"))
                || Logic.configValue(p.conf, "ExcludedApplications") != null
                || Logic.configValue(p.conf, "IncludedApplications") != null;
    }
    /** End-state honesty for IP/leak/speed: a result measured across a
     *  state/profile change must not be labelled with the end state. */
    private String changedDuringNote(Logic.UiState start, String startProfileId) {
        Logic.UiState now = ctl.uiState();
        String nowId = ctl.currentProfileId();
        boolean changed = now != start
                || (startProfileId == null ? nowId != null
                        : !startProfileId.equals(nowId));
        return changed
                ? "\n⚠ VPN state changed during this check ("
                        + stateLabel(start) + " → " + stateLabel(now)
                        + ") — this result may be from before the change. "
                        + "Run it again for a current answer."
                : "";
    }
    private void checkIp() {
        if (ipInFlight) { toast("IP check already running…"); return; }
        ipInFlight = true;
        final int gen = ++ipGen;
        final Logic.UiState state = ctl.uiState();
        final String startProfileId = ctl.currentProfileId();
        if (ipValue != null) {
            ipValue.setText("Checking…");
            ipSub.setText(Logic.ipStateLabel(state, true));
        }
        BG.execute(() -> {
            NetCheck.IpInfo info = NetCheck.publicIp();
            postUnlocked(() -> {
                if (gen != ipGen) return;
                ipInFlight = false;
                if (isFinishing() || isDestroyed()) return;
                Logic.UiState now = ctl.uiState();
                String changed = changedDuringNote(state, startProfileId);
                if (info.error != null || info.ip.isEmpty()) {
                    storedIpValue = state == Logic.UiState.BLOCKED
                            && changed.isEmpty()
                            ? "Blocked — no IP visible" : "IP check failed";
                    storedIpSub = Logic.ipStateLabel(state, false)
                            + (info.error == null ? "" : " (" + info.error + ")")
                            + changed;
                } else {
                    storedIpValue = info.ip;
                    storedIpSub = Logic.ipStateLabel(state, true) + "\n"
                            + (info.country.isEmpty() ? "Location unknown" : info.country)
                            + (info.city.isEmpty() ? "" : " (" + info.city + ")")
                            + (info.org.isEmpty() ? "" : "  •  " + info.org)
                            + changed;
                    if (changed.isEmpty()
                            && now == Logic.UiState.CONNECTED) {
                        maybeAutoLabelCountry(info.country);
                        ProfileStore.Profile cur = store.byId(ctl.currentProfileId());
                        if (cur != null && (cur.country.isEmpty()
                                || cur.country.equalsIgnoreCase(info.country)))
                            setGuideDone(9, true);
                    }
                }
                if (ipValue != null) {
                    ipValue.setText(storedIpValue);
                    ipSub.setText(storedIpSub);
                }
            });
        });
    }

    private void ksStep1() {
        if (ksInFlight) { toast("Kill Switch Test already running…"); return; }
        if (!ctl.isTunnelUp() || ctl.health() != VpnController.HEALTH_CONNECTED) {
            setKsResult("VPN is not connected yet (health must be Connected). "
                    + "Go to Home, tap the ring, wait for Connected, then Step 1.",
                    Ui.DANGER);
            return;
        }
        ProfileStore.Profile cur = store.byId(ctl.currentProfileId());
        if (isSplitConfig(cur)) {
            setKsResult("⚠ Split-tunnel profile: some traffic bypasses the VPN "
                    + "by design, so this test cannot prove full protection. "
                    + "Use a full-tunnel profile (AllowedIPs 0.0.0.0/0, no "
                    + "excluded/included apps) for the proof.", Ui.AMBER);
            return;
        }
        ksInFlight = true;
        final int gen = ++ksGen;
        setKsResult("Step 1: checking public IP…", Ui.MUTED);
        BG.execute(() -> {
            NetCheck.IpInfo info = NetCheck.publicIp();
            postUnlocked(() -> {
                if (gen != ksGen) return;
                ksInFlight = false;
                if (isFinishing() || isDestroyed()) return;
                if (info.error != null || info.ip.isEmpty()) {
                    setKsResult("Step 1 failed: " + info.error, Ui.DANGER);
                    return;
                }
                if (ctl.uiState() != Logic.UiState.CONNECTED
                        || (cur != null
                                && !cur.id.equals(ctl.currentProfileId()))) {
                    setKsResult("Step 1 inconclusive: VPN state changed "
                            + "during the check (now "
                            + stateLabel(ctl.uiState())
                            + ") — reconnect, wait for Connected, run "
                            + "Step 1 again. This IP (" + info.ip
                            + ") is not proof.", Ui.AMBER);
                    return;
                }
                String serverCountry = cur == null ? "" : cur.country;
                if (!serverCountry.isEmpty()
                        && !serverCountry.equalsIgnoreCase(info.country)) {
                    setKsResult("⚠ Step 1 mismatch: public IP country is "
                            + info.country + " but the current server is "
                            + serverCountry + " (" + info.ip + "). Traffic may "
                            + "be leaking or the server label is wrong — do NOT "
                            + "trust protection yet. Check the profile/country, "
                            + "then run Step 1 again.", Ui.DANGER);
                    AppLog.log(this, "Kill switch test step 1: country mismatch");
                    return;
                }
                setKsResult("Step 1 ✓ Public IP: " + info.ip + " — " + info.country
                        + (info.city.isEmpty() ? "" : " (" + info.city + ")")
                        + (serverCountry.isEmpty()
                            ? "\nServer country was unknown, so this confirms a "
                                    + "VPN IP but not the expected country."
                            : "\nMatches your " + serverCountry
                                    + " server — this is the VPN IP, not yours.")
                        + " Now Step 2.", Ui.ACCENT);
                AppLog.log(this, "Kill switch test step 1: VPN IP confirmed ("
                        + info.country + ")");
                maybeAutoLabelCountry(info.country);
                setGuideDone(9, true);
            });
        });
    }

    private void ksStep2() {
        if (ksInFlight) { toast("Kill Switch Test already running…"); return; }
        if (!ctl.isKillSwitchOn()) {
            setKsResult(ctl.killSwitchSetting()
                    ? "Kill Switch is set ON but not armed right now ("
                            + killSwitchArmedText(false) + "). Connect first, "
                            + "then run the test."
                    : "Kill Switch is OFF. Turn it ON on Home first — "
                            + "the test only proves protection when it is armed.",
                    Ui.DANGER);
            return;
        }
        if (!ctl.isTunnelUp()) {
            setKsResult("VPN is not connected. Connect, run Step 1, then Step 2.",
                    Ui.DANGER);
            return;
        }
        ksInFlight = true;
        final int gen = ++ksGen;
        setKsResult("Step 2: simulating sudden drop…\nStep 3: trying to reach the internet…",
                Ui.MUTED);
        AppLog.log(this, "Kill switch test: simulating drop");
        ctl.simulateDrop();
        BG.execute(() -> {
            try { Thread.sleep(2500); } catch (InterruptedException ignored) { }
            boolean blockedBefore = ctl.isBlocked();
            NetCheck.IpInfo info = NetCheck.publicIp();
            long ping = NetCheck.pingMs();
            boolean blockedAfter = ctl.isBlocked();
            boolean tunnelUp = ctl.isTunnelUp();
            postUnlocked(() -> {
                if (gen != ksGen) return;
                ksInFlight = false;
                if (isFinishing() || isDestroyed()) return;
                boolean probesFailed = info.error != null && ping < 0;
                if (blockedBefore && blockedAfter && !tunnelUp && probesFailed) {
                    setKsResult("Step 3 ✓ BLOCKED — Kill Switch blackhole is "
                            + "active and no internet got through, real IP hidden.\n"
                            + "The IP check failed exactly as it must (" + info.error + ").\n"
                            + "Now Step 4.", Ui.ACCENT);
                    AppLog.log(this, "Kill switch test PASSED: traffic blocked after drop");
                    setGuideDone(10, true);
                } else if (!probesFailed) {
                    setKsResult("⚠ LEAK WARNING: internet still works after the drop!"
                            + (info.ip.isEmpty() ? "" : "\nVisible IP: " + info.ip
                            + " (" + info.country + ")")
                            + "\nTurn ON Android Settings → VPN → Aegis VPN → "
                            + "\"Block connections without VPN\" and test again.",
                            Ui.DANGER);
                    AppLog.log(this, "Kill switch test FAILED: internet reachable after drop");
                } else {
                    // Internet down but blackhole not proven active (e.g.
                    // Wi-Fi itself dropped): inconclusive, never a pass.
                    setKsResult("Step 3 inconclusive: internet did not answer, "
                            + "but the Kill Switch block was not confirmed active"
                            + (tunnelUp ? " (tunnel came back up)" : "")
                            + ". That is NOT proof — check your connection, "
                            + "reconnect, and run the test again.", Ui.AMBER);
                    AppLog.log(this, "Kill switch test inconclusive: block not confirmed");
                }
                refresh();
            });
        });
    }

    private void ksStep4() { ksStep4Attempt(0); }
    private void ksStep4Attempt(int attempt) {
        ProfileStore.Profile p = currentProfile();
        if (p == null) { toast("No profile selected"); return; }
        if (requestVpnConsent(VPN_TEST, p.id)) {
            setKsResult("Step 4: allow the Android VPN permission to reconnect…",
                    Ui.MUTED);
            return;
        }
        if (attempt == 0) {
            setKsResult("Step 4: reconnecting…", Ui.MUTED);
            store.setActive(p.id);
            rememberRecent(p.id);
            ctl.connect(p);
        }
        ui.postDelayed(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (ctl.health() == VpnController.HEALTH_CONNECTED) {
                setKsResult("Step 4 ✓ Reconnected and healthy. "
                        + "Kill switch test complete.", Ui.ACCENT);
            } else if (attempt < 6) {
                setKsResult("Step 4: reconnecting… waiting for a healthy "
                        + "handshake (" + (attempt + 1) + "/7)", Ui.MUTED);
                ksStep4Attempt(attempt + 1);
            } else {
                setKsResult("Step 4 not healthy yet — check Home. "
                        + (ctl.lastError() == null ? "" : ctl.lastError()), Ui.DANGER);
            }
            refresh();
        }, 2500);
    }

    private void leakCheck() {
        if (leakInFlight) { toast("Leak check already running…"); return; }
        leakInFlight = true;
        final int gen = ++leakGen;
        storedLeak = "Checking…";
        if (leakResult != null) leakResult.setText(storedLeak);
        final Logic.UiState startState = ctl.uiState();
        final String startProfileId = ctl.currentProfileId();
        final ProfileStore.Profile startProfile =
                startState == Logic.UiState.OFF
                        ? store.byId(store.activeId()) : currentProfile();
        BG.execute(() -> {
            NetCheck.IpInfo info = NetCheck.publicIp();
            String dns = NetCheck.dnsResolver();
            ProfileStore.Profile p = startProfile;
            String confDns = p == null ? null
                    : Logic.configValue(settings.applyTo(p.conf), "DNS");
            postUnlocked(() -> {
                if (gen != leakGen) return;
                leakInFlight = false;
                if (isFinishing() || isDestroyed()) return;
                StringBuilder sb = new StringBuilder();
                Logic.UiState st = startState;
                sb.append("VPN (at check start): ").append(stateLabel(st))
                        .append(st == Logic.UiState.CONNECTED ? " ✓" : "");
                if (info.error != null || info.ip.isEmpty())
                    sb.append("\nPublic IP: none visible. ")
                      .append(Logic.ipStateLabel(st, false))
                      .append(" (").append(info.error).append(")");
                else sb.append("\nPublic IP: ").append(info.ip).append(" — ")
                        .append(info.country.isEmpty() ? "location unknown" : info.country)
                        .append(info.city.isEmpty() ? "" : " (" + info.city + ")")
                        .append(info.org.isEmpty() ? "" : "\nNetwork: " + info.org)
                        .append("\n").append(Logic.ipStateLabel(st, true))
                        .append(st == Logic.UiState.OFF
                                || st == Logic.UiState.PAUSED
                                ? "\nNot a leak: the VPN was "
                                        + stateLabel(st).toLowerCase(Locale.US)
                                        + ", so your direct IP is expected here."
                                : st == Logic.UiState.CONNECTED ? ""
                                : "\n⚠ Treat this IP as unprotected in this state.");
                sb.append("\n").append(dns);
                if (confDns != null) sb.append("\nEffective DNS (")
                        .append(st == Logic.UiState.CONNECTED
                                ? "current profile" : "next connect")
                        .append("): ").append(confDns);
                sb.append("\nIPv6 block: ").append(settings.blockIpv6() ? "ON" : "OFF");
                sb.append(changedDuringNote(startState, startProfileId));
                storedLeak = sb.toString();
                if (leakResult != null) leakResult.setText(storedLeak);
                AppLog.log(this, "Leak check done ("
                        + (info.ip.isEmpty() ? "IP check failed" : info.country) + ")");
            });
        });
    }

    private void speedTest() {
        if (speedInFlight) { toast("Speed test already running…"); return; }
        speedInFlight = true;
        final int gen = ++speedGen;
        storedSpeed = "Testing ping, then downloading ~10 MB…";
        if (speedResult != null) speedResult.setText(storedSpeed);
        final Logic.UiState startState = ctl.uiState();
        final String startProfileId = ctl.currentProfileId();
        final ProfileStore.Profile startProfile = currentProfile();
        BG.execute(() -> {
            long ping = NetCheck.pingMs();
            double mbps = NetCheck.downloadMbps(10_000_000);
            postUnlocked(() -> {
                if (gen != speedGen) return;
                speedInFlight = false;
                if (isFinishing() || isDestroyed()) return;
                String changed = changedDuringNote(startState, startProfileId);
                storedSpeed = (
                        "Ping (HTTPS): " + (ping < 0 ? "failed — no internet?" : ping + " ms")
                        + "\nDownload: " + (mbps < 0 ? "failed — no internet?"
                                : String.format(Locale.US, "%.1f Mbps", mbps))
                        + "\nMeasured while " + stateLabel(startState)
                        + (startState == Logic.UiState.CONNECTED
                                && startProfile != null
                                ? " via " + startProfile.name + "."
                                : startState == Logic.UiState.OFF
                                || startState == Logic.UiState.PAUSED
                                ? " (direct connection, no VPN)."
                                : " — not a clean VPN or direct measurement.")
                        + changed);
                if (speedResult != null) speedResult.setText(storedSpeed);
                String rec = new SimpleDateFormat("dd MMM HH:mm", Locale.US).format(new Date())
                        + "  •  " + (ping < 0 ? "ping failed" : ping + " ms") + "  •  "
                        + (mbps < 0 ? "download failed" : String.format(Locale.US, "%.1f Mbps", mbps))
                        + "  •  " + stateLabel(startState)
                        + (changed.isEmpty() ? "" : " (state changed)");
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
        // Strong uses Vibrator.vibrate(), which needs the VIBRATE
        // permission (manifest): without it Android throws
        // SecurityException and the tap crashes the app. Guard every
        // path and fall back to view haptics (no permission needed).
        try {
            if (settings == null || !settings.haptics()) return;
            int strength = settings.hapticStrength(); // 0 light, 1 normal, 2 strong
            if (strength == 2
                    && checkSelfPermission(Manifest.permission.VIBRATE)
                            == PackageManager.PERMISSION_GRANTED) {
                android.os.Vibrator vib = (android.os.Vibrator)
                        getSystemService(VIBRATOR_SERVICE);
                if (vib != null && vib.hasVibrator()) {
                    vib.vibrate(android.os.VibrationEffect.createOneShot(28,
                            android.os.VibrationEffect.DEFAULT_AMPLITUDE));
                    return;
                }
            }
            if (v != null) v.performHapticFeedback(strength == 0
                    ? android.view.HapticFeedbackConstants.CLOCK_TICK
                    : strength == 2
                    ? android.view.HapticFeedbackConstants.LONG_PRESS
                    : android.view.HapticFeedbackConstants.KEYBOARD_TAP);
        } catch (Throwable ignored) { /* haptics must never crash a tap */ }
    }
    /** Truthful Kill Switch wording: setting ON is not the same as
     *  armed/blocking now (suspended while explicitly disconnected,
     *  not blocking while paused). */
    private String killSwitchArmedText(boolean justTurnedOn) {
        if (!ctl.killSwitchSetting()) return "Kill Switch OFF";
        if (ctl.isBlocked())
            return "Kill Switch ON — blocking traffic now (fail-closed)";
        if (ctl.isTunnelUp())
            return "Kill Switch ON — armed; if the VPN drops, traffic blocks";
        if (ctl.uiState() == Logic.UiState.PAUSED)
            return "Kill Switch ON — but NOT blocking while paused; "
                    + "it arms again on resume";
        if (!ctl.isKillSwitchOn())
            return "Kill Switch will arm on next connect — internet stays "
                    + "unblocked while disconnected (not fail-closed yet)";
        return justTurnedOn
                ? "Kill Switch ON — armed for the wanted connection"
                : "Kill Switch on";
    }
    private String killSwitchChipText() {
        if (ctl.uiState() == Logic.UiState.WARNING)
            return "Kill Switch WARNING";
        if (!ctl.killSwitchSetting()) return "Kill Switch off";
        if (ctl.isBlocked()) return "Kill Switch blocking";
        if (ctl.uiState() == Logic.UiState.PAUSED)
            return "Kill Switch on (paused)";
        if (!ctl.isKillSwitchOn()) return "Kill Switch arms on connect";
        return "Kill Switch on";
    }
    private void moveProfile(ProfileStore.Profile p, int dir) {
        if (prefs.getInt("server_sort", 0) != 0) {
            prefs.edit().putInt("server_sort", 0).apply();
            toast("Manual order lives in All — switched sort to All so you "
                    + "can see the move");
        }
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
        profileListSig = ""; homeProfilesSig = "";
        if (tab == 1) rebuildCurrentTabKeepingScroll(); else refresh();
    }
    private void pauseDialog() {
        Logic.UiState st = ctl.uiState();
        if (st == Logic.UiState.OFF || st == Logic.UiState.WARNING) {
            toast(st == Logic.UiState.WARNING
                    ? "Kill Switch warning — reconnect or disconnect-restore first"
                    : "VPN is off — connect first, then pause");
            return;
        }
        boolean paused = st == Logic.UiState.PAUSED;
        long left = Logic.pauseRemainingMs(ctl.pauseUntilMs(),
                System.currentTimeMillis());
        String[] items = paused
                ? new String[]{"Resume VPN now","Pause 5 minutes",
                        "Pause 15 minutes","Pause 30 minutes",
                        "Pause 60 minutes","Custom minutes…"}
                : new String[]{"Pause 5 minutes","Pause 15 minutes",
                        "Pause 30 minutes","Pause 60 minutes","Custom minutes…"};
        dialog().setTitle(paused ? "VPN paused" : "Pause VPN")
            .setMessage(paused && left <= 0
                    ? "Paused on trusted Wi-Fi — your real IP is visible "
                            + "here and Kill Switch does NOT block traffic. "
                            + "It resumes when you leave this network, or "
                            + "resume now / set a timed pause below."
                    : paused
                    ? "Paused — resumes in " + formatCountdown(left)
                            + ". Your real IP is visible and Kill Switch "
                            + "does NOT block traffic while paused."
                    : "While paused your real IP is visible and Kill Switch "
                            + "does NOT block traffic. VPN resumes automatically.")
            .setItems(items, (d, w) -> {
                if (paused && w == 0) {
                    ProfileStore.Profile ap = store.byId(store.activeId());
                    if (ap != null && requestVpnConsent(VPN_CONNECT, ap.id)) {
                        toast("Allow the Android VPN permission to resume");
                        return;
                    }
                    ctl.resumeNow(); toast("Resuming VPN…"); refresh();
                    return;
                }
                if (paused) w--;
                if (w == 4) {
                    numberDialog("Pause for how many minutes?", 45, 1, 1440, val -> {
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
        AlertDialog dlg = dialog().setTitle("Custom DNS").setView(scrollable(box))
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null).create();
        dlg.setOnShowListener(d -> dlg.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String val = in.getText().toString().trim();
                    if (!val.isEmpty() && !Logic.validDnsList(val)) {
                        toast("Invalid DNS — use IPv4 addresses separated by commas");
                        return; // dialog stays open for correction
                    }
                    settings.setCustomDns(val);
                    syncDnsButtons();
                    toast("Custom DNS saved — applies on next connect");
                    dlg.dismiss();
                }));
        showTracked(dlg);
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
        if (lockPending) { runWhenUnlocked(() -> shareText(title, text)); return; }
        Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text);
        try { startActivity(Intent.createChooser(i, title)); }
        catch (Exception e) { toast("Could not share: " + e.getMessage()); }
    }
    private void fullReport() {
        if (reportInFlight) { toast("Privacy report already running…"); return; }
        reportInFlight = true;
        storedLeak = "Building full privacy report…";
        if (leakResult != null) leakResult.setText(storedLeak);
        final Logic.UiState startState = ctl.uiState();
        final String startProfileId = ctl.currentProfileId();
        BG.execute(() -> {
            NetCheck.IpInfo info = NetCheck.publicIp();
            String dns = NetCheck.dnsResolver();
            long ping = NetCheck.pingMs();
            String report = "Aegis VPN privacy report (v" + VERSION + ")\n"
                + "VPN (at report start): " + stateLabel(startState) + "\n"
                + killSwitchArmedText(false)
                + "  •  Always-on: " + (ctl.isAlwaysOn() ? "ON" : "OFF")
                + "  •  Block without VPN: " + (ctl.isLockdown() ? "ON" : "OFF") + "\n"
                + "Public IP: " + (info.error != null || info.ip.isEmpty()
                        ? "none visible — " + Logic.ipStateLabel(startState, false)
                        : info.ip + " — " + info.country + " — "
                          + Logic.ipStateLabel(startState, true)) + "\n"
                + dns + "\nIPv6 block: " + (settings.blockIpv6() ? "ON" : "OFF")
                + "\nPing: " + (ping < 0 ? "failed" : ping + " ms")
                + "\nHandshake: " + (ctl.handshakeAgeSec() < 0 ? "none" : ctl.handshakeAgeSec() + "s ago")
                + "\nNo private keys in this report.";
            postUnlocked(() -> {
                reportInFlight = false;
                if (isFinishing() || isDestroyed()) return;
                String full = report
                        + changedDuringNote(startState, startProfileId);
                storedLeak = full;
                if (leakResult != null) leakResult.setText(full);
                shareText("Aegis VPN privacy report", full);
            });
        });
    }
    private void speedHistory() {
        String h = prefs.getString("speed_history", "");
        TextView histTv = tv(h == null || h.isEmpty()
                ? "No speed tests yet — run one first." : h, 14, Ui.TEXT, false);
        histTv.setPadding(dp(22), dp(12), dp(22), dp(12));
        dialog().setTitle("Speed test history")
            .setView(scrollable(histTv))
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
            + ",\"ad_block\":" + settings.adBlock()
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
            + ",\"app_lock\":" + prefs.getBoolean("app_lock", false)
            + ",\"app_lock_timeout\":" + settings.appLockTimeoutMin()
            + ",\"screenshot_protect\":" + settings.screenshotProtect()
            + ",\"all_day_mode\":" + settings.allDayMode()
            + ",\"status_notification\":"
                    + prefs.getBoolean("status_notification", true)
            + ",\"trusted_ssids\":" + ssidJsonArray(settings.trustedSsids())
            + ",\"always_ssids\":" + ssidJsonArray(settings.alwaysSsids())
            + ",\"killswitch\":" + ctl.killSwitchSetting() + "}";
    }
    private String ssidJsonArray(Set<String> ssids) {
        org.json.JSONArray a = new org.json.JSONArray();
        for (String x : ssids) a.put(x);
        return a.toString();
    }
    private void exportBackup() {
        shareText("Aegis VPN settings backup (no private keys)", settingsBackupJson());
        toast("Settings backup ready to share/save — contains no private keys or profiles");
    }
    private Boolean boolField(org.json.JSONObject o, String key,
                              List<String> skipped) {
        if (!o.has(key)) return null;
        Object v = o.opt(key);
        if (v instanceof Boolean) return (Boolean) v;
        skipped.add(key + " (not true/false)");
        return null;
    }
    private Integer intField(org.json.JSONObject o, String key,
                             List<String> skipped) {
        if (!o.has(key)) return null;
        Object v = o.opt(key);
        if (v instanceof Number) return ((Number) v).intValue();
        skipped.add(key + " (not a number)");
        return null;
    }
    /** Sensitive / clearing changes a backup would make, vs current. */
    private List<String> backupWarnings(org.json.JSONObject o) {
        List<String> w = new ArrayList<>();
        List<String> ignored = new ArrayList<>();
        Object[][] sens = {
            {"killswitch", ctl.killSwitchSetting(), "Kill Switch"},
            {"app_lock", prefs.getBoolean("app_lock", false), "App lock"},
            {"screenshot_protect", settings.screenshotProtect(),
                    "Screenshot protection"},
            {"block_ipv6", settings.blockIpv6(), "Block IPv6 leaks"},
            {"lan_bypass", settings.lanBypass(), "LAN bypass"},
            {"auto_wifi", settings.autoWifi(), "Auto-connect on Wi-Fi"},
            {"auto_mobile", settings.autoMobile(), "Auto-connect on mobile"},
            {"start_on_boot", settings.startOnBoot(), "Start on boot"},
            {"all_day_mode", settings.allDayMode(), "All-day mode"},
            {"status_notification",
                    prefs.getBoolean("status_notification", true),
                    "Status notification"},
            {"update_notifications", UpdateChecker.notificationsOn(this),
                    "Update notifications"},
            {"data_limit_pause", settings.dataLimitPause(),
                    "Auto-pause at data limit"},
        };
        for (Object[] row : sens) {
            Boolean v = boolField(o, (String) row[0], ignored);
            boolean cur = (Boolean) row[1];
            if (v != null && v != cur)
                w.add(row[2] + ": " + (cur ? "ON" : "OFF") + " → "
                        + (v ? "ON" : "OFF"));
        }
        Integer tmo = intField(o, "app_lock_timeout", ignored);
        if (tmo != null && tmo != settings.appLockTimeoutMin())
            w.add("App lock timeout: " + settings.appLockTimeoutMin()
                    + " → " + tmo + " min"
                    + (tmo > settings.appLockTimeoutMin()
                            ? " (lock stays open longer)" : ""));
        if (o.has("ad_block") && !o.optBoolean("ad_block", true)
                && settings.adBlock())
            w.add("Ad-blocking will be turned OFF — ads inside apps "
                    + "will show again");
        if (o.has("custom_dns")) {
            String cd = o.optString("custom_dns", "");
            if (!cd.equals(settings.customDns()))
                w.add(cd.isEmpty() ? "Custom DNS will be CLEARED"
                        : "Custom DNS will change to " + cd);
        }
        if (o.has("trusted_ssids")) {
            Set<String> next = ssidsFromJson(o.optJSONArray("trusted_ssids"));
            if (next.isEmpty() && !settings.trustedSsids().isEmpty())
                w.add("Trusted Wi-Fi list will be CLEARED ("
                        + settings.trustedSsids().size() + " network(s))");
            else if (!next.equals(settings.trustedSsids()))
                w.add("Trusted Wi-Fi list will be replaced ("
                        + settings.trustedSsids().size() + " → "
                        + next.size() + " network(s); VPN pauses there)");
        }
        if (o.has("always_ssids")) {
            Set<String> next = ssidsFromJson(o.optJSONArray("always_ssids"));
            if (next.isEmpty() && !settings.alwaysSsids().isEmpty())
                w.add("Always-protect Wi-Fi list will be CLEARED ("
                        + settings.alwaysSsids().size() + " network(s))");
            else if (!next.equals(settings.alwaysSsids()))
                w.add("Always-protect Wi-Fi list will be replaced ("
                        + settings.alwaysSsids().size() + " → "
                        + next.size() + " network(s))");
        }
        if (o.has("my_preset")) {
            String preset = o.optString("my_preset", "");
            if (preset.isEmpty()
                    && !prefs.getString("my_preset", "").isEmpty())
                w.add("My preset will be CLEARED");
            else if (!preset.equals(prefs.getString("my_preset", "")))
                w.add("My preset will be replaced");
        }
        Boolean allDay = boolField(o, "all_day_mode", ignored);
        if (allDay != null && allDay) {
            Boolean fail = boolField(o, "auto_failover", ignored);
            Boolean boot = boolField(o, "start_on_boot", ignored);
            Boolean notif = boolField(o, "status_notification", ignored);
            if (Boolean.FALSE.equals(fail) || Boolean.FALSE.equals(boot)
                    || Boolean.FALSE.equals(notif))
                w.add("Backup says All-day ON but a component is OFF — "
                        + "the explicit OFF values will be kept and "
                        + "All-day will end up OFF (not overridden)");
        }
        return w;
    }
    private void importBackup(String json) {
        if (lockPending) { runWhenUnlocked(() -> importBackup(json)); return; }
        if (json == null || json.length() > MAX_IMPORT_CHARS) {
            toast("Backup too large or empty (max 256 KB) — not imported");
            return;
        }
        if (json.trim().startsWith("AEGIS-ENC-")) {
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
                                postUnlocked(() -> importBackup(plain));
                            } catch (Exception e) {
                                ui.post(() -> toast("Decrypt failed — wrong password?"));
                            }
                        });
                    }).setNegativeButton("Cancel", null).show();
            return;
        }
        final org.json.JSONObject o;
        try {
            o = new org.json.JSONObject(json);
        } catch (Exception e) {
            toast("Import failed: not a valid backup file");
            return;
        }
        String appTag = o.optString("app");
        if (!"AegisVPN".equals(appTag) && !"ShahriarVPN".equals(appTag)) {
            toast("Not an Aegis VPN backup");
            return;
        }
        // Confirm FIRST: a backup file must never silently clear lists
        // or change privilege/protection settings.
        List<String> warnings = backupWarnings(o);
        StringBuilder msg = new StringBuilder();
        msg.append("Profiles and private keys are NOT in this backup "
                + "and stay untouched. Settings missing from the backup "
                + "keep their current values.\n");
        if (warnings.isEmpty()) {
            msg.append("\nNo protection, automation or list-clearing "
                    + "changes in this backup.");
        } else {
            msg.append("\nThis backup will change:\n");
            for (String x : warnings) msg.append("• ").append(x).append("\n");
        }
        dialog().setTitle("Import settings backup?")
                .setMessage(msg.toString().trim())
                .setPositiveButton("Import", (d, w) -> applyBackup(o))
                .setNegativeButton("Cancel — change nothing",
                        (d, w) -> toast("Backup import cancelled — "
                                + "nothing changed"))
                .show();
    }
    private void applyBackup(org.json.JSONObject o) {
        List<String> applied = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        try {
            Integer iv; Boolean bv;
            if ((iv = intField(o, "dns_index", skipped)) != null) {
                settings.setDnsIndex(iv); applied.add("DNS choice");
            }
            if (o.has("custom_dns")) {
                String cd = o.optString("custom_dns", "");
                if (cd.isEmpty() || Logic.validDnsList(cd)) {
                    settings.setCustomDns(cd);
                    applied.add(cd.isEmpty() ? "Custom DNS cleared"
                            : "Custom DNS");
                } else skipped.add("custom_dns (invalid)");
            }
            if (o.has("ad_block")) {
                settings.setAdBlock(o.optBoolean("ad_block", true));
                applied.add("Ad-block");
            }
            if ((iv = intField(o, "mtu", skipped)) != null) {
                settings.setMtu(iv); applied.add("MTU");
            }
            if ((iv = intField(o, "keepalive", skipped)) != null) {
                settings.setKeepalive(iv); applied.add("Keepalive");
            }
            if ((bv = boolField(o, "lan_bypass", skipped)) != null) {
                settings.setLanBypass(bv); applied.add("LAN bypass " + bv);
            }
            if ((bv = boolField(o, "block_ipv6", skipped)) != null) {
                settings.setBlockIpv6(bv); applied.add("IPv6 block " + bv);
            }
            if ((bv = boolField(o, "auto_mtu", skipped)) != null) {
                settings.setAutoMtu(bv); applied.add("Auto MTU " + bv);
            }
            if ((bv = boolField(o, "auto_wifi", skipped)) != null) {
                settings.setAutoWifi(bv); applied.add("Auto Wi-Fi " + bv);
            }
            if ((bv = boolField(o, "auto_mobile", skipped)) != null) {
                settings.setAutoMobile(bv); applied.add("Auto mobile " + bv);
            }
            if ((bv = boolField(o, "haptics", skipped)) != null) {
                settings.setHaptics(bv); applied.add("Haptics " + bv);
            }
            if ((iv = intField(o, "data_alert_mb", skipped)) != null) {
                settings.setDataAlertMb(iv); applied.add("Data alert");
            }
            if ((iv = intField(o, "theme", skipped)) != null) {
                prefs.edit().putInt("theme",
                        Math.max(0, Math.min(2, iv))).apply();
                applied.add("Theme");
            }
            if ((iv = intField(o, "anim_style", skipped)) != null) {
                settings.setAnimStyle(iv); applied.add("Animation style");
            }
            if ((iv = intField(o, "anim_speed", skipped)) != null) {
                settings.setAnimSpeed(iv); applied.add("Animation speed");
            }
            if ((bv = boolField(o, "anim_stagger", skipped)) != null) {
                settings.setAnimStagger(bv); applied.add("Stagger " + bv);
            }
            if ((iv = intField(o, "ui_style", skipped)) != null) {
                settings.setUiStyle(iv); applied.add("UI style");
            }
            if ((iv = intField(o, "accent_custom", skipped)) != null) {
                settings.setAccentCustom(iv); applied.add("Accent colour");
            }
            if ((iv = intField(o, "corner_radius", skipped)) != null) {
                settings.setCornerRadius(iv); applied.add("Corner radius");
            }
            if ((iv = intField(o, "glass_opacity", skipped)) != null) {
                settings.setGlassOpacity(iv); applied.add("Glass opacity");
            }
            if ((iv = intField(o, "font_scale", skipped)) != null) {
                settings.setFontScale(iv); applied.add("Font size");
            }
            if ((iv = intField(o, "density", skipped)) != null) {
                settings.setDensity(iv); applied.add("Density");
            }
            if ((iv = intField(o, "drift_speed", skipped)) != null) {
                settings.setDriftSpeed(iv); applied.add("Drift speed");
            }
            if ((iv = intField(o, "press_effect", skipped)) != null) {
                settings.setPressEffect(iv); applied.add("Press effect");
            }
            if ((iv = intField(o, "haptic_strength", skipped)) != null) {
                settings.setHapticStrength(iv); applied.add("Haptic strength");
            }
            if ((iv = intField(o, "custom_duration", skipped)) != null) {
                settings.setCustomDuration(iv); applied.add("Custom duration");
            }
            if ((iv = intField(o, "custom_overshoot", skipped)) != null) {
                settings.setCustomOvershoot(iv); applied.add("Custom overshoot");
            }
            if ((iv = intField(o, "custom_stagger_ms", skipped)) != null) {
                settings.setCustomStaggerMs(iv); applied.add("Custom stagger");
            }
            if ((iv = intField(o, "custom_direction", skipped)) != null) {
                settings.setCustomDirection(iv); applied.add("Custom direction");
            }
            if ((iv = intField(o, "custom_bg", skipped)) != null) {
                settings.setCustomBg(iv); applied.add("Background colour");
            }
            if ((iv = intField(o, "custom_surface", skipped)) != null) {
                settings.setCustomSurface(iv); applied.add("Surface colour");
            }
            if ((iv = intField(o, "custom_text", skipped)) != null) {
                settings.setCustomText(iv); applied.add("Text colour");
            }
            if (o.has("my_preset")) {
                String preset = o.optString("my_preset", "");
                boolean valid = preset.isEmpty();
                if (!valid && preset.length() <= 8192) {
                    try { new org.json.JSONObject(preset); valid = true; }
                    catch (Exception ignored) { }
                }
                if (valid) {
                    prefs.edit().putString("my_preset", preset).apply();
                    applied.add(preset.isEmpty()
                            ? "My preset cleared" : "My preset");
                } else skipped.add("my_preset (invalid/too large)");
            }
            if ((bv = boolField(o, "killswitch", skipped)) != null) {
                ctl.setKillSwitch(bv);
                applied.add(killSwitchArmedText(false));
            }
            if ((bv = boolField(o, "battery_saver", skipped)) != null) {
                settings.setBatterySaver(bv);
                applied.add("Battery saver " + bv);
            }
            if ((bv = boolField(o, "data_limit_pause", skipped)) != null) {
                settings.setDataLimitPause(bv);
                applied.add("Data-limit pause " + bv);
            }
            if ((bv = boolField(o, "update_notifications", skipped)) != null) {
                UpdateChecker.setNotificationsOn(this, bv);
                applied.add("Update notifications " + bv);
            }
            if ((iv = intField(o, "app_lock_timeout", skipped)) != null) {
                int snapped = iv <= 0 ? 0 : iv <= 1 ? 1 : iv <= 5 ? 5 : 15;
                settings.setAppLockTimeoutMin(snapped);
                applied.add("App lock timeout " + snapped + " min"
                        + (snapped != iv ? " (snapped to a supported value)"
                                : ""));
            }
            if ((bv = boolField(o, "screenshot_protect", skipped)) != null) {
                settings.setScreenshotProtect(bv);
                if (bv) getWindow().addFlags(
                        android.view.WindowManager.LayoutParams.FLAG_SECURE);
                else getWindow().clearFlags(
                        android.view.WindowManager.LayoutParams.FLAG_SECURE);
                applied.add("Screenshot protection " + bv);
            }
            // All-day FIRST, then explicit components: an explicit OFF
            // in the backup is never overridden by all_day_mode.
            Boolean allDay = boolField(o, "all_day_mode", skipped);
            if (allDay != null) {
                settings.setAllDayMode(allDay);
                applied.add("All-day mode " + allDay);
            }
            if ((bv = boolField(o, "auto_failover", skipped)) != null) {
                settings.setAutoFailover(bv);
                applied.add("Auto failover " + bv);
            }
            if ((bv = boolField(o, "start_on_boot", skipped)) != null) {
                settings.setStartOnBoot(bv);
                applied.add("Start on boot " + bv);
            }
            if ((bv = boolField(o, "status_notification", skipped)) != null) {
                prefs.edit().putBoolean("status_notification", bv).apply();
                Notify.forceRefresh(this);
                applied.add("Status notification " + bv);
            }
            if (settings.allDayMode() && (!settings.autoFailover()
                    || !settings.startOnBoot()
                    || !prefs.getBoolean("status_notification", true))) {
                settings.setAllDayMode(false);
                applied.add("All-day mode OFF (a component is off — "
                        + "explicit component values kept)");
            }
            if (o.has("trusted_ssids")) {
                Set<String> next =
                        ssidsFromJson(o.optJSONArray("trusted_ssids"));
                settings.setTrustedSsids(next);
                applied.add(next.isEmpty() ? "Trusted Wi-Fi list cleared"
                        : "Trusted Wi-Fi list (" + next.size() + ")");
            }
            if (o.has("always_ssids")) {
                Set<String> next =
                        ssidsFromJson(o.optJSONArray("always_ssids"));
                settings.setAlwaysSsids(next);
                applied.add(next.isEmpty()
                        ? "Always-protect list cleared"
                        : "Always-protect list (" + next.size() + ")");
            }
            if ((bv = boolField(o, "app_lock", skipped)) != null) {
                KeyguardManager km = (KeyguardManager)
                        getSystemService(KEYGUARD_SERVICE);
                if (bv && (km == null || !km.isDeviceSecure())) {
                    skipped.add("app_lock (no PIN/fingerprint on this "
                            + "phone — kept OFF)");
                } else {
                    prefs.edit().putBoolean("app_lock", bv).apply();
                    applied.add("App lock " + bv);
                }
            }
            Ui.reloadMotion(this);
            WifiMonitorService.sync(this);
            AppLog.log(this, "Settings backup imported ("
                    + applied.size() + " applied, "
                    + skipped.size() + " skipped)");
            recreateKeepingTab(); // imported styles/theme apply everywhere
            StringBuilder report = new StringBuilder();
            report.append("Profiles untouched. Reconnect to apply "
                    + "connection settings.\n\nApplied (")
                    .append(applied.size()).append("):\n");
            for (String x : applied) report.append("• ").append(x).append("\n");
            if (!skipped.isEmpty()) {
                report.append("\nSkipped (").append(skipped.size())
                        .append("):\n");
                for (String x : skipped)
                    report.append("• ").append(x).append("\n");
            }
            dialog().setTitle("Backup imported")
                    .setMessage(report.toString().trim())
                    .setPositiveButton("OK", null).show();
        } catch (Exception e) {
            toast("Import failed: " + e.getMessage());
        }
    }

    private Set<String> ssidsFromJson(org.json.JSONArray a) {
        Set<String> out = new HashSet<>();
        if (a != null) for (int i = 0; i < a.length() && out.size() < 100; i++) {
            String v = a.optString(i, "").trim();
            if (!v.isEmpty() && v.length() <= 64) out.add(v);
        }
        return out;
    }
    private interface ChoiceCb { void onChoice(int which); }
    private void choiceDialog(String title, String[] items, int current, ChoiceCb cb) {
        AlertDialog d = dialog().setTitle(title)
                .setSingleChoiceItems(items, current, (dd, which) -> {
                    dd.dismiss(); safeAppearance(() -> cb.onChoice(which));
                }).create();
        showTracked(d);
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
        final int[] pendingStyle = {settings.uiStyle()};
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
        TextView pvBtn = tv("Pause VPN (preview)", 15, Ui.ON_ACCENT, true);
        pvBtn.setClickable(false);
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
            int st = pendingStyle[0];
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
                pendingStyle[0] = idx;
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
        int cur = pendingStyle[0];
        for (int j = 0; j < rows.length; j++) {
            boolean sel = j == cur;
            rows[j].setText((sel ? "●  " : "○  ") + Logic.UI_NAMES[j]
                    + "\n     " + Logic.UI_DESCS[j]);
            rows[j].setTextColor(sel ? Ui.ACCENT : Ui.TEXT);
            ((View) rows[j].getParent()).setBackground(sel
                    ? Ui.outlined(this, Ui.CARD2, 14) : null);
        }
        AlertDialog d = dialog().setTitle("UI design style").setView(scroll)
                .setPositiveButton("Apply everywhere", (dd, w) -> {
                    settings.setUiStyle(pendingStyle[0]);
                    recreateKeepingTab();
                })
                .setNegativeButton("Cancel", null).create();
        showTracked(d);
        if (d.getWindow() != null)
            Ui.animateEnter(d.getWindow().getDecorView(), Logic.MOTION_PAGE_MS, 0, 1);
        paintPreview.run();
    }

    /** Accent colour: preset swatches + custom HSV sliders, live preview. */
    private void showAccentPicker() {
        final int[] pendingAccent = {settings.accentCustom()};
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(10), dp(18), dp(8));
        TextView previewBtn = tv("Connect — preview", 15, Ui.ON_ACCENT, true);
        previewBtn.setGravity(Gravity.CENTER);
        previewBtn.setPadding(dp(12), dp(13), dp(12), dp(13));
        box.addView(previewBtn, new LinearLayout.LayoutParams(-1, -2));
        Runnable paint = () -> {
            int accent = pendingAccent[0] != 0 ? pendingAccent[0]
                    : Logic.uiPalette(settings.uiStyle(), Ui.dark)[8];
            previewBtn.setBackground(Ui.rounded(this, accent, 14));
            previewBtn.setTextColor(Logic.onAccentFor(accent));
            String label = pendingAccent[0] == 0 ? "Style default"
                    : String.format("#%06X", pendingAccent[0] & 0xFFFFFF);
            previewBtn.setText("Connect (preview) — " + label
                    + (Logic.contrastRatio(accent, Ui.BG) < 3.0
                        ? "\n⚠ low contrast on background" : ""));
            if (Ui.animOn(this))
                Ui.animateEnter(previewBtn, Logic.MOTION_MICRO_MS, 0, 1);
        };
        // Swatches wrap in two rows of five — never squeezed off-screen.
        LinearLayout swRow = null;
        for (int i = 0; i < Logic.ACCENT_SWATCHES.length; i++) {
            if (i % 5 == 0) {
                swRow = new LinearLayout(this);
                swRow.setOrientation(LinearLayout.HORIZONTAL);
                swRow.setGravity(Gravity.CENTER);
                box.addView(swRow);
            }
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
                haptic(v); Ui.pressFeedback(v);
                pendingAccent[0] = Logic.ACCENT_SWATCHES[idx];
                paint.run();
            });
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(dp(48), dp(48));
            dl.setMargins(dp(3), dp(6), dp(3), dp(2));
            swRow.addView(dot, dl);
        }
        box.addView(tv("Custom colour — hue / saturation / brightness",
                13, Ui.MUTED, false));
        // Sliders start at the CURRENT accent, not a fixed mint.
        int curAccent = settings.accentCustom() != 0 ? settings.accentCustom()
                : Logic.uiPalette(settings.uiStyle(), Ui.dark)[8];
        float[] hsv = new float[3];
        android.graphics.Color.colorToHSV(curAccent, hsv);
        String[] labels = {"Hue", "Saturation", "Brightness"};
        int[] maxes = {360, 100, 100};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView lab = tv(labels[i], 13, Ui.FAINT, true);
            box.addView(lab);
            SeekBar bar = new SeekBar(this);
            bar.setMax(maxes[i]);
            bar.setProgress(idx == 0 ? Math.round(hsv[0])
                    : idx == 1 ? Math.round(hsv[1] * 100)
                    : Math.round(hsv[2] * 100));
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar sb, int p, boolean user) {
                    if (!user) return;
                    hsv[idx] = idx == 0 ? p : p / 100f;
                    pendingAccent[0] = Logic.hsvToArgb(hsv[0], hsv[1], hsv[2]);
                    paint.run();
                }
                @Override public void onStartTrackingTouch(SeekBar sb) { }
                @Override public void onStopTrackingTouch(SeekBar sb) { }
            });
            box.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        }
        AlertDialog d = dialog().setTitle("Accent colour").setView(scrollable(box))
                .setPositiveButton("Apply everywhere", (dd, w) -> {
                    settings.setAccentCustom(pendingAccent[0]);
                    recreateKeepingTab();
                })
                .setNegativeButton("Cancel", null).create();
        showTracked(d);
        if (d.getWindow() != null)
            Ui.animateEnter(d.getWindow().getDecorView(), Logic.MOTION_PAGE_MS, 0, 1);
        paint.run();
    }

    private void showGlassOpacity() {
        final int[] pendingGlass = {settings.glassOpacity()};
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
            int alpha = pendingGlass[0] < 0
                    ? Logic.UI_CARD_ALPHA[settings.uiStyle()]
                    : pendingGlass[0];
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
                pendingGlass[0] = 60 + p;
                paint.run();
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { }
            @Override public void onStopTrackingTouch(SeekBar sb) { }
        });
        box.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        AlertDialog d = dialog().setTitle("Glass opacity").setView(scrollable(box))
                .setPositiveButton("Apply everywhere", (dd, w) -> {
                    settings.setGlassOpacity(pendingGlass[0]);
                    recreateKeepingTab();
                })
                .setNeutralButton("Style default", (dd, w) -> {
                    settings.setGlassOpacity(-1); recreateKeepingTab();
                })
                .setNegativeButton("Cancel", null).create();
        showTracked(d);
        paint.run();
    }

    private void importZip(Uri uri) {
        toast("Reading ZIP…");
        BG.execute(() -> {
            List<String[]> items = new ArrayList<>();
            int[] extraBox = {0};
            try (InputStream in = getContentResolver().openInputStream(uri);
                 java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(in)) {
                java.util.zip.ZipEntry e;
                int count = 0, entries = 0;
                long grandTotal = 0;
                while ((e = zip.getNextEntry()) != null) {
                    if (++entries > 1000) { extraBox[0]++; continue; }
                    if (e.getName() == null || e.getName().length() > 512)
                        continue;
                    if (!Logic.zipEntryIsConf(e.getName())) continue;
                    if (count >= MAX_IMPORT_FILES) { extraBox[0]++; continue; }
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n, total = 0;
                    boolean tooLarge = false;
                    while ((n = zip.read(buf)) > 0) {
                        total += n; grandTotal += n;
                        if (total > MAX_IMPORT_CHARS
                                || grandTotal > (long) MAX_IMPORT_FILES
                                        * MAX_IMPORT_CHARS) {
                            tooLarge = true; break;
                        }
                        bos.write(buf, 0, n);
                    }
                    String name = e.getName();
                    name = name.substring(name.lastIndexOf('/') + 1);
                    if (name.length() > 120) name = name.substring(0, 120);
                    items.add(tooLarge
                            ? new String[]{name, null,
                                    "config too large (max 256 KB)"}
                            : new String[]{name,
                                    bos.toString(StandardCharsets.UTF_8.name()),
                                    null});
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
            final int extraFinal = extraBox[0];
            postUnlocked(() -> {
                zipTruncated = extraFinal;
                if (extraFinal > 0) toast("ZIP has more than " + MAX_IMPORT_FILES + " configs/entries — "
                        + extraFinal + " not read");
                multiImportPreview(items);
            });
        });
    }

    private void tagDialog(ProfileStore.Profile p) {
        EditText in = styledInput("Tag / group, e.g. Work, Fast, Family", p.tag);
        LinearLayout box = dialogBox(); box.addView(in);
        dialog().setTitle("Tag for " + p.name).setView(scrollable(box))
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
            g.setInverted(true); // lower ping = taller bar
            String[] labels = new String[hist.length];
            long min = Long.MAX_VALUE, max = 0, sum = 0;
            for (int i = 0; i < hist.length; i++) {
                labels[i] = (i == 0 || i == hist.length / 2
                        || i == hist.length - 1) ? hist[i] + "ms" : "";
                min = Math.min(min, hist[i]); max = Math.max(max, hist[i]);
                sum += hist[i];
            }
            box.addView(tv("Taller bar = lower (better) TCP ping. Oldest → newest.",
                    12.5f, Ui.FAINT, false));
            g.setData(hist, labels);
            box.addView(g, new LinearLayout.LayoutParams(-1, dp(170)));
            box.addView(tv("Last " + hist.length + " pings · best " + min
                    + " ms · average " + (sum / hist.length) + " ms · worst "
                    + max + " ms", 13.5f, Ui.MUTED, false));
        }
        AlertDialog d = dialog().setTitle("Ping history — " + p.name).setView(scrollable(box))
                .setPositiveButton("Ping now", (dd, w) -> {
                    if (pingInFlight) { toast("Ping already running…"); return; }
                    pingInFlight = true;
                    toast("Pinging " + p.name + "…");
                    BG.execute(() -> {
                        long ms = pingProfile(p);
                        savePing(p, ms);
                        postUnlocked(() -> {
                            pingInFlight = false;
                            if (isFinishing() || isDestroyed()) return;
                            setPingViews(p.id, ms);
                            toast(ms < 0 ? "No reply" : p.name + ": " + ms + " ms");
                            pingHistoryDialog(p);
                        });
                    });
                })
                .setNegativeButton("Close", null).create();
        showTracked(d);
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
        AlertDialog encDlg = dialog().setTitle("Encrypted backup")
                .setView(scrollable(box))
                .setPositiveButton("Encrypt & share", null)
                .setNegativeButton("Cancel", null).create();
        encDlg.setOnShowListener(dd -> encDlg
                .getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                    String pw = in.getText().toString();
                    if (pw.length() < 6) {
                        toast("Use at least 6 characters");
                        return; // stays open
                    }
                    encDlg.dismiss();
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
                }));
        showTracked(encDlg);
    }

    // ---- Update system v1.9.2: big box on launch, in-app download ----
    private boolean updateBoxShowing = false;

    /** Manual check (Settings): always answers, even if version skipped. */
    private void checkUpdate() {
        toast("Checking GitHub for updates…");
        BG.execute(() -> {
            UpdateChecker.Release rel = UpdateChecker.fetch(this);
            postUnlocked(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (rel == null) {
                    UpdateChecker.Release cached =
                            UpdateChecker.cachedRelease(this);
                    if (cached != null && Logic.updateDecision(VERSION,
                            cached.tag, UpdateChecker.skippedTag(this),
                            "", 0, System.currentTimeMillis(), true, false)
                            == Logic.UPDATE_SHOW_BOX) {
                        toast("Offline \u2014 showing the last known update");
                        showUpdateBox(cached);
                        return;
                    }
                    dialog().setTitle("Updates")
                            .setMessage("Update check failed \u2014 check internet/VPN "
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

    /** Launch/notification check: the cached release is evaluated on
     *  launch (a background/manual fetch never suppresses the box) and
     *  the 6 h throttle runs from when the box was last shown for that
     *  version. Silent on failure, big box when a newer (not skipped)
     *  version exists. Deferred behind the app lock. */
    private void maybeAutoUpdateCheck(boolean fromNotification) {
        if (lockPending) { pendingShowUpdate = true; return; }
        if (updateBoxShowing) return;
        UpdateChecker.Release cached = UpdateChecker.cachedRelease(this);
        int action = Logic.launchUpdateAction(VERSION,
                cached == null ? "" : cached.tag,
                UpdateChecker.skippedTag(this),
                UpdateChecker.boxShownTag(this),
                UpdateChecker.boxShownMs(this),
                UpdateChecker.lastCheckMs(this),
                System.currentTimeMillis(), fromNotification);
        if (action == Logic.LAUNCH_UPDATE_NONE) return;
        if (action == Logic.LAUNCH_UPDATE_SHOW_CACHE) {
            if (Logic.updateDecision(VERSION, cached.tag,
                    UpdateChecker.skippedTag(this), "", 0,
                    System.currentTimeMillis(), false, false)
                    == Logic.UPDATE_SHOW_BOX)
                showUpdateBox(cached);
            return;
        }
        BG.execute(() -> {
            UpdateChecker.Release rel = UpdateChecker.fetch(this);
            UpdateChecker.Release show = rel;
            if (show == null) show = cached; // offline: last known release
            if (show == null) return;
            int decision = Logic.updateDecision(VERSION, show.tag,
                    UpdateChecker.skippedTag(this), "", 0,
                    System.currentTimeMillis(), fromNotification, false);
            if (decision != Logic.UPDATE_SHOW_BOX) return;
            if (!fromNotification && Logic.boxRecentlyShown(show.tag,
                    UpdateChecker.boxShownTag(this),
                    UpdateChecker.boxShownMs(this),
                    System.currentTimeMillis())) return;
            final UpdateChecker.Release toShow = show;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (lockPending) { pendingShowUpdate = true; return; }
                showUpdateBox(toShow);
            });
        });
    }

    /** The BIG update box: version, size, changelog, Update now / Later /
     *  Skip this version. */
    private void showUpdateBox(UpdateChecker.Release rel) {
        if (lockPending) { pendingShowUpdate = true; return; }
        if (updateBoxShowing) return;
        updateBoxShowing = true;
        // recordBoxShown happens in OnShow below, never before the box
        // is actually on screen (lock/kill must not throttle it away).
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
        if (rel.hasApk() && !rel.hasTiedSha()) {
            TextView shaWarn = tv("\u26a0 No SHA-256 labelled for "
                    + rel.apkName + " in the release notes \u2014 in-app "
                    + "download is blocked for safety. Open the release "
                    + "page to update manually.", 13.5f, Ui.AMBER, true);
            LinearLayout.LayoutParams swlp =
                    new LinearLayout.LayoutParams(-1, -2);
            swlp.setMargins(0, dp(10), 0, 0);
            notesCard.addView(shaWarn, swlp);
        }
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-1, -2);
        nlp.setMargins(0, dp(18), 0, dp(4));
        box.addView(notesCard, nlp);
        scroll.addView(box);
        AlertDialog d = dialog().setView(scroll).create();
        updateDialog = d;
        d.setOnShowListener(dd -> UpdateChecker.recordBoxShown(this, rel.tag));
        d.setOnDismissListener(dd -> {
            updateBoxShowing = false;
            if (updateDialog == d) updateDialog = null;
        });
        // actions inside the box: primary full-width, Later/Skip quiet row
        boolean canDownload = rel.hasApk() && rel.hasTiedSha();
        pillButton(box, canDownload ? "Update now" : "Open release", true, v -> {
            d.dismiss();
            if (canDownload) startUpdateDownload(rel);
            else if (rel.pageUrl != null && !rel.pageUrl.isEmpty()) {
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(rel.pageUrl))); }
                catch (Exception e) { toast(e.getMessage()); }
            } else {
                toast("No verified download for this release yet");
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
        showTracked(d);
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
        if (isFinishing() || isDestroyed()) {
            whatsNewQueuedOrShowing = false;
            return;
        }
        if (lockPending) { // never lost: shown after unlock
            whatsNewQueuedOrShowing = false;
            pendingWhatsNew = true;
            return;
        }
        String notes = Logic.CHANGELOG;
        int cut = notes.indexOf("\n\n");
        if (cut > 0) notes = notes.substring(0, cut);
        AlertDialog d = dialog().setTitle("Updated to Aegis VPN v" + VERSION)
                .setMessage(notes + "\n\nYour profiles, settings, Device ID "
                        + "and guide progress were kept \u2014 nothing to set up again.")
                .setPositiveButton("Got it", null).create();
        whatsNewDialog = d;
        d.setOnShowListener(dd -> {
            // Recorded only now that it is really shown.
            prefs.edit().putString("last_seen_version", VERSION).apply();
            UpdateChecker.clearPendingState(this);
        });
        d.setOnDismissListener(dd -> {
            whatsNewQueuedOrShowing = false;
            if (whatsNewDialog == d) whatsNewDialog = null;
            consumePendingShowUpdate();
        });
        showTracked(d);
    }

    /** Download FIRST (verified, resumable), then install permission:
     *  the downloaded APK and its release are retained, so returning
     *  from the permission screen opens the installer directly \u2014
     *  no re-download, no hunting for the update box again. */
    private void startUpdateDownload(UpdateChecker.Release rel) {
        final int generation = ++downloadGeneration;
        final UpdateChecker.DownloadToken token =
                UpdateChecker.newDownloadToken();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(14), dp(22), dp(8));
        TextView label = tv("Downloading Aegis VPN " + rel.tag + "\u2026",
                15, Ui.TEXT, true);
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
                .setNegativeButton("Cancel", (dd, w) -> token.cancel())
                .setCancelable(false).create();
        showTracked(d);
        BG.execute(() -> {
            java.io.File apk = UpdateChecker.download(this, rel, (done, total) ->
                    ui.post(() -> {
                        if (generation != downloadGeneration) return;
                        int pc = total > 0 ? (int) (done * 100 / total) : 0;
                        bar.setProgress(pc);
                        pct.setText(pc + "%  \u2022  "
                                + Logic.formatUpdateBytes(done)
                                + " / " + Logic.formatUpdateBytes(total));
                    }), token);
            postUnlocked(() -> {
                if (generation != downloadGeneration) return;
                if (d.isShowing()) d.dismiss();
                if (isFinishing() || isDestroyed()) return;
                if (token.isCancelled()) {
                    // User cancelled: no failure dialog. Progress is
                    // kept and resumes next time.
                    toast("Download cancelled \u2014 progress kept, "
                            + "it resumes where it stopped");
                    return;
                }
                if (apk == null) {
                    if (!rel.hasTiedSha()) {
                        dialog().setTitle("Download blocked")
                            .setMessage("The release notes carry no SHA-256 "
                                    + "labelled for " + rel.apkName + ", so "
                                    + "Aegis VPN will not download it. Open "
                                    + "the release page to update manually.")
                            .setPositiveButton("Open release", (dd, w) -> {
                                try {
                                    startActivity(new Intent(
                                            Intent.ACTION_VIEW,
                                            Uri.parse(rel.pageUrl)));
                                } catch (Exception e) {
                                    toast(e.getMessage());
                                }
                            })
                            .setNegativeButton("Later", null).show();
                    } else {
                        dialog().setTitle("Download failed")
                            .setMessage("The update could not be downloaded "
                                    + "or did not verify. Progress is kept "
                                    + "\u2014 retry resumes where it stopped.")
                            .setPositiveButton("Retry",
                                    (dd, w) -> startUpdateDownload(rel))
                            .setNegativeButton("Later", null).show();
                    }
                    return;
                }
                pendingInstallFile = apk;
                pendingInstallRelease = rel;
                launchOrPromptInstall();
            });
        });
    }

    private void launchOrPromptInstall() {
        if (pendingInstallFile == null || !pendingInstallFile.exists()
                || pendingInstallRelease == null) return;
        if (lockPending) return; // resumePendingInstall after unlock
        if (UpdateChecker.canInstall(this)) {
            java.io.File apk = pendingInstallFile;
            UpdateChecker.Release rel = pendingInstallRelease;
            pendingInstallFile = null;
            pendingInstallRelease = null;
            awaitingInstallPerm = false;
            toast("Downloaded \u2014 opening installer");
            UpdateChecker.savePendingState(this, VERSION, rel.version(), tab);
            try { startActivity(UpdateChecker.installIntent(this, apk)); }
            catch (Exception e) { toast("Installer failed: " + e.getMessage()); }
            return;
        }
        dialog().setTitle("Allow installing updates")
            .setMessage("The update is downloaded and verified ("
                    + Logic.formatUpdateBytes(pendingInstallFile.length())
                    + ") and kept on this phone. Android needs your "
                    + "permission for Aegis VPN to install it: tap Allow, "
                    + "turn on \"Allow from this source\", then come back "
                    + "\u2014 the installer opens by itself, nothing "
                    + "downloads again.")
            .setPositiveButton("Allow", (d, w) -> {
                awaitingInstallPerm = true;
                try {
                    startActivity(UpdateChecker.installPermissionIntent(this));
                } catch (Exception e) {
                    awaitingInstallPerm = false;
                    toast(e.getMessage());
                }
            })
            .setNegativeButton("Later", (d, w) -> toast(
                    "Download kept \u2014 tap Update now again when ready"))
            .show();
    }

    /** Returning from the install-permission screen (or unlocking):
     *  open the installer for the retained download, or honestly say
     *  permission is still off. Runs once per return, never loops. */
    private void resumePendingInstall(boolean fromUnlock) {
        if (lockPending) return;
        if (pendingInstallFile == null || pendingInstallRelease == null) {
            // Process death after download: restore verified pending
            // install from disk (re-verified size+SHA) instead of
            // forcing a re-download.
            java.io.File f = UpdateChecker.pendingInstallFile(this);
            UpdateChecker.Release r = UpdateChecker.pendingInstallRelease(this);
            if (f != null && r != null
                    && Logic.compareVersions(r.tag, VERSION) > 0) {
                pendingInstallFile = f; pendingInstallRelease = r;
                launchOrPromptInstall();
            }
            return;
        }
        if (fromUnlock) {
            // Download finished (or was kept) behind the lock: install
            // now, or prompt for permission now.
            launchOrPromptInstall();
            return;
        }
        if (UpdateChecker.canInstall(this)) {
            if (awaitingInstallPerm) launchOrPromptInstall();
            return;
        }
        if (!awaitingInstallPerm) return; // Later means later: no nagging
        awaitingInstallPerm = false;
        dialog().setTitle("Install permission still off")
            .setMessage("The downloaded update is still kept on this "
                    + "phone, but Android has not allowed Aegis VPN to "
                    + "install it yet. Allow it and come back \u2014 the "
                    + "installer opens by itself.")
            .setPositiveButton("Allow", (d, w) -> {
                awaitingInstallPerm = true;
                try {
                    startActivity(UpdateChecker.installPermissionIntent(this));
                } catch (Exception e) {
                    awaitingInstallPerm = false;
                    toast(e.getMessage());
                }
            })
            .setNegativeButton("Later", null).show();
    }

    /** Onboarding seen: mark onboarded AND this version as seen, so the
     *  next launch does not show a spurious What's New for the version
     *  the user just installed fresh. */
    private void finishOnboarding() {
        prefs.edit().putBoolean("onboarded", true)
                .putString("last_seen_version", VERSION).commit();
        consumePendingShowUpdate();
    }
    private void showOnboarding() {
        if (lockPending) { deferredLaunchPrompts = true; return; }
        onboardingPage(0);
    }

    private void onboardingPage(int page) {
        if (isFinishing() || isDestroyed()) return;
        if (lockPending) { deferredLaunchPrompts = true; return; }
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
            b.setNegativeButton("Skip", (d, w) -> finishOnboarding());
        } else {
            b.setPositiveButton("Get started", (d, w) -> {
                finishOnboarding();
                if (store.list().isEmpty()) protonGuide();
            });
            b.setNeutralButton("Watch guide video", (d, w) -> {
                finishOnboarding();
                playGuideVideo(R.raw.config_guide, "Get your free config");
            });
        }
        AlertDialog dlg = b.create();
        onboardingDialog = dlg;
        dlg.setOnDismissListener(d -> {
            if (onboardingDialog == dlg) onboardingDialog = null;
        });
        // Dismissing (back/outside) counts as seen — never nag again.
        dlg.setOnCancelListener(d -> finishOnboarding());
        showTracked(dlg);
    }
    private void showHelp() {
        dialog().setTitle("Help & FAQ")
            .setMessage("VPN will not connect?\n• Disconnect any other VPN (Android allows one at a time).\n• Allow the Android VPN permission.\n• Try Fastest server, or another country.\n\n"
                + "No internet / blocked?\nThat is Kill Switch protecting you so your real IP never leaks. On Home tap Reconnect, or tap the big Disconnect — restore internet button (also in the notification, widget and Quick Settings tile). Emergency: Settings → VPN → Aegis VPN → Block connections without VPN OFF.\n\n"
                + "Net breaks in other apps?\nEnable battery exemption + autostart guide in Settings → AUTOMATION.\n\n"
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
        Logic.UiState uiState = ctl.uiState();
        ProfileStore.Profile active = uiState == Logic.UiState.OFF
                ? store.byId(store.activeId()) : currentProfile();
        long age = ctl.handshakeAgeSec();
        Statistics st = ctl.statistics();
        String data = st == null ? "—"
                : "↓ " + Logic.formatBytes(st.totalRx())
                + "   ↑ " + Logic.formatBytes(st.totalTx());
        String ep = active == null ? null : Logic.configValue(active.conf, "Endpoint");
        dialog().setTitle("Connection details")
            .setMessage("Status: " + stateLabel(uiState)
                + "\nProtocol: WireGuard (UDP)"
                + "\nServer" + (uiState == Logic.UiState.OFF
                        ? " (selected)" : " (current)") + ": "
                    + (active == null ? "none selected"
                    : active.name + (active.country.isEmpty() ? "" : " — " + active.country))
                + "\nEndpoint: " + Logic.maskEndpoint(ep)
                + "\nHandshake: " + (age < 0 ? "none yet" : age + "s ago")
                + "\nSession data: " + data
                + "\n" + effectiveDnsText()
                + "\n" + killSwitchArmedText(false)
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
                evaluateWifiNow();
                refreshWifiStatus();
                manageTrusted();
            })
            .setNegativeButton("Close", null).show();
    }

    private void diagnostics() {
        ProfileStore.Profile active = store.byId(store.activeId());
        ProfileStore.Profile current = currentProfile();
        String report = "Aegis VPN diagnostics\n"
                + "Version: " + VERSION + "\n"
                + "Device ID: " + deviceId() + "\n"
                + "Android: " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")\n"
                + "Servers saved: " + store.list().size() + "\n"
                + "Selected server: " + (active == null ? "none"
                    : active.name + " (" + active.country + ") endpoint "
                    + Logic.maskEndpoint(Logic.configValue(active.conf, "Endpoint"))) + "\n"
                + "Current server: " + (current == null ? "none" : current.name) + "\n"
                + "State: " + stateLabel(ctl.uiState())
                + "  Tunnel up: " + ctl.isTunnelUp() + "  Blocked: " + ctl.isBlocked() + "\n"
                + killSwitchArmedText(false)
                + "  Always-on: " + ctl.isAlwaysOn() + "  Lockdown: " + ctl.isLockdown() + "\n"
                + "Handshake age: " + ctl.handshakeAgeSec() + "s\n"
                + "Network: " + ctl.networkType() + "\n"
                + effectiveDnsText()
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
            // No EXTRA_OUTPUT to MediaStore: the photo (private key!)
            // never enters the gallery. Camera returns a thumbnail,
            // which is written to cacheDir, decoded, then deleted.
            deleteQrCamFile();
            Intent i = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
            startActivityForResult(i, REQ_QR_CAM);
        } catch (Exception e) {
            toast("Camera not available: " + e.getMessage()
                    + " — use QR image import instead");
        }
    }

    private interface NumCb { void onValue(int v); }

    private void numberDialog(String title, int current, int min, int max, NumCb cb) {
        EditText input = styledInput("Number", String.valueOf(current));
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setSelection(input.getText().length());
        LinearLayout box = dialogBox();
        box.addView(tv("Allowed: " + min + "–" + max
                + " (values outside are clamped to this range).",
                13, Ui.MUTED, false));
        box.addView(input);
        AlertDialog dlg = dialog().setTitle(title).setView(scrollable(box))
                .setPositiveButton("Save", null)
                .setNegativeButton("Cancel", null).create();
        dlg.setOnShowListener(d -> dlg.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String raw = input.getText().toString().trim();
                    int val;
                    try {
                        val = Integer.parseInt(raw);
                    } catch (Exception e) {
                        toast("Enter a whole number between " + min + " and " + max);
                        return; // dialog stays open for correction
                    }
                    int clamped = Math.max(min, Math.min(max, val));
                    if (clamped != val)
                        toast("Clamped to " + clamped + " (allowed " + min + "–" + max + ")");
                    cb.onValue(clamped);
                    toast("Saved — applies on next connect");
                    dlg.dismiss();
                }));
        showTracked(dlg);
    }
}
