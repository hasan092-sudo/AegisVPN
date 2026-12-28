package com.shahriar.vpn;

import com.wireguard.config.Config;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

public final class TestMain {
    static int passed = 0;
    static void check(boolean cond, String name) {
        if (!cond) throw new AssertionError("FAIL: " + name);
        passed++; System.out.println("ok - " + name);
    }

    // Sample shaped like a Proton free WireGuard download (keys are dummies).
    static final String CONF =
            "[Interface]\n"
            + "PrivateKey = YAnz5TF+lXXJte14tji3zlMNq+hd2rYUIgJBgB3fBmk=\n"
            + "Address = 10.2.0.2/32\n"
            + "DNS = 10.2.0.1\n\n"
            + "[Peer]\n"
            + "PublicKey = HIgo9xNzJMWLKASShiTqIybxZ0U3wGLiUeJ1PKf8ykw=\n"
            + "AllowedIPs = 0.0.0.0/0, ::/0\n"
            + "Endpoint = sg-free-01.protonvpn.net:51820\n"
            + "PersistentKeepalive = 25\n";

    public static void main(String[] args) throws Exception {
        // Kill switch: fail-closed truth table
        check(Logic.killAction(true, false, false) == Logic.KillAction.BLOCK_TRAFFIC,
                "kill on + tunnel down = block");
        check(Logic.killAction(true, true, false) == Logic.KillAction.NONE,
                "kill on + tunnel up = normal");
        check(Logic.killAction(false, false, false) == Logic.KillAction.NONE,
                "kill off + tunnel down = normal (user choice)");
        check(Logic.killAction(true, false, true) == Logic.KillAction.UNBLOCK,
                "explicit disarm unblocks");
        check(Logic.killAction(false, false, true) == Logic.KillAction.UNBLOCK,
                "disarm always unblocks");

        // Config recognition + extraction
        check(Logic.looksLikeWireGuardConfig(CONF), "proton-like conf recognized");
        check(!Logic.looksLikeWireGuardConfig("hello world"), "junk rejected");
        check(!Logic.looksLikeWireGuardConfig(null), "null rejected");
        check("sg-free-01.protonvpn.net:51820".equals(Logic.configValue(CONF, "Endpoint")),
                "endpoint extracted");
        check("10.2.0.1".equals(Logic.configValue(CONF, "DNS")), "dns extracted");

        // Official WireGuard parser accepts the sample (real library, not a stub)
        Config c = Config.parse(new ByteArrayInputStream(CONF.getBytes(StandardCharsets.UTF_8)));
        check(c.getPeers().size() == 1, "wireguard parser: one peer");
        check(c.getInterface().getDnsServers().size() == 1, "wireguard parser: dns parsed");

        // Split tunnel rewrite round-trips through the real parser
        String split = Logic.withExcludedApps(CONF, Arrays.asList("com.example.bank", "org.test.app"));
        check(Logic.excludedApps(split).size() == 2, "excluded apps written");
        Config c2 = Config.parse(new ByteArrayInputStream(split.getBytes(StandardCharsets.UTF_8)));
        check(c2.getInterface().getExcludedApplications().contains("com.example.bank"),
                "wireguard parser sees excluded apps");
        String cleared = Logic.withExcludedApps(split, Arrays.asList());
        check(Logic.excludedApps(cleared).isEmpty(), "excluded apps cleared");
        String replaced = Logic.withExcludedApps(split, Arrays.asList("com.only.one"));
        check(Logic.excludedApps(replaced).equals(Arrays.asList("com.only.one")),
                "excluded apps replaced, not duplicated");

        // Formatting helpers
        check("512 B".equals(Logic.formatBytes(512)), "bytes B");
        check("1.5 KB".equals(Logic.formatBytes(1536)), "bytes KB");
        check("1.0 GB".equals(Logic.formatBytes(1073741824L)), "bytes GB");
        check(Logic.handshakeAge(0, 1000).contains("handshake"), "handshake never");
        check(Logic.handshakeAge(1000, 3000).equals("just now"), "handshake just now");
        check(Logic.handshakeAge(0, 0).length() > 0, "handshake text nonempty");

        // Country guessing for labels
        check("Singapore".equals(Logic.guessCountry("sg-free-01.protonvpn.net:51820")),
                "guess singapore");
        check("Japan".equals(Logic.guessCountry("jp-free-02.example:51820")), "guess japan");
        check("".equals(Logic.guessCountry("203.0.113.7:51820")), "guess unknown empty");


        // Settings application (DNS/MTU/keepalive/LAN/IPv6) via real parser
        String tuned = Logic.applySettings(CONF, "94.140.14.14, 94.140.15.15", 1280, 25, false, true);
        check("94.140.14.14, 94.140.15.15".equals(Logic.configValue(tuned, "DNS")), "dns override");
        check("1280".equals(Logic.configValue(tuned, "MTU")), "mtu set");
        check("25".equals(Logic.configValue(tuned, "PersistentKeepalive")), "keepalive set");
        Config c3 = Config.parse(new ByteArrayInputStream(tuned.getBytes(StandardCharsets.UTF_8)));
        check(c3.getInterface().getDnsServers().size() == 2, "parser sees adguard dns pair");
        String lan = Logic.applySettings(CONF, "", 0, 0, true, true);
        String allowed = Logic.configValue(lan, "AllowedIPs");
        check(allowed != null && allowed.contains("::/0") && !allowed.startsWith("0.0.0.0/0"),
                "lan bypass routes + ipv6 block");
        Config c4 = Config.parse(new ByteArrayInputStream(lan.getBytes(StandardCharsets.UTF_8)));
        check(c4.getPeers().get(0).getAllowedIps().size() > 10, "parser sees lan bypass routes");
        String noV6 = Logic.applySettings(
                CONF.replace("0.0.0.0/0, ::/0", "0.0.0.0/0"), "", 0, 0, false, true);
        check(Logic.configValue(noV6, "AllowedIPs").contains("::/0"), "ipv6 forced into tunnel");
        String untouched = Logic.applySettings(CONF, "", 0, 0, false, false);
        check("10.2.0.1".equals(Logic.configValue(untouched, "DNS")), "defaults untouched");

        // Trusted Wi-Fi matching
        check(Logic.isTrustedSsid("\"HomeWifi\"", Arrays.asList("HomeWifi")), "trusted ssid quoted");
        check(!Logic.isTrustedSsid("CafeWifi", Arrays.asList("HomeWifi")), "untrusted ssid");
        check(!Logic.isTrustedSsid(null, Arrays.asList("HomeWifi")), "null ssid untrusted");
        check(Logic.healthScore(5, 40, 100000) >= 90, "health fresh high");
        check(Logic.healthScore(300, 400, 0) < 40, "health stale low");
        check(Logic.healthScore(-1, 40, 1000) == 0, "health no handshake zero");
        check(Logic.backoffSeconds(0) == 5 && Logic.backoffSeconds(3) == 40
                && Logic.backoffSeconds(9) == 60, "backoff capped");
        check(Logic.validDnsList("1.1.1.1, 1.0.0.1"), "custom dns valid");
        check(!Logic.validDnsList("999.1.1.1"), "custom dns invalid octet");
        check(!Logic.validDnsList("dns.example"), "custom dns hostname rejected");
        check(Logic.compareVersions("v1.3.0","1.2.0")>0, "version newer");
        check(Logic.compareVersions("v1.3.0","1.3.0")==0, "version equal");
        check(Logic.compareVersions("v1.2.9","1.3.0")<0, "version older");
        check(Logic.pauseRemainingMs(10000,4000)==6000, "pause remaining");
        check(Logic.pauseRemainingMs(1000,4000)==0, "pause expired");
        check(Logic.dataAlertDue(600L*1024*1024,500,-1,10), "data alert due");
        check(!Logic.dataAlertDue(600L*1024*1024,500,10,10), "data alert once/day");
        check(!Logic.dataAlertDue(10,0,-1,10), "data alert off");
        check(Logic.chooseMtu(new int[]{1280,1420,1500},new boolean[]{true,true,false})==1420,"mtu choose");
        check(Logic.chooseMtu(new int[]{1500},new boolean[]{false})==1280,"mtu fallback");
        check(Logic.matchesSearch("USA VPN United States","usa"),"search match");
        check(!Logic.matchesSearch("USA VPN","japan"),"search no match");

        // v1.4 auto-detect server from config
        java.util.function.Function<String,String> confEp = ep -> CONF.replace(
                "sg-free-01.protonvpn.net:51820", ep);
        Logic.Detected dUs = Logic.detectServer(confEp.apply("us-free-1.protonvpn.net:51820"), "us-free-1.conf");
        check("USA".equals(dUs.country) && "US".equals(dUs.code), "detect US country+code");
        check("US-FREE#1".equals(dUs.serverLabel), "detect US-FREE#1 label");
        check("USA · US-FREE#1".equals(dUs.suggestedName), "detect suggested name USA");
        check("Proton VPN".equals(dUs.provider), "detect provider Proton");
        String[][] proton = {
            {"sg-free-01.protonvpn.net:51820","Singapore","SG"},
            {"jp-free-02.protonvpn.net:51820","Japan","JP"},
            {"ca-free-03.protonvpn.net:51820","Canada","CA"},
            {"nl-free-04.protonvpn.net:51820","Netherlands","NL"},
            {"ch-free-05.protonvpn.net:51820","Switzerland","CH"},
            {"ro-free-06.protonvpn.net:51820","Romania","RO"},
            {"pl-free-07.protonvpn.net:51820","Poland","PL"},
            {"no-free-08.protonvpn.net:51820","Norway","NO"},
            {"mx-free-09.protonvpn.net:51820","Mexico","MX"}};
        for (String[] e : proton) {
            Logic.Detected d = Logic.detectServer(confEp.apply(e[0]), null);
            check(e[1].equals(d.country) && e[2].equals(d.code), "detect proton " + e[2]);
        }
        Logic.Detected dFile = Logic.detectServer(confEp.apply("203.0.113.9:51820"),
                "Shahriar-Singapore.conf");
        check("Singapore".equals(dFile.country), "detect from filename");
        Logic.Detected dComment = Logic.detectServer(
                "# Proton VPN Japan Tokyo\n" + confEp.apply("203.0.113.9:51820"), null);
        check("Japan".equals(dComment.country), "detect from comment");
        Logic.Detected dCity = Logic.detectServer(confEp.apply("tokyo1.example.net:51820"), null);
        check("Japan".equals(dCity.country), "detect from city hostname");
        Logic.Detected dIp = Logic.detectServer(confEp.apply("203.0.113.7:51820"), "my.conf");
        check(!dIp.known() && dIp.country.isEmpty(), "unknown IP not guessed");
        check(dIp.suggestedName.contains("203.0.113.7"), "unknown name shows endpoint");
        Logic.Detected dHost = Logic.detectServer(confEp.apply("vpn.example.org:51820"), null);
        check(!dHost.known(), "unknown hostname not guessed");
        check(Logic.isIpAddress("203.0.113.7") && !Logic.isIpAddress("us-free-1.protonvpn.net"),
                "isIpAddress");
        check("us-free-1.protonvpn.net".equals(
                Logic.endpointHost("us-free-1.protonvpn.net:51820")), "endpoint host");
        check(Logic.isDuplicate(CONF, CONF), "duplicate same config");
        check(!Logic.isDuplicate(CONF, confEp.apply("jp-free-02.protonvpn.net:51820")),
                "different endpoint not duplicate");
        check(!Logic.isDuplicate(CONF, CONF.replace(
                "HIgo9xNzJMWLKASShiTqIybxZ0U3wGLiUeJ1PKf8ykw=",
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")),
                "different key not duplicate");
        check("SG".equals(Logic.codeForCountry("Singapore")), "code for country");
        check(Logic.countryNames().length >= 40, "country picker list");
        check("USA".equals(Logic.guessCountry("us-free-1.protonvpn.net:51820")), "guess USA");
        // v1.4.1 state -> actions: disconnect/restore in every non-off state
        for (Logic.UiState st : new Logic.UiState[]{Logic.UiState.CONNECTED,
                Logic.UiState.RECONNECTING, Logic.UiState.BLOCKED, Logic.UiState.PAUSED})
            check(Logic.hasDisconnectRestore(st), "disconnect/restore in " + st);
        check(!Logic.hasDisconnectRestore(Logic.UiState.OFF), "off has connect only");
        check(Logic.actionsFor(Logic.UiState.BLOCKED).contains(Logic.UiAction.RECONNECT),
                "blocked has reconnect");
        check(Logic.actionsFor(Logic.UiState.BLOCKED).size() == 2, "blocked two big actions");
        check(Logic.actionsFor(Logic.UiState.PAUSED).contains(Logic.UiAction.RESUME),
                "paused has resume");
        check(Logic.actionsFor(Logic.UiState.CONNECTED).contains(Logic.UiAction.PAUSE),
                "connected has pause");
        check("Disconnect — restore internet".equals(
                Logic.actionLabel(Logic.UiAction.DISCONNECT_RESTORE)), "restore label clear");
        check("Reconnect".equals(Logic.actionLabel(Logic.UiAction.RECONNECT)), "reconnect label");
        // v1.5.0 bug-audit regressions
        check(Logic.countryRank("Singapore") < Logic.countryRank("USA"),
                "singapore nearer than usa from BD");
        check(Logic.candidateScore(-1, Long.MAX_VALUE, "Singapore")
                < Logic.candidateScore(-1, Long.MAX_VALUE, "USA"),
                "no ping: failover prefers near server, not blind USA");
        check(Logic.candidateScore(40, 0, "USA")
                < Logic.candidateScore(-1, Long.MAX_VALUE, "Singapore"),
                "fresh measured ping beats distance guess");
        check(Logic.candidateScore(40, 7L*3600_000L, "USA") > 1000,
                "stale ping ignored");
        check(Logic.pingFresh(1000, 1000 + 3600_000L), "ping fresh within 6h");
        check(!Logic.pingFresh(1000, 1000 + 7L*3600_000L), "ping stale after 6h");
        check(Logic.farServerWarning("USA", true), "far server warning USA+near exists");
        check(!Logic.farServerWarning("Singapore", true), "no warning for singapore");
        check(!Logic.farServerWarning("USA", false), "no warning without near profile");
        check(Logic.chooseMtu(new int[]{1280,1420,1500},
                new boolean[]{true,true,true}) == 1420, "mtu choice capped at 1420");
        String mtu1420 = Logic.applySettings(CONF, "", 1420, 25, false, true);
        check("1420".equals(Logic.configValue(mtu1420, "MTU")), "auto mtu 1420 applied");
        // v1.5.1 second-audit regressions
        String twoPeers = CONF + "\n[Peer]\n"
            + "PublicKey = YAnz5TF+lXXJte14tji3zlMNq+hd2rYUIgJBgB3fBmk=\n"
            + "PresharedKey = HIgo9xNzJMWLKASShiTqIybxZ0U3wGLiUeJ1PKf8ykw=\n"
            + "AllowedIPs = 0.0.0.0/0\n"
            + "Endpoint = [2001:db8::1]:51820\n";
        String applied = Logic.applySettings(twoPeers, "", 1420, 25, false, true);
        check(applied.split("PersistentKeepalive = 25", -1).length - 1 == 2,
                "keepalive applied to BOTH peers");
        check(applied.split("::/0").length - 1 >= 2,
                "ipv6 block appended to BOTH peers");
        Config cp = Config.parse(new ByteArrayInputStream(
                applied.getBytes(StandardCharsets.UTF_8)));
        check(cp.getPeers().size() == 2, "multi-peer + preshared + ipv6 endpoint parses");
        String lan2 = Logic.applySettings(twoPeers, "", 0, 0, true, true);
        check(lan2.split("172.32.0.0/11", -1).length - 1 == 2,
                "lan bypass applied to BOTH peers");
        check(Logic.configProblem(CONF) == null, "good config no problem");
        check(Logic.configProblem(CONF.replace(
                "Endpoint = sg-free-01.protonvpn.net:51820\n", "")) != null,
                "missing endpoint rejected at import");
        check(Logic.configProblem(CONF.replace("Address = 10.2.0.2/32\n", "")) != null,
                "missing address rejected at import");
        check(Logic.configProblem(CONF.replace(
                "AllowedIPs = 0.0.0.0/0, ::/0\n", "")) != null,
                "missing allowedips rejected at import");
        check("2001:db8::1".equals(Logic.endpointHost("[2001:db8::1]:51820")),
                "ipv6 endpoint host parsed");
        check(Logic.isIpAddress("2001:db8::1"), "ipv6 literal recognised");
        check(!Logic.validDnsList("1.1.1.999"), "dns octet range checked");
        check(!Logic.validDnsList("1.1.1"), "dns needs 4 octets");
        check(Logic.compareVersions("v1.5.1", "1.5.0") > 0, "version compare v-prefix");
        check(Logic.compareVersions("v1.5.1", "v1.5.1") == 0, "version equal no update loop");
        check(Logic.LAN_BYPASS_ALLOWED_IPS.startsWith("0.0.0.0/5"),
                "lan bypass excludes 10/8 (not 0.0.0.0/1)");
        check(!Logic.detectServer(confEp.apply("203.0.113.9:51820"),
                "my-vpn.conf").known(), "my-vpn.conf is not Malaysia");
        check(!Logic.detectServer(confEp.apply("203.0.113.9:51820"),
                "at-home.conf").known(), "at-home.conf is not Austria");
        check(!Logic.detectServer(confEp.apply("indiana-1.example.net:51820"),
                null).known(), "indiana host is not India");
        check("China".equals(Logic.detectServer(
                confEp.apply("cn-free-01.protonvpn.net:51820"), null).country),
                "china detected");
        check(Logic.configProblem(CONF.replace(
                "PrivateKey = YAnz5TF+lXXJte14tji3zlMNq+hd2rYUIgJBgB3fBmk=",
                "PrivateKey =")) != null, "empty private key rejected");
        // v1.6.0 motion tokens
        check(Logic.staggerDelayMs(0) == 0 && Logic.staggerDelayMs(2) == 90
                && Logic.staggerDelayMs(100) == 360, "stagger capped");
        check(Logic.easeOutCubic(0f) == 0f && Logic.easeOutCubic(1f) == 1f
                && Logic.easeOutCubic(0.5f) > 0.8f, "ease-out lands soft");
        check(Logic.easeOutCubic(-1f) == 0f && Logic.easeOutCubic(2f) == 1f,
                "ease input clamped");
        check(Math.abs(Logic.springSettle(1f) - 1f) < 0.01f
                && Logic.springSettle(0f) == 0f, "spring settles at target");
        float maxSpring = 0f;
        for (int i = 0; i <= 100; i++)
            maxSpring = Math.max(maxSpring, Logic.springSettle(i / 100f));
        check(maxSpring < 1.10f, "spring overshoot under 10 percent");
        check(Logic.blendArgb(0xFF000000, 0xFFFFFFFF, 0f) == 0xFF000000
                && Logic.blendArgb(0xFF000000, 0xFFFFFFFF, 1f) == 0xFFFFFFFF
                && Logic.blendArgb(0xFF000000, 0xFFFFFFFF, 5f) == 0xFFFFFFFF,
                "colour blend clamped, no overshoot");
        check(Logic.MOTION_EXIT_MS < Logic.MOTION_ENTER_MS, "exits faster than entrances");
        // Animation styles: every style a DIFFERENT motion (curve + transform)
        check(Logic.ANIM_NAMES.length == 12, "12 animation styles");
        for (int st = 0; st < 12; st++) {
            check(Logic.animCurve(st, 0f) == 0f && Logic.animCurve(st, 1f) == 1f,
                    "anim curve endpoints " + Logic.ANIM_NAMES[st]);
        }
        float[] samples = {0.15f, 0.3f, 0.45f, 0.6f, 0.75f, 0.9f};
        for (int a = 0; a < 12; a++) for (int b = a + 1; b < 12; b++) {
            float maxDiff = 0f;
            for (float t : samples)
                maxDiff = Math.max(maxDiff,
                        Math.abs(Logic.animCurve(a, t) - Logic.animCurve(b, t)));
            check(maxDiff > 0.02f, "anim curves distinct: "
                    + Logic.ANIM_NAMES[a] + " vs " + Logic.ANIM_NAMES[b]
                    + " (" + maxDiff + ")");
        }
        // transforms distinct too (direction/scale/rotation/alpha)
        for (int a = 0; a < 12; a++) for (int b = a + 1; b < 12; b++) {
            float[] fa = Logic.animFrom(a), fb = Logic.animFrom(b);
            float d = 0f;
            for (int i = 0; i < fa.length; i++) d += Math.abs(fa[i] - fb[i]);
            check(d > 0.01f, "anim transforms distinct: "
                    + Logic.ANIM_NAMES[a] + " vs " + Logic.ANIM_NAMES[b]);
        }
        float maxSpringCurve = 0f, maxBounce = 0f, maxElastic = 0f;
        for (int i = 0; i <= 100; i++) {
            maxSpringCurve = Math.max(maxSpringCurve, Logic.animCurve(Logic.ANIM_SPRING, i / 100f));
            maxBounce = Math.max(maxBounce, Logic.animCurve(Logic.ANIM_BOUNCY, i / 100f));
            maxElastic = Math.max(maxElastic, Logic.animCurve(Logic.ANIM_ELASTIC, i / 100f));
        }
        check(maxSpringCurve > 1.02f && maxSpringCurve < 1.12f, "spring overshoots a little");
        check(maxBounce <= 1.001f, "bounce never overshoots, lands repeatedly");
        check(maxElastic > 1.15f, "elastic rings past target");
        check(Logic.animCurve(Logic.ANIM_BOUNCY, 0.5f) < 0.85f
                && Logic.animCurve(Logic.ANIM_SMOOTH, 0.5f) > 0.85f,
                "bounce visibly slower mid-flight than smooth");
        check(Logic.animFrom(Logic.ANIM_SLIDE)[1] > 40f
                && Logic.animFrom(Logic.ANIM_FADE)[1] == 0f
                && Logic.animFrom(Logic.ANIM_FADE)[2] == 0f,
                "slide moves sideways, fade does not move");
        check(Logic.animFrom(Logic.ANIM_FLIP)[4] > 40f, "flip tilts in 3D");
        check(Logic.animFrom(Logic.ANIM_RISE)[2] > 30f, "rise comes from below");
        check(Logic.animFrom(Logic.ANIM_BOUNCY)[2] < 0f, "bouncy drops from above");
        check(Logic.animFrom(Logic.ANIM_SCALE)[3] < 0.8f, "scale zooms from small");
        check(Logic.animFrom(Logic.ANIM_BLUR_FADE)[3] > 1f, "blur fade settles from large");
        check(Logic.animDurationMs(Logic.ANIM_OFF, 1, 380) == 0, "off = no animation");
        check(Logic.animDurationMs(Logic.ANIM_MINIMAL, 1, 380)
                < Logic.animDurationMs(Logic.ANIM_SMOOTH, 1, 380),
                "minimal shorter than smooth");
        check(Logic.animDurationMs(Logic.ANIM_BOUNCY, 1, 380)
                > Logic.animDurationMs(Logic.ANIM_SMOOTH, 1, 380),
                "bounce gets time to bounce");
        check(Logic.animDurationMs(Logic.ANIM_SMOOTH, 0, 380)
                > Logic.animDurationMs(Logic.ANIM_SMOOTH, 1, 380)
                && Logic.animDurationMs(Logic.ANIM_SMOOTH, 2, 380)
                < Logic.animDurationMs(Logic.ANIM_SMOOTH, 1, 380),
                "speed slow > normal > fast");
        check(!Logic.animStaggers(Logic.ANIM_OFF)
                && !Logic.animStaggers(Logic.ANIM_FADE)
                && Logic.animStaggers(Logic.ANIM_SPRING), "stagger by style");
        check(Logic.clampAnimStyle(-5) == 0 && Logic.clampAnimStyle(99) == 11,
                "anim style clamped (corrupt backup safe)");
        // UI design styles: distinct palettes, contrast >=4.5 both variants
        check(Logic.UI_NAMES.length == 12, "12 UI design styles");
        for (int st = 0; st < 12; st++) for (int v = 0; v < 2; v++) {
            int[] pal = Logic.uiPalette(st, v == 0);
            String nm = Logic.UI_NAMES[st] + (v == 0 ? " dark" : " light");
            check(Logic.contrastRatio(pal[5], pal[0]) >= 4.5, nm + " text/bg contrast");
            check(Logic.contrastRatio(pal[6], pal[0]) >= 4.5, nm + " muted/bg contrast");
            check(Logic.contrastRatio(pal[7], pal[0]) >= 4.5, nm + " faint/bg contrast");
            check(Logic.contrastRatio(pal[12], pal[8]) >= 4.5, nm + " on-accent contrast");
            check(Logic.contrastRatio(pal[5], pal[2]) >= 4.5, nm + " text/card contrast");
        }
        for (int a = 0; a < 12; a++) for (int b = a + 1; b < 12; b++) {
            int[] pa = Logic.uiPalette(a, true), pb = Logic.uiPalette(b, true);
            int diff = 0;
            for (int i = 0; i < pa.length; i++) if (pa[i] != pb[i]) diff++;
            check(diff >= 8, "UI palettes distinct: " + Logic.UI_NAMES[a]
                    + " vs " + Logic.UI_NAMES[b] + " (" + diff + " fields)");
        }
        check(Logic.UI_RADIUS[8] > 1.4f && Logic.UI_RADIUS[9] < 0.5f,
                "glass soft corners, solid sharp corners");
        check(Logic.UI_CARD_ALPHA[8] < 200 && Logic.UI_CARD_ALPHA[9] == 255,
                "glass translucent, solid opaque");
        check(Logic.clampUiStyle(-3) == 0 && Logic.clampUiStyle(99) == 11,
                "UI style clamped (corrupt backup safe)");
        check(Logic.onAccentFor(0xFF000000) == 0xFFFFFFFF
                && Logic.onAccentFor(0xFFFFFFFF) == 0xFF000000,
                "custom accent text colour readable");
        check(Logic.hsvToArgb(0f, 1f, 1f) == 0xFFFF0000, "hsv red");
        check(Logic.hsvToArgb(120f, 1f, 1f) == 0xFF00FF00, "hsv green");
        check(Logic.hsvToArgb(240f, 1f, 1f) == 0xFF0000FF, "hsv blue");
        // v1.9 feature batch
        String inc = Logic.withIncludedApps(CONF, Arrays.asList("com.bank", "org.chat"));
        check(Logic.includedApps(inc).size() == 2, "included apps written");
        check(Logic.excludedApps(inc).isEmpty(), "inverse clears excluded");
        Config ci = Config.parse(new ByteArrayInputStream(inc.getBytes(StandardCharsets.UTF_8)));
        check(ci.getInterface().getIncludedApplications().contains("com.bank"),
                "parser sees included apps");
        String backToEx = Logic.withExcludedApps(inc, Arrays.asList("com.game"));
        check(Logic.includedApps(backToEx).isEmpty()
                && Logic.excludedApps(backToEx).size() == 1, "split modes switch cleanly");
        check(Logic.appendPingHistory("", 42, 30).equals("42"), "ping hist first");
        check(Logic.appendPingHistory("1,2,3", 4, 3).equals("2,3,4"), "ping hist capped");
        check(Logic.parsePingHistory("10,20,30").length == 3
                && Logic.parsePingHistory("junk").length == 0, "ping hist parse");
        check(Logic.zipEntryIsConf("a/b/server.conf"), "zip conf ok");
        check(!Logic.zipEntryIsConf("../evil.conf"), "zip traversal rejected");
        check(!Logic.zipEntryIsConf("readme.txt"), "zip non-conf rejected");
        String enc = Logic.encryptBackup("{\"app\":\"AegisVPN\"}", "secret123");
        check(enc.startsWith("AEGIS-ENC-2"), "encrypted backup header v2");
        check(Logic.decryptBackup(enc, "secret123").contains("AegisVPN"),
                "encrypted backup round-trip");
        boolean wrongPwFailed = false;
        try { Logic.decryptBackup(enc, "wrong-password"); }
        catch (Exception e) { wrongPwFailed = true; }
        check(wrongPwFailed, "encrypted backup wrong password fails");
        check(Logic.contrastRatio(0xFF000000, 0xFFFFFFFF) > 20.9,
                "contrast black/white ~21");
        check(Logic.animDriftFactor(Logic.ANIM_OFF) == 0f
                && Logic.animDriftFactor(Logic.ANIM_BOUNCY) > 1f,
                "background drift follows style");
        check(Logic.validDeviceId(Logic.formatDeviceId(123456)), "device id format valid");
        check(Logic.formatDeviceId(1).startsWith("Aegis-"), "device id prefix");
        check(Logic.validDeviceId("ShahriarVPN-7K2P"), "legacy device id kept valid");
        check(!Logic.formatDeviceId(1).equals(Logic.formatDeviceId(2)), "device ids differ per seed");
        check(!Logic.validDeviceId("Aegis-0000"), "ambiguous chars rejected in device id");
        // v1.9.1 device ID: 6-char new, legacy kept, seeds distinct
        check(Logic.formatDeviceId(123456789).length() == 12
                && Logic.validDeviceId(Logic.formatDeviceId(123456789)), "new device id Aegis-XXXXXX valid");
        check(Logic.validDeviceId("Aegis-TMQY"), "existing 4-char id still valid (persisted)");
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (int i = 0; i < 5000; i++) ids.add(Logic.formatDeviceId(i * 2654435761L == 0 ? i : (int)(i * 2654435761L)));
        check(ids.size() > 4900, "device id seeds near-unique: " + ids.size());
        Logic.Detected detSg = Logic.detectServer(
                "[Peer]\nEndpoint = sg-free-01.protonvpn.net:51820\n", "proton.conf");
        check(Logic.profileNameFor("Aegis-TMQY", detSg, "proton.conf")
                .startsWith("Aegis-TMQY · Singapore"), "generic import auto-named with device id + country");
        check(Logic.profileNameFor("Aegis-TMQY", detSg, "My Office Link.conf")
                .equals("My Office Link"), "custom filename respected");
        check(!Logic.validDeviceId(null), "null device id rejected");
        // v1.6.1 guide checklist + video clock
        check(Logic.GUIDE_STEP_COUNT == 13, "guide has 13 steps");
        check(Logic.guideDoneCount(0) == 0 && Logic.guideDoneCount(-1) == 13,
                "guide count clamps stray bits");
        int gm = Logic.guideToggle(0, 0);
        check(Logic.guideDone(gm, 0) && Logic.guideDoneCount(gm) == 1, "guide tick on");
        check(Logic.guideToggle(gm, 0) == 0, "guide tick off");
        check(Logic.guideToggle(gm, 99) == gm && Logic.guideToggle(gm, -1) == gm,
                "guide out-of-range step ignored");
        check(!Logic.guideDone(gm, 12) && Logic.guideDone(Logic.guideToggle(gm, 12), 12),
                "guide last step tickable");
        check(Logic.formatClock(0).equals("0:00") && Logic.formatClock(85000).equals("1:25")
                && Logic.formatClock(86800).equals("1:26")
                && Logic.formatClock(-500).equals("0:00")
                && Logic.formatClock(600000).equals("10:00"), "video clock m:ss");
        // v1.7.0 professional completeness
        check(Logic.pingLabel(-1).equals("unknown") && Logic.pingLabel(40).equals("excellent")
                && Logic.pingLabel(300).equals("slow"), "ping labels honest");
        check(Logic.pingBar(-1) == 0f && Logic.pingBar(0) == 1f
                && Logic.pingBar(200) > Logic.pingBar(350), "ping bar monotonic");
        check(Logic.maskEndpoint("sg-free-01.protonvpn.net:51820")
                .equals("sg-free-01.\u2022\u2022\u2022.net:51820"), "endpoint masked");
        check(Logic.maskEndpoint(null).equals("\u2014")
                && Logic.maskEndpoint("[2001:db8::1]:51820").equals("[IPv6]:51820"),
                "endpoint mask edge cases");
        java.util.List<String> rec = Logic.recentUpdated(
                java.util.Arrays.asList("a","b","c"), "b", 3);
        check(rec.equals(java.util.Arrays.asList("b","a","c")), "recent dedup newest first");
        check(Logic.recentUpdated(rec, "d", 3).size() == 3, "recent capped");
        check(Logic.CHANGELOG.contains("v1.8.0"), "changelog present");
        check(Logic.CHANGELOG.contains("v1.9.1"), "changelog v1.9.1 guide overlap fix");
        // v1.9.1: every palette base colour fully opaque (overlay bleed guard)
        boolean allOpaque = true;
        for (int[][] st : Logic.UI_PALETTES) for (int[] v : st)
            for (int col : v) if ((col >>> 24) != 0xFF) allOpaque = false;
        check(allOpaque, "all UI palette colours opaque");
        // v1.8.0 design tokens: WCAG contrast of shipped palette pairs
        check(Logic.contrastRatio(0xFFF4F6FA, 0xFF07090F) > 12, "dark text contrast");
        check(Logic.contrastRatio(0xFFA3ABC0, 0xFF07090F) >= 4.5, "dark muted contrast AA");
        check(Logic.contrastRatio(0xFF04120C, 0xFF2EE6A8) >= 4.5, "on-accent contrast AA");
        check(Logic.contrastRatio(0xFF10131C, 0xFFFFFFFF) > 12, "light text contrast");
        check(Logic.contrastRatio(0xFF576176, 0xFFFFFFFF) >= 4.5, "light muted contrast AA");
        check(Math.abs(Logic.contrastRatio(0xFF000000, 0xFFFFFFFF) - 21.0) < 0.1,
                "contrast black-white is 21");

        // v1.9.2 update system decisions
        long now = 1_800_000_000_000L;
        check(Logic.updateDecision("1.9.2","v1.9.2","","",0,now,false,false)==Logic.UPDATE_NONE,
                "same version no update");
        check(Logic.updateDecision("1.9.2","v1.9.1","","",0,now,false,false)==Logic.UPDATE_NONE,
                "older release no update");
        check(Logic.updateDecision("1.9.2","v1.10.0","","",0,now,false,false)==Logic.UPDATE_SHOW_BOX,
                "newer shows big box (1.10 > 1.9 numeric)");
        check(Logic.updateDecision("1.9.2","v2.0.0","v2.0.0","",0,now,false,false)==Logic.UPDATE_SKIPPED,
                "skipped version no auto box");
        check(Logic.updateDecision("1.9.2","v2.0.0","v2.0.0","",0,now,true,false)==Logic.UPDATE_SHOW_BOX,
                "manual check overrides skip");
        check(Logic.updateDecision("1.9.2","v2.0.0","","",0,now,false,true)==Logic.UPDATE_NOTIFY,
                "background notifies new version");
        check(Logic.updateDecision("1.9.2","v2.0.0","","v2.0.0",now-3600_000L,now,false,true)==Logic.UPDATE_NONE,
                "background no spam same version same day");
        check(Logic.updateDecision("1.9.2","v2.0.0","","v2.0.0",now-25*3600_000L,now,false,true)==Logic.UPDATE_NOTIFY,
                "background re-notifies after a day");
        check(Logic.updateDecision("1.9.2","v2.0.0","v2.0.0","",0,now,false,true)==Logic.UPDATE_SKIPPED,
                "background respects skip");
        check(Logic.updateDecision("1.9.2","","","",0,now,false,false)==Logic.UPDATE_NONE
                && Logic.updateDecision("1.9.2",null,"","",0,now,false,true)==Logic.UPDATE_NONE,
                "empty tag no update");
        check(Logic.pickApkAsset(new String[]{"notes.txt","other.apk","AegisVPN-v2.0.0.apk"})==2,
                "apk asset prefers AegisVPN");
        check(Logic.pickApkAsset(new String[]{"x.zip"})==-1
                && Logic.pickApkAsset(null)==-1, "no apk asset -1");
        check(Logic.formatUpdateBytes(17*1048576L).equals("17.0 MB")
                && Logic.formatUpdateBytes(0).equals("unknown size"), "format bytes");
        String hash64 = "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789";
        check(Logic.extractSha256("SHA-256 (AegisVPN-v1.9.7.apk): " + hash64.toUpperCase(),
                "AegisVPN-v1.9.7.apk").equals(hash64),
                "sha256 labelled for exact apk extracted");
        check(Logic.extractSha256(hash64 + "  AegisVPN-v1.9.7.apk",
                "AegisVPN-v1.9.7.apk").equals(hash64),
                "sha256sum form tied to apk extracted");
        check(Logic.extractSha256("SHA-256: " + hash64, "AegisVPN-v1.9.7.apk").isEmpty(),
                "unlabelled-filename sha rejected fail-closed");
        check(Logic.extractSha256("SHA-256 (other.apk): " + hash64,
                "AegisVPN-v1.9.7.apk").isEmpty(),
                "sha for different file rejected");
        check(Logic.extractSha256(hash64 + " is for AegisVPN-v1.9.7.apk",
                "AegisVPN-v1.9.7.apk").isEmpty(),
                "bare hash near filename rejected");
        check(Logic.extractSha256("no hash here", "AegisVPN-v1.9.7.apk").isEmpty()
                && Logic.extractSha256(null, "AegisVPN-v1.9.7.apk").isEmpty()
                && Logic.extractSha256("SHA-256 (x.apk): " + hash64, null).isEmpty(),
                "no hash empty");
        check(Logic.updateCheckDue(0,now) && !Logic.updateCheckDue(now-3600_000L,now)
                && Logic.updateCheckDue(now-7*3600_000L,now), "launch check throttle 6h");
        // v1.9.2 central style engine
        check(Logic.DEFAULT_ANIM_STYLE==Logic.ANIM_SMOOTH && Logic.DEFAULT_UI_STYLE==0,
                "pinned defaults Smooth + Aegis");
        boolean effectsClamped=true, transformSettles=true, transformStarts=true;
        for(int st=0;st<Logic.ANIM_NAMES.length;st++){
            for(float t=0;t<=1.001f;t+=0.05f){
                float e=Logic.effectsCurve(st,t);
                if(e<0f||e>1f) effectsClamped=false;
            }
            float[] end=Logic.animTransformAt(st,1f,1);
            if(Math.abs(end[0]-1f)>0.001f||Math.abs(end[1])>0.001f
                    ||Math.abs(end[2])>0.001f||Math.abs(end[3]-1f)>0.001f
                    ||Math.abs(end[4])>0.001f) transformSettles=false;
            float[] start=Logic.animTransformAt(st,0f,1);
            float[] from=Logic.animFrom(st);
            if(Math.abs(start[0]-from[0])>0.001f||Math.abs(start[1]-from[1])>0.001f
                    ||Math.abs(start[2]-from[2])>0.001f
                    ||Math.abs(start[3]-from[3])>0.001f) transformStarts=false;
        }
        check(effectsClamped,"effects curve never overshoots (colour/alpha/toggle)");
        check(transformSettles,"every style transform settles to identity");
        check(transformStarts,"preview transform = actual entrance transform");
        float[] back=Logic.animTransformAt(Logic.ANIM_SLIDE,0f,-1);
        check(back[1]<0,"slide direction flips for back navigation");
        check(Logic.CHANGELOG.contains("v1.9.2"),"changelog v1.9.2");
        // v1.9.3 diagram-first organisation
        check(Logic.NAV_TABS.length==4 && Logic.NAV_TABS[0].equals("Home")
                && Logic.NAV_TABS[3].equals("Settings"),"nav serial Home..Settings");
        check(Logic.SETTINGS_GROUPS.length==8
                && Logic.SETTINGS_GROUPS[0].equals("CONNECTION")
                && Logic.SETTINGS_GROUPS[4].equals("GUIDE & HELP")
                && Logic.SETTINGS_GROUPS[7].equals("ABOUT"),
                "settings 8 serial groups diagram order");
        java.util.Set<String> seen=new java.util.HashSet<>();
        boolean unique=true;
        for(String g:Logic.SETTINGS_GROUPS) if(!seen.add(g)) unique=false;
        for(String g:Logic.TOOLS_SECTIONS) if(!seen.add(g)) unique=false;
        check(unique,"no duplicate/scattered section names");
        check(Logic.TOOLS_SECTIONS[0].equals("KILL SWITCH PROOF")
                && Logic.TOOLS_SECTIONS[3].equals("CONNECTION LOG"),
                "tools serial proof..log");
        check(Logic.CHANGELOG.contains("v1.9.3"),"changelog v1.9.3");
        check(!Logic.redactLog("ip 203.0.113.8 key ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789abcd").contains("203.0"),"log redacts IP");
        check(!Logic.redactLog("k ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789abcd").contains("ABCDEFGHIJ"),"log redacts key-like token");
        check(Logic.redactLog("connected Singapore").equals("connected Singapore"),"log keeps normal text");
        // v1.9.4 IP check every state + fallback parsing
        check(Logic.ipStateLabel(Logic.UiState.OFF,true).contains("real/direct"),"off IP labelled real/direct");
        check(Logic.ipStateLabel(Logic.UiState.PAUSED,true).contains("real/direct"),"paused IP labelled real/direct");
        check(Logic.ipStateLabel(Logic.UiState.CONNECTED,true).contains("VPN server IP"),"connected IP labelled VPN");
        check(Logic.ipStateLabel(Logic.UiState.BLOCKED,false).contains("Kill Switch"),"blocked explains kill switch");
        check(Logic.ipStateLabel(Logic.UiState.OFF,false).contains("retry"),"off failure has retry");
        check(!Logic.ipStateLabel(Logic.UiState.OFF,true).toLowerCase().contains("leak"),"direct IP never called leak");
        String[] a=Logic.parseIpInfo("ipapi","{\"ip\":\"1.2.3.4\",\"country_name\":\"Bangladesh\",\"city\":\"Bogura\",\"org\":\"ISP\"}");
        check(a[0].equals("1.2.3.4")&&a[1].equals("Bangladesh")&&a[2].equals("Bogura")&&a[3].equals("ISP"),"parse ipapi");
        String[] b=Logic.parseIpInfo("ip-api","{\"query\":\"5.6.7.8\",\"country\":\"Singapore\",\"city\":\"Singapore\",\"isp\":\"Proton\"}");
        check(b[0].equals("5.6.7.8")&&b[1].equals("Singapore")&&b[3].equals("Proton"),"parse ip-api");
        String[] cw=Logic.parseIpInfo("ipwho","{\"ip\":\"9.9.9.9\",\"country\":\"Japan\",\"city\":\"Tokyo\",\"connection\":{\"isp\":\"NTT\"}}");
        check(cw[0].equals("9.9.9.9")&&cw[1].equals("Japan")&&cw[3].equals("NTT"),"parse ipwho");
        String[] d=Logic.parseIpInfo("ifconfig","{\"ip\":\"8.8.8.8\",\"country\":\"USA\",\"city\":\"NYC\",\"asn_org\":\"Google\"}");
        check(d[0].equals("8.8.8.8")&&d[3].equals("Google"),"parse ifconfig");
        String[] e=Logic.parseIpInfo("ipify","{\"ip\":\"7.7.7.7\"}");
        check(e[0].equals("7.7.7.7")&&e[1].isEmpty(),"parse ipify ip-only");
        check(Logic.parseIpInfo("ipapi","{\"error\":true}")[0].isEmpty(),"error json gives no ip, fallback continues");
        check(Logic.parseIpInfo("ipapi",null)[0].isEmpty(),"null json safe");
        check(Logic.CHANGELOG.contains("v1.9.4"),"changelog v1.9.4");
        // v1.9.5 seamless update + migration
        check(Logic.resumeOffset(500,1000)==500,"resume from part offset");
        check(Logic.resumeOffset(0,1000)==0,"no part starts fresh");
        check(Logic.resumeOffset(1000,1000)==0,"complete part not resumed");
        check(Logic.resumeOffset(1500,1000)==0,"oversize part discarded");
        check(Logic.showWhatsNew("1.9.4","1.9.5",true),"whats new after update");
        check(!Logic.showWhatsNew("1.9.5","1.9.5",true),"whats new only once");
        check(!Logic.showWhatsNew("","1.9.5",false),"fresh install no whats new");
        check(Logic.showWhatsNew("","1.9.5",true),"pre-feature user gets whats new");
        // Fresh-install regression: onboarding sets last_seen=VERSION
        // (finishOnboarding), so the second launch of the SAME version
        // must not show a spurious What's New.
        check(!Logic.showWhatsNew("1.9.6", "1.9.6", true),
                "fresh install second launch no spurious whats new");
        java.util.Map<String,Object> oldPrefs=new java.util.HashMap<>();
        oldPrefs.put("device_id","Aegis-TMQY"); oldPrefs.put("guide_step_3",true);
        oldPrefs.put("usage_sessions","123,456"); oldPrefs.put("killswitch",false);
        java.util.Map<String,Object> mig=Logic.migratePrefs(oldPrefs);
        check("Aegis-TMQY".equals(mig.get("device_id")),"migration keeps Device ID");
        check(Boolean.TRUE.equals(mig.get("guide_step_3")),"migration keeps guide ticks");
        check("123,456".equals(mig.get("usage_sessions")),"migration keeps usage");
        check(Boolean.FALSE.equals(mig.get("killswitch")),"migration never overrides user setting");
        check(Integer.valueOf(Logic.PREFS_SCHEMA).equals(mig.get("prefs_schema")),"migration sets schema");
        check(Logic.CHANGELOG.contains("v1.9.5"),"changelog v1.9.5");
        check(Logic.CHANGELOG.contains("v1.9.4"),"changelog keeps v1.9.4 IP check");
        // v1.9.6 appearance crash guard + dedicated screens
        for (int i=-5;i<20;i++) {
            int[] z=Logic.sanitizeAppearance(i,i,i,i,i,i,i,i,i,i*30);
            check(z[0]>=0&&z[0]<Logic.ANIM_NAMES.length,"sanitize anim "+i);
            check(z[1]>=0&&z[1]<Logic.UI_NAMES.length,"sanitize ui "+i);
            check(z[2]>=0&&z[2]<=3&&z[3]>=0&&z[3]<=3&&z[4]>=0&&z[4]<=1,"sanitize shape "+i);
            check(z[9]==-1||(z[9]>=60&&z[9]<=255),"sanitize glass "+i);
        }
        check(Logic.APPEARANCE_SCREENS.length==2
            && Logic.APPEARANCE_SCREENS[0].equals("Animation")
            && Logic.APPEARANCE_SCREENS[1].equals("Appearance"),"dedicated screens serial");
        for (int st=0;st<Logic.ANIM_NAMES.length;st++)
            for (float t=0;t<=1.001f;t+=0.1f) {
                float[] tr=Logic.animTransformAt(st,t,1);
                check(tr.length==5 && !Float.isNaN(tr[0]+tr[1]+tr[2]+tr[3]+tr[4]),
                    "transform finite style "+st);
            }
        check(Logic.CHANGELOG.contains("v1.9.6"),"changelog v1.9.6");
        check(Logic.CHANGELOG.contains("Dedicated Animation"),"changelog dedicated screen");
        // custom animation: overshoot/direction/clamp
        check(Math.abs(Logic.customCurve(Logic.ANIM_SPRING,0.5f,0)-1f)<0.2f,"overshoot 0 tames spring");
        check(Logic.customCurve(Logic.ANIM_SCALE,0.7f,200)
            > Logic.customCurve(Logic.ANIM_SCALE,0.7f,100),"overshoot 200 bigger");
        check(Logic.customCurve(Logic.ANIM_SMOOTH,0f,200)==0f
            && Logic.customCurve(Logic.ANIM_SMOOTH,1f,200)==1f,"custom curve endpoints");
        float[] left=Logic.customTransformAt(Logic.ANIM_SMOOTH,0f,1,100,1);
        float[] right=Logic.customTransformAt(Logic.ANIM_SMOOTH,0f,1,100,2);
        float[] bottom=Logic.customTransformAt(Logic.ANIM_SMOOTH,0f,1,100,3);
        check(left[1]<0&&right[1]>0&&bottom[2]>0,"custom directions distinct");
        check(Logic.clampCustom(999,50,200)==200&&Logic.clampCustom(-5,50,200)==50,"clamp custom");
        check(Logic.PREVIEW_CARDS.length==3
            && Logic.PREVIEW_CARDS[0].contains("Connected")
            && Logic.PREVIEW_CARDS[2].contains("Kill Switch"),"realistic preview cards");
        for (String pc: Logic.PREVIEW_CARDS)
            check(!pc.contains("Preview card")&&!pc.equals("One")&&!pc.equals("Two"),"no placeholder preview");

        // ---- Backend audit fix round 1 ----
        // WARNING state has disconnect-restore + reconnect
        check(Logic.hasDisconnectRestore(Logic.UiState.WARNING),"warning disconnect-restore");
        check(Logic.actionsFor(Logic.UiState.WARNING).contains(Logic.UiAction.RECONNECT),"warning reconnect");
        check(Logic.ipStateLabel(Logic.UiState.WARNING,true).contains("NOT blocked"),"warning IP label honest");
        // userSuppressed truth table
        check(Logic.userSuppressed(2000,1000,false,false,true),"suppressed timed pause");
        check(Logic.userSuppressed(0,1000,true,false,true),"suppressed trusted pause");
        check(Logic.userSuppressed(0,1000,false,true,false),"suppressed explicit off");
        check(!Logic.userSuppressed(0,1000,false,true,true),"desired overrides suspended flag");
        check(!Logic.userSuppressed(500,1000,false,false,true),"expired pause not suppressed");
        // killFailOpen
        check(Logic.killFailOpen(true,true,false,false,false,false,false),"fail-open warning");
        check(!Logic.killFailOpen(true,true,false,false,true,false,false),"blocked not warning");
        check(!Logic.killFailOpen(true,true,false,true,false,false,false),"tunnel up not warning");
        check(!Logic.killFailOpen(true,false,false,false,false,false,false),"off not warning");
        check(!Logic.killFailOpen(true,true,false,false,false,true,false),"paused not warning");
        check(!Logic.killFailOpen(true,true,false,false,false,false,true),"connecting not warning");
        check(Logic.killFailOpen(true,false,true,false,false,false,false),"revoked warning");
        // jittered backoff bounds
        check(Logic.backoffMs(0,0.0)==5000,"backoff jitter min");
        check(Logic.backoffMs(0,0.999)>=5000&&Logic.backoffMs(0,0.999)<7000,"backoff jitter range");
        check(Logic.backoffMs(9,5.0)<62000,"backoff jitter clamped");
        // session day attribution
        check(Logic.sessionBytesInWindow(1000,0,100,0,100)==1000,"session full window");
        check(Logic.sessionBytesInWindow(1000,0,100,50,150)==500,"session half window");
        check(Logic.sessionBytesInWindow(1000,0,100,200,300)==0,"session outside window");
        // import validation: all peers, keys, CIDR, endpoint, DNS
        String twoPeerBad = CONF + "\n[Peer]\nPublicKey = not-a-key\n"
            + "AllowedIPs = 0.0.0.0/0\nEndpoint = example.com:51820\n";
        check(Logic.configProblem(twoPeerBad)!=null,"second peer bad key rejected");
        check(Logic.configProblem(CONF.replace("Endpoint = sg-free-01.protonvpn.net:51820",
            "Endpoint = sg-free-01.protonvpn.net:99999"))!=null,"endpoint port range");
        check(Logic.configProblem(CONF.replace("Endpoint = sg-free-01.protonvpn.net:51820",
            "Endpoint = sg-free-01.protonvpn.net"))!=null,"endpoint missing port");
        check(Logic.configProblem(CONF.replace("Address = 10.2.0.2/32",
            "Address = 999.2.0.2/32"))!=null,"address octet validated");
        check(Logic.configProblem(CONF.replace("Address = 10.2.0.2/32",
            "Address = 10.2.0.2/33"))!=null,"address prefix validated");
        check(Logic.configProblem(CONF.replace("AllowedIPs = 0.0.0.0/0, ::/0",
            "AllowedIPs = 0.0.0.0/0, banana"))!=null,"allowedips validated");
        check(Logic.configProblem(CONF.replace("DNS = 10.2.0.1",
            "DNS = dns.example"))!=null,"dns hostname rejected in config");
        check(Logic.configProblem(CONF.replace("DNS = 10.2.0.1",
            "DNS = 2606:4700:4700::1111"))==null,"ipv6 dns accepted in config");
        check(!Logic.validWireGuardKey("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"),"43-char key rejected");
        check(Logic.validWireGuardKey("YAnz5TF+lXXJte14tji3zlMNq+hd2rYUIgJBgB3fBmk="),"32-byte key accepted");
        check(Logic.endpointPort("[2001:db8::1]:51820")==51820,"ipv6 endpoint port");
        check(Logic.endpointPort("host.example:0")==-1,"port zero rejected");
        // duplicate identity: trailing dot, private key, address
        check(Logic.isDuplicate(CONF, CONF.replace(
            "sg-free-01.protonvpn.net:51820","SG-FREE-01.protonvpn.net.:51820")),
            "duplicate trailing dot/case normalised");
        check(!Logic.isDuplicate(CONF, CONF.replace(
            "PrivateKey = YAnz5TF+lXXJte14tji3zlMNq+hd2rYUIgJBgB3fBmk=",
            "PrivateKey = HIgo9xNzJMWLKASShiTqIybxZ0U3wGLiUeJ1PKf8ykw=")),
            "different private key not duplicate");
        check(!Logic.isDuplicate(CONF, CONF.replace("10.2.0.2/32","10.2.0.3/32")),
            "different address not duplicate");
        check(!Logic.duplicateKey(CONF).contains("YAnz5TF"),"duplicate key hides private key");
        // DNS: IPv6 list + private ranges proper
        check(Logic.validDnsList("2606:4700:4700::1111, 1.1.1.1"),"ipv6 dns list valid");
        check(!Logic.validDnsList("2606:4700:4700:::1111"),"bad ipv6 dns rejected");
        check(Logic.isPrivateDnsAddress("172.16.0.1")&&Logic.isPrivateDnsAddress("172.31.255.1"),"172.16/12 private");
        check(!Logic.isPrivateDnsAddress("172.32.0.1"),"172.32 public not private");
        check(Logic.isPrivateDnsAddress("100.64.0.1")&&!Logic.isPrivateDnsAddress("100.128.0.1"),"CGNAT range exact");
        check(Logic.isPrivateDnsAddress("fd00::1")&&Logic.isPrivateDnsAddress("fe80::1")
            &&Logic.isPrivateDnsAddress("::1"),"ipv6 private dns");
        check(!Logic.isPrivateDnsAddress("2606:4700:4700::1111"),"public ipv6 dns");
        check(Logic.dnsListHasPrivate("1.1.1.1, 192.168.1.1"),"dns list private detected");
        // LAN bypass keeps IPv6 tunnelled even with blockIpv6 off
        String lanNoBlock = Logic.applySettings(CONF,"",0,0,true,false);
        check(Logic.configValue(lanNoBlock,"AllowedIPs").contains("::/0"),
            "lan bypass ipv6 tunnelled when block off");
        // appendIpv6 comment-safe
        String commented = Logic.applySettings(
            CONF.replace("AllowedIPs = 0.0.0.0/0, ::/0","AllowedIPs = 0.0.0.0/0 # ::/0 later"),
            "",0,0,false,true);
        check(commented.contains("0.0.0.0/0, ::/0 #"),"ipv6 appended before comment");
        // keepalive profile respect helper
        check(Logic.allPeersHave(CONF,"PersistentKeepalive"),"all peers have keepalive");
        check(!Logic.allPeersHave(CONF.replace("PersistentKeepalive = 25\n",""),
            "PersistentKeepalive"),"missing keepalive detected");
        // backup v2 format + params validation + v1 compat shape
        String enc2 = Logic.encryptBackup("{\"app\":\"AegisVPN\"}","secret123");
        check(enc2.startsWith("AEGIS-ENC-2\n600000\n"),"backup v2 600k params in format");
        check(Logic.decryptBackup(enc2,"secret123").contains("AegisVPN"),"backup v2 roundtrip");
        boolean badParams=false;
        try { Logic.decryptBackup(enc2.replace("600000","1000"),"secret123"); }
        catch (Exception ex1) { badParams=true; }
        check(badParams,"backup weakened iterations rejected");
        boolean badSalt=false;
        String[] encParts = enc2.split("\n");
        encParts[2] = java.util.Base64.getEncoder().encodeToString(new byte[4]);
        try { Logic.decryptBackup(String.join("\n",encParts),"secret123"); }
        catch (Exception ex2) { badSalt=true; }
        check(badSalt,"backup short salt rejected");
        // jsonField escapes + numeric
        check("A \"quoted\" org".equals(Logic.jsonField(
            "{\"org\":\"A \\\"quoted\\\" org\"}","org")),"json escaped quote");
        check("line\nbreak".equals(Logic.jsonField(
            "{\"org\":\"line\\nbreak\"}","org")),"json escaped newline");
        check("A".equals(Logic.jsonField("{\"org\":\"\\u0041\"}","org")),"json unicode escape");
        check("42".equals(Logic.jsonField("{\"n\":42}","n")),"json numeric field");
        check(Logic.parseIpInfo("ipify","{\"ip\":\"banana\"}")[0].isEmpty(),
            "parseIpInfo rejects garbage IP");
        check("203.0.113.9".equals(Logic.parseIpInfo("ipify",
            "{\"ip\":\"203.0.113.9\"}")[0]),"parseIpInfo valid IP");
        // redact IPv6 + hostnames, keep times/versions
        check(!Logic.redactLog("endpoint 2001:db8::1 down").contains("2001"),"log redacts ipv6 compressed");
        check(!Logic.redactLog("host sg-free-01.protonvpn.net down").contains("protonvpn"),"log redacts hostname");
        check(Logic.redactLog("at 12:34:56 v1.9.6 ok").contains("12:34:56"),"log keeps time");
        check(Logic.redactLog("at 12:34:56 v1.9.6 ok").contains("1.9.6"),"log keeps version");
        // SSID exact case (documented)
        check(!Logic.isTrustedSsid("homewifi",Arrays.asList("HomeWifi")),"ssid case exact");
        // ---- Update/misc audit fix round 3 ----
        // Alarm due preserved across re-scheduling, missed fires soon
        check(Logic.nextUpdateAlarmDueMs(now + 3600_000L, now) == now + 3600_000L,
                "alarm due preserved on reschedule");
        check(Logic.nextUpdateAlarmDueMs(now - 3600_000L, now) == now + 60_000L,
                "missed alarm fires soon not tomorrow");
        check(Logic.nextUpdateAlarmDueMs(0, now) == now + 15 * 60_000L,
                "first alarm in 15 min");
        check(Logic.nextUpdateAlarmDueMs(now + 3 * 24 * 3600_000L, now)
                == now + 15 * 60_000L, "clock-skew alarm reset");
        // Launch throttle by box-shown + cached release evaluation
        check(Logic.launchUpdateAction("1.9.6", "v1.9.7", "", "", 0,
                now - 60_000L, now, false) == Logic.LAUNCH_UPDATE_SHOW_CACHE,
                "cached update shown on launch despite recent fetch");
        check(Logic.launchUpdateAction("1.9.6", "v1.9.7", "", "v1.9.7",
                now - 3600_000L, now - 60_000L, now, false)
                == Logic.LAUNCH_UPDATE_NONE,
                "box shown within 6h throttles launch");
        check(Logic.launchUpdateAction("1.9.6", "v1.9.7", "", "v1.9.7",
                now - 7 * 3600_000L, now - 60_000L, now, false)
                == Logic.LAUNCH_UPDATE_SHOW_CACHE,
                "box throttle expires after 6h");
        check(Logic.launchUpdateAction("1.9.6", "v1.9.7", "v1.9.7", "", 0,
                now - 7 * 3600_000L, now, false) == Logic.LAUNCH_UPDATE_FETCH,
                "skipped cache does not show, check due fetches");
        check(Logic.launchUpdateAction("1.9.6", "", "", "", 0,
                now - 60_000L, now, false) == Logic.LAUNCH_UPDATE_NONE,
                "no cache + recent check = no launch fetch");
        check(Logic.launchUpdateAction("1.9.6", "v1.9.7", "", "v1.9.7",
                now - 60_000L, now - 60_000L, now, true)
                == Logic.LAUNCH_UPDATE_FETCH,
                "notification tap always fetches");
        check(Logic.boxRecentlyShown("v1.9.7", "v1.9.7", now - 1000, now)
                && !Logic.boxRecentlyShown("v1.9.8", "v1.9.7", now - 1000, now),
                "box-shown throttle is per version");
        // .part identity / complete part / Content-Range
        check(Logic.partAction(500, 1000, true) == Logic.PART_RESUME,
                "matching part resumes");
        check(Logic.partAction(1000, 1000, true) == Logic.PART_VERIFY_COMPLETE,
                "complete part verified not discarded");
        check(Logic.partAction(500, 1000, false) == Logic.PART_FRESH,
                "identity mismatch part discarded");
        check(Logic.partAction(1500, 1000, true) == Logic.PART_FRESH,
                "oversize part discarded");
        check(Logic.partIdentityMatches("v1.9.7", "https://x/a.apk", "\"e1\"",
                1000, "v1.9.7", "https://x/a.apk", "", 1000),
                "part identity tag/url/size match");
        check(!Logic.partIdentityMatches("v1.9.7", "https://x/a.apk", "\"e1\"",
                1000, "v1.9.7", "https://x/b.apk", "", 1000),
                "part identity url mismatch");
        check(!Logic.partIdentityMatches("v1.9.7", "https://x/a.apk", "\"e1\"",
                1000, "v1.9.7", "https://x/a.apk", "\"e2\"", 1000),
                "part identity etag mismatch");
        check(!Logic.partIdentityMatches(null, null, "", -1,
                "v1.9.7", "https://x/a.apk", "", 1000),
                "legacy part without identity discarded");
        check(Logic.contentRangeOk("bytes 500-999/1000", 500, 1000),
                "content-range exact resume ok");
        check(!Logic.contentRangeOk("bytes 0-999/1000", 500, 1000),
                "content-range wrong start rejected");
        check(!Logic.contentRangeOk("bytes 500-999/2000", 500, 1000),
                "content-range wrong total rejected");
        check(!Logic.contentRangeOk(null, 500, 1000)
                && !Logic.contentRangeOk("garbage", 500, 1000),
                "content-range missing/garbage rejected");
        check(Logic.contentRangeOk("bytes 500-999/*", 500, 0),
                "content-range unknown total ok");
        // Pending restore_tab only when version actually changed
        check(Logic.shouldRestoreTab("1.9.6", "1.9.7", "1.9.7", now - 1000, now),
                "restore tab after real update");
        check(!Logic.shouldRestoreTab("1.9.6", "1.9.7", "1.9.6", now - 1000, now),
                "cancelled install no restore tab");
        check(!Logic.shouldRestoreTab("1.9.7", "1.9.7", "1.9.7", now - 1000, now),
                "same-version reinstall no restore tab");
        check(!Logic.shouldRestoreTab("1.9.6", "1.9.7", "1.9.7",
                now - 8 * 24 * 3600_000L, now),
                "stale pending no restore tab");
        check(!Logic.shouldRestoreTab("", "", "1.9.7", 0, now),
                "no pending no restore tab");
        // Exported-activity token + shortcut extra shapes
        check(Logic.tokenMatches("abc123token", "abc123token")
                && !Logic.tokenMatches("abc123token", "abc123tokeX")
                && !Logic.tokenMatches("", "")
                && !Logic.tokenMatches("abc", null),
                "intent token match strict");
        check(Logic.intentExtraTrue(Boolean.TRUE)
                && Logic.intentExtraTrue("true")
                && !Logic.intentExtraTrue("false")
                && !Logic.intentExtraTrue(null),
                "shortcut string/boolean extras both read");
        // Notification blocked truth table
        check(Logic.notificationsBlocked(33, false, true),
                "api33 permission denied blocked");
        check(Logic.notificationsBlocked(34, true, false),
                "notifications off in settings blocked");
        check(!Logic.notificationsBlocked(34, true, true),
                "notifications allowed not blocked");
        check(!Logic.notificationsBlocked(26, false, true),
                "pre-33 no runtime permission needed");
        // Round2 strict SHA / bounded update helpers
        String h64 = "a".repeat(64);
        check(Logic.isSha256Hex(h64) && !Logic.isSha256Hex(h64+"a")
                && !Logic.isSha256Hex(" "+h64), "strict sha hex");
        check(Logic.sha256Matches(h64, h64.toUpperCase())
                && !Logic.sha256Matches(h64, "b".repeat(64)), "sha matches strict");
        check(Logic.isApkFileName("AegisVPN-v1.9.7.APK")
                && !Logic.isApkFileName(".apk")
                && !Logic.isApkFileName("a/b.apk"), "apk filename case");
        check(Logic.updateApkSizeOk(17L*1024*1024)
                && !Logic.updateApkSizeOk(0)
                && !Logic.updateApkSizeOk(129L*1024*1024), "update size cap");
        check(Logic.isAllowedUpdateUrl("https://github.com/hasan092-sudo/AegisVPN/releases")
                && !Logic.isAllowedUpdateUrl("http://github.com/x")
                && !Logic.isAllowedUpdateUrl("https://evil.example/x.apk"),
                "update url allowlist");
        check(Logic.extractSha256("SHA-256 (AegisVPN-v1.9.7.apk): "+h64,
                "AegisVPN-v1.9.7.apk").equals(h64), "extract labelled sha");
        check(Logic.extractSha256("SHA-256 (XAegisVPN-v1.9.7.apk): "+h64,
                "AegisVPN-v1.9.7.apk").isEmpty(), "extract sha no substring filename");
        try {
            String bounded = Logic.readBoundedUtf8(
                new java.io.ByteArrayInputStream("hello".getBytes("UTF-8")), 10);
            check("hello".equals(bounded), "bounded read ok");
            boolean threw=false;
            try { Logic.readBoundedUtf8(new java.io.ByteArrayInputStream(
                "hello world".getBytes("UTF-8")), 5); }
            catch (java.io.IOException e2) { threw=true; }
            check(threw, "bounded read overflow throws");
        } catch (Exception e3) { check(false, "bounded read exception "+e3); }
        check(Logic.isAdBlockingDns("94.140.14.14, 94.140.15.15"), "adguard pair ad-blocking");
        check(Logic.isAdBlockingDns("94.140.14.15"), "adguard family ad-blocking");
        check(!Logic.isAdBlockingDns("94.140.14.14, 1.1.1.1"), "mixed dns not ad-blocking");
        check(!Logic.isAdBlockingDns("1.1.1.1"), "cloudflare not ad-blocking");
        check(!Logic.isAdBlockingDns(""), "empty dns not ad-blocking");
        check(!Logic.isAdBlockingDns(null), "null dns not ad-blocking");
        check(Logic.ADGUARD_DNS.equals(Logic.effectiveDns(true, "", "10.2.0.1")),
                "adblock on overrides profile dns");
        check(Logic.ADGUARD_DNS.equals(Logic.effectiveDns(true, "1.1.1.1, 1.0.0.1", "10.2.0.1")),
                "adblock on overrides preset dns");
        check(Logic.ADGUARD_DNS.equals(Logic.effectiveDns(true, "8.8.8.8", null)),
                "adblock on overrides custom dns");
        check(Logic.ADGUARD_FAMILY_DNS.equals(Logic.effectiveDns(true,
                Logic.ADGUARD_FAMILY_DNS, "10.2.0.1")),
                "adblock on keeps family choice");
        check("1.1.1.1, 1.0.0.1".equals(Logic.effectiveDns(false, "", null)),
                "adblock off fallback dns");
        check("10.2.0.1".equals(Logic.effectiveDns(false, "", "10.2.0.1")),
                "adblock off profile dns");
        check("8.8.8.8".equals(Logic.effectiveDns(false, "8.8.8.8", "10.2.0.1")),
                "adblock off chosen dns");
        check(Logic.CHANGELOG.startsWith("v1.9.8"), "changelog top v1.9.8");
        System.out.println("ALL " + passed + " TESTS PASSED");
    }
}
