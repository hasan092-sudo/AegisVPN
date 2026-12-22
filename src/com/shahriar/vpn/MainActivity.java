package com.shahriar.vpn;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.VpnService;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.wireguard.android.backend.Statistics;
import com.wireguard.config.Config;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int REQ_VPN = 1, REQ_FILE = 2, REQ_QR = 3;
    private static final int BG = 0xFF0B0F1A, CARD = 0xFF141B2D, ACCENT = 0xFF2EE6A8,
            ACCENT2 = 0xFF38BDF8, TEXT = 0xFFF2F5FA, MUTED = 0xFF93A1B8, DANGER = 0xFFFF5C6C;

    private ProfileStore store;
    private VpnController ctl;
    private TextView statusText, profileText, statsText, ipText, killStatus, alwaysOnText;
    private Button connectBtn;
    private LinearLayout profileList;
    private Switch killSwitch;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean polling = false;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        store = new ProfileStore(this);
        ctl = VpnController.get(this);
        ctl.setListener(() -> ui.post(this::refresh));
        buildUi();
        refresh();
        startPolling();
    }

    @Override protected void onResume() { super.onResume(); refresh(); }
    @Override protected void onDestroy() { polling = false; super.onDestroy(); }

    // ---------- UI construction ----------
    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private GradientDrawable cardBg(int color, int radius) {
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

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(cardBg(CARD, 20));
        c.setPadding(dp(18), dp(16), dp(18), dp(16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(8), 0, dp(8));
        parent.addView(c, lp);
        return c;
    }

    private Button btn(String s, int bg, int fg) {
        Button b = new Button(this);
        b.setText(s); b.setTextColor(fg); b.setTextSize(15);
        b.setBackground(cardBg(bg, 14));
        b.setAllCaps(false);
        b.setMinHeight(dp(52));
        return b;
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(28), dp(20), dp(32));
        scroll.addView(root);

        TextView title = tv("Shahriar VPN", 30, TEXT, true);
        root.addView(title);
        root.addView(tv("Your own VPN — your real IP never leaks", 14, MUTED, false));

        // Status + big connect button
        LinearLayout statusCard = card(root);
        statusText = tv("Disconnected", 22, TEXT, true);
        statusText.setGravity(Gravity.CENTER);
        statusCard.addView(statusText);
        profileText = tv("No profile yet — import one below", 14, MUTED, false);
        profileText.setGravity(Gravity.CENTER);
        statusCard.addView(profileText);

        connectBtn = new Button(this);
        connectBtn.setAllCaps(false);
        connectBtn.setTextSize(20);
        connectBtn.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(190), dp(190));
        clp.gravity = Gravity.CENTER_HORIZONTAL;
        clp.setMargins(0, dp(18), 0, dp(10));
        statusCard.addView(connectBtn, clp);
        connectBtn.setOnClickListener(v -> onConnectTap());

        statsText = tv("", 14, MUTED, false);
        statsText.setGravity(Gravity.CENTER);
        statusCard.addView(statsText);

        // Kill switch card
        LinearLayout killCard = card(root);
        LinearLayout killRow = new LinearLayout(this);
        killRow.setOrientation(LinearLayout.HORIZONTAL);
        killRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout killTexts = new LinearLayout(this);
        killTexts.setOrientation(LinearLayout.VERTICAL);
        killTexts.addView(tv("Kill Switch", 18, TEXT, true));
        killTexts.addView(tv("If the VPN drops or you disconnect, all internet is blocked so your real IP never shows",
                13, MUTED, false));
        killRow.addView(killTexts, new LinearLayout.LayoutParams(0, -2, 1f));
        killSwitch = new Switch(this);
        killSwitch.setChecked(ctl.isKillSwitchOn());
        killSwitch.setOnCheckedChangeListener((v, on) -> {
            if (VpnService.prepare(this) != null && on) {
                startActivityForResult(VpnService.prepare(this), REQ_VPN);
            }
            ctl.setKillSwitch(on);
            toast(on ? "Kill Switch ON — fail-closed from now"
                     : "Kill Switch OFF — internet unblocked");
            refresh();
        });
        killRow.addView(killSwitch);
        killCard.addView(killRow);
        killStatus = tv("", 14, DANGER, true);
        killCard.addView(killStatus);
        Button alwaysBtn = btn("Open Android VPN settings (Always-on + Block)", 0xFF1E2A44, ACCENT2);
        alwaysBtn.setOnClickListener(v -> {
            try { startActivity(new Intent(Settings.ACTION_VPN_SETTINGS)); }
            catch (Exception e) { toast("Could not open settings: " + e.getMessage()); }
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, -2);
        alp.setMargins(0, dp(12), 0, 0);
        killCard.addView(alwaysBtn, alp);
        alwaysOnText = tv("", 13, MUTED, false);
        killCard.addView(alwaysOnText);

        // Import card
        LinearLayout importCard = card(root);
        importCard.addView(tv("Import profile", 18, TEXT, true));
        importCard.addView(tv("Add a WireGuard .conf file from Proton free or your own server. "
                + "The file contains your private key — never share it.", 13, MUTED, false));
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        Button fileBtn = btn(".conf file", ACCENT, 0xFF06231A);
        fileBtn.setOnClickListener(v -> pickFile("text/*", REQ_FILE));
        Button pasteBtn = btn("Paste config", 0xFF1E2A44, TEXT);
        pasteBtn.setOnClickListener(v -> pasteDialog());
        Button qrBtn = btn("QR image", 0xFF1E2A44, TEXT);
        qrBtn.setOnClickListener(v -> pickFile("image/*", REQ_QR));
        row1.addView(fileBtn, weightLp()); row1.addView(pasteBtn, weightLp());
        row1.addView(qrBtn, weightLp());
        importCard.addView(row1);
        Button guideBtn = btn("How to get a Proton free .conf?", 0xFF1E2A44, ACCENT2);
        guideBtn.setOnClickListener(v -> protonGuide());
        importCard.addView(guideBtn, alp);

        // Profiles
        LinearLayout profilesCard = card(root);
        profilesCard.addView(tv("My profiles", 18, TEXT, true));
        profileList = new LinearLayout(this);
        profileList.setOrientation(LinearLayout.VERTICAL);
        profilesCard.addView(profileList);

        // IP check
        LinearLayout ipCard = card(root);
        ipCard.addView(tv("What IP am I showing now?", 18, TEXT, true));
        ipText = tv("Not checked yet", 15, MUTED, false);
        ipCard.addView(ipText);
        Button ipBtn = btn("Check my IP", ACCENT, 0xFF06231A);
        ipBtn.setOnClickListener(v -> checkIp());
        ipCard.addView(ipBtn, alp);

        Button toolsBtn = btn("🛡 Tools & Tests — Kill Switch proof, leak & speed test",
                ACCENT, 0xFF06231A);
        toolsBtn.setOnClickListener(v ->
                startActivity(new Intent(this, ToolsActivity.class)));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.setMargins(0, dp(8), 0, dp(12));
        root.addView(toolsBtn, tlp);

        root.addView(tv("No ads, no tracking. Profiles stay only on this phone.",
                12, MUTED, false));
        setContentView(scroll);
    }

    private LinearLayout.LayoutParams weightLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(dp(4), dp(12), dp(4), 0);
        return lp;
    }

    // ---------- State / refresh ----------
    private void refresh() {
        boolean up = ctl.isTunnelUp();
        boolean blocked = ctl.isBlocked();
        ProfileStore.Profile active = store.byId(store.activeId());
        if (killSwitch != null && killSwitch.isChecked() != ctl.isKillSwitchOn())
            killSwitch.setChecked(ctl.isKillSwitchOn());

        if (up) {
            statusText.setText("Connected ✓");
            statusText.setTextColor(ACCENT);
            connectBtn.setText("Disconnect");
            connectBtn.setTextColor(0xFF06231A);
            connectBtn.setBackground(circle(ACCENT));
        } else if (blocked) {
            statusText.setText("Blocked by Kill Switch 🛡");
            statusText.setTextColor(DANGER);
            connectBtn.setText("Reconnect");
            connectBtn.setTextColor(TEXT);
            connectBtn.setBackground(circle(0xFF3A1620));
        } else {
            statusText.setText("Disconnected");
            statusText.setTextColor(TEXT);
            connectBtn.setText("Connect");
            connectBtn.setTextColor(0xFF06231A);
            connectBtn.setBackground(circle(ACCENT2));
        }
        profileText.setText(active == null
                ? "No profile yet — import one below"
                : active.name + (active.country.isEmpty() ? "" : "  •  " + active.country)
                  + endpointSuffix(active));
        killStatus.setText(blocked
                ? "Kill Switch is blocking your internet. Reconnect, "
                  + "or turn the Kill Switch off above to unblock."
                : (store.prefs().getBoolean("kill_revoked", false)
                   ? "Warning: another VPN or the system removed the Kill Switch — "
                     + "enable Block connections without VPN in Android settings." : ""));
        alwaysOnText.setText("Android Always-on: " + (ctl.isAlwaysOn() ? "ON ✓" : "OFF")
                + "   •   Block without VPN: " + (ctl.isLockdown() ? "ON ✓" : "OFF")
                + "\nFor best protection keep both ON (button above).");
        if (ctl.lastError() != null && !up)
            statsText.setText("Last error: " + ctl.lastError());
        renderProfiles(active);
    }

    private GradientDrawable circle(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        g.setStroke(dp(3), 0x33FFFFFF);
        return g;
    }

    private String endpointSuffix(ProfileStore.Profile p) {
        String ep = Logic.configValue(p.conf, "Endpoint");
        String dns = Logic.configValue(p.conf, "DNS");
        StringBuilder sb = new StringBuilder();
        if (ep != null) sb.append("\nServer: ").append(ep);
        if (dns != null) sb.append("  •  DNS: ").append(dns);
        return sb.toString();
    }

    private void renderProfiles(ProfileStore.Profile active) {
        profileList.removeAllViews();
        List<ProfileStore.Profile> all = store.list();
        if (all.isEmpty()) {
            profileList.addView(tv("No profiles added yet.", 14, MUTED, false));
            return;
        }
        for (ProfileStore.Profile p : all) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(cardBg(0xFF1A2338, 14));
            row.setPadding(dp(14), dp(10), dp(8), dp(10));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(0, dp(5), 0, dp(5));
            boolean isActive = active != null && active.id.equals(p.id);
            TextView label = tv((isActive ? "● " : "○ ") + p.name
                    + (p.country.isEmpty() ? "" : " — " + p.country),
                    16, isActive ? ACCENT : TEXT, isActive);
            row.addView(label, new LinearLayout.LayoutParams(0, -2, 1f));
            Button menu = btn("⋮", 0xFF24304D, TEXT);
            menu.setMinWidth(dp(48));
            menu.setOnClickListener(v -> profileMenu(p));
            row.addView(menu);
            row.setOnClickListener(v -> { store.setActive(p.id); refresh(); });
            profileList.addView(row, lp);
        }
    }

    private void startPolling() {
        polling = true;
        Executors.newSingleThreadExecutor().execute(() -> {
            while (polling) {
                try {
                    if (ctl.isTunnelUp()) {
                        Statistics s = ctl.statistics();
                        if (s != null) {
                            long hs = 0;
                            for (com.wireguard.crypto.Key k : s.peers()) {
                                Statistics.PeerStats ps = s.peer(k);
                                if (ps != null) hs = Math.max(hs, ps.latestHandshakeEpochMillis());
                            }
                            long started = ctl.sessionStartMs();
                            String session = started > 0
                                    ? "\nSession: " + ((System.currentTimeMillis() - started) / 60000)
                                      + " min" : "";
                            String text = "Downloaded: " + Logic.formatBytes(s.totalRx())
                                    + "   •   Uploaded: " + Logic.formatBytes(s.totalTx())
                                    + "\nLast handshake: "
                                    + Logic.handshakeAge(hs, System.currentTimeMillis()) + session;
                            ui.post(() -> statsText.setText(text));
                        }
                    }
                    Thread.sleep(1000);
                } catch (Exception ignored) { }
            }
        });
    }

    // ---------- Actions ----------
    private void onConnectTap() {
        if (ctl.isTunnelUp()) { ctl.disconnect(); refresh(); return; }
        ProfileStore.Profile active = store.byId(store.activeId());
        if (active == null) {
            toast("Import a profile first");
            return;
        }
        Intent consent = VpnService.prepare(this);
        if (consent != null) {
            startActivityForResult(consent, REQ_VPN);
            toast("Allow the Android VPN permission, then tap Connect again");
            return;
        }
        statusText.setText("Connecting…");
        ctl.connect(active);
    }

    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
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

    private void pasteDialog() {
        EditText input = new EditText(this);
        input.setHint("[Interface]\nPrivateKey = ...\n[Peer]\n...");
        input.setMinLines(8);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        new AlertDialog.Builder(this)
                .setTitle("Paste WireGuard config")
                .setView(input)
                .setPositiveButton("Import", (d, w) -> importConf(input.getText().toString()))
                .setNegativeButton("Cancel", null)
                .show();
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
        EditText nameIn = new EditText(this);
        nameIn.setText(guessed.isEmpty() ? "My VPN" : guessed + " VPN");
        EditText countryIn = new EditText(this);
        countryIn.setText(guessed);
        countryIn.setHint("Country (e.g. Singapore)");
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(tv("Profile name", 13, MUTED, false)); box.addView(nameIn);
        box.addView(tv("Country", 13, MUTED, false)); box.addView(countryIn);
        new AlertDialog.Builder(this)
                .setTitle("Save profile")
                .setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    try {
                        ProfileStore.Profile p = store.add(
                                nameIn.getText().toString().trim(),
                                countryIn.getText().toString().trim(), conf);
                        store.setActive(p.id);
                        toast("Profile added ✓ Now tap Connect");
                        refresh();
                    } catch (Exception e) { toast("Save failed: " + e.getMessage()); }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void profileMenu(ProfileStore.Profile p) {
        String[] items = {"Select", "Rename / country", "Exclude apps from VPN", "Delete"};
        new AlertDialog.Builder(this)
                .setTitle(p.name)
                .setItems(items, (d, which) -> {
                    if (which == 0) { store.setActive(p.id); refresh(); }
                    else if (which == 1) renameDialog(p);
                    else if (which == 2) splitTunnelDialog(p);
                    else new AlertDialog.Builder(this)
                            .setTitle("Delete profile?")
                            .setMessage(p.name + " profile will be deleted.")
                            .setPositiveButton("Delete", (dd, w) -> {
                                if (ctl.isTunnelUp() && p.id.equals(ctl.currentProfileId()))
                                    ctl.disconnect();
                                store.delete(p); refresh();
                            })
                            .setNegativeButton("Cancel", null).show();
                }).show();
    }

    private void renameDialog(ProfileStore.Profile p) {
        EditText nameIn = new EditText(this); nameIn.setText(p.name);
        EditText countryIn = new EditText(this); countryIn.setText(p.country);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(tv("Name", 13, MUTED, false)); box.addView(nameIn);
        box.addView(tv("Country", 13, MUTED, false)); box.addView(countryIn);
        new AlertDialog.Builder(this).setTitle("Rename / country").setView(box)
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
            ui.post(() -> new AlertDialog.Builder(this)
                    .setTitle("Apps that bypass the VPN")
                    .setMultiChoiceItems(names.toArray(new String[0]), checked,
                            (d, which, isChecked) -> checked[which] = isChecked)
                    .setPositiveButton("Save", (d, w) -> {
                        List<String> sel = new ArrayList<>();
                        for (int i = 0; i < pkgs.size(); i++) if (checked[i]) sel.add(pkgs.get(i));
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
        new AlertDialog.Builder(this)
                .setTitle("How to get a Proton free .conf")
                .setMessage("1. Create a free account at account.protonvpn.com (no card needed).\n\n"
                        + "2. Go to Downloads → WireGuard configuration.\n\n"
                        + "3. Pick a country (free: Singapore, Japan, USA, Canada and more), "
                        + "platform Android, then Create/Download — the .conf file downloads.\n\n"
                        + "4. Come back here and pick that file with the “.conf file” button.\n\n"
                        + "5. Tap Connect. With Kill Switch ON, your real IP will not leak even if the VPN drops.\n\n"
                        + "Remember: the .conf file contains your private key — never share it.")
                .setPositiveButton("Got it", null)
                .show();
    }

    private void checkIp() {
        ipText.setText("Checking…");
        Executors.newSingleThreadExecutor().execute(() -> {
            String result;
            try {
                HttpURLConnection c = (HttpURLConnection)
                        new URL("https://ipapi.co/json/").openConnection();
                c.setConnectTimeout(10000); c.setReadTimeout(10000);
                c.setRequestProperty("User-Agent", "ShahriarVPN/1.0.0");
                StringBuilder sb = new StringBuilder();
                try (BufferedReader r = new BufferedReader(new InputStreamReader(
                        c.getInputStream(), StandardCharsets.UTF_8))) {
                    String line; while ((line = r.readLine()) != null) sb.append(line);
                }
                String json = sb.toString();
                String ip = jsonField(json, "ip"), country = jsonField(json, "country_name"),
                        city = jsonField(json, "city"), org = jsonField(json, "org");
                result = "IP: " + ip + "\nCountry: " + country
                        + (city.isEmpty() ? "" : " (" + city + ")")
                        + (org.isEmpty() ? "" : "\nNetwork: " + org);
            } catch (Exception e) {
                result = "IP check failed — no internet, or Kill Switch is blocking. ("
                        + e.getMessage() + ")";
            }
            String r = result;
            ui.post(() -> ipText.setText(r));
        });
    }

    private static String jsonField(String json, String key) {
        String pat = "\"" + key + "\"";
        int i = json.indexOf(pat);
        if (i < 0) return "";
        int colon = json.indexOf(':', i + pat.length());
        int q1 = json.indexOf('"', colon);
        int q2 = json.indexOf('"', q1 + 1);
        return (q1 < 0 || q2 < 0) ? "" : json.substring(q1 + 1, q2);
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
