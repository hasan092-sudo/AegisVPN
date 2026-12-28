package com.shahriar.vpn;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** User settings applied to the profile config at connect time. */
public final class AppSettings {
    public static final String[] DNS_NAMES = {
            "Profile default", "Cloudflare (1.1.1.1)", "Google (8.8.8.8)",
            "AdGuard — blocks ads/trackers (94.140.14.14)", "Quad9 (9.9.9.9)",
            "Cloudflare — blocks malware (1.1.1.2)",
            "AdGuard Family — ads + adult sites (94.140.14.15)"};
    public static final String[] DNS_VALUES = {
            "", "1.1.1.1, 1.0.0.1", "8.8.8.8, 8.8.4.4",
            "94.140.14.14, 94.140.15.15", "9.9.9.9, 149.112.112.112",
            "1.1.1.2, 1.0.0.2", "94.140.14.15, 94.140.15.16"};

    private final SharedPreferences prefs;

    public AppSettings(Context ctx) {
        prefs = ctx.getSharedPreferences("shahriar_vpn", Context.MODE_PRIVATE);
    }

    public int dnsIndex() { return Math.max(0, Math.min(DNS_VALUES.length - 1, prefs.getInt("dns_index", 0))); }
    public void setDnsIndex(int i) {
        // Choosing a preset clears custom DNS, else preset silently does nothing.
        prefs.edit().putInt("dns_index", Math.max(0, Math.min(DNS_VALUES.length - 1, i)))
                .putString("custom_dns", "").apply();
    }
    public String dnsValue() {
        String custom = prefs.getString("custom_dns", "");
        // Corrupt/imported custom DNS must never reach the tunnel config.
        if (custom != null && !custom.isEmpty() && Logic.validDnsList(custom))
            return custom;
        int i = dnsIndex();
        return (i >= 0 && i < DNS_VALUES.length) ? DNS_VALUES[i] : "";
    }
    public String customDns(){return prefs.getString("custom_dns","");}
    /** Ad/tracker blocking, ON by default (Shahriar, 2026-12-28:
     *  ads inside other apps showed while the VPN was on). */
    public boolean adBlock() { return prefs.getBoolean("ad_block", true); }
    public void setAdBlock(boolean b) {
        prefs.edit().putBoolean("ad_block", b).apply();
    }
    public void setCustomDns(String v){prefs.edit().putString("custom_dns",v==null?"":v.trim()).apply();}
    public int animStyle(){return Logic.clampAnimStyle(prefs.getInt("anim_style",Logic.ANIM_SMOOTH));}
    public void setAnimStyle(int s){prefs.edit().putInt("anim_style",Logic.clampAnimStyle(s)).apply();}
    public int animSpeed(){return Math.max(0,Math.min(2,prefs.getInt("anim_speed",1)));}
    public void setAnimSpeed(int s){prefs.edit().putInt("anim_speed",Math.max(0,Math.min(2,s))).apply();}
    public boolean animStagger(){return prefs.getBoolean("anim_stagger",true);}
    public void setAnimStagger(boolean b){prefs.edit().putBoolean("anim_stagger",b).apply();}
    public int uiStyle(){return Logic.clampUiStyle(prefs.getInt("ui_style",0));}
    public void setUiStyle(int s){prefs.edit().putInt("ui_style",Logic.clampUiStyle(s)).apply();}
    public int accentCustom(){return prefs.getInt("accent_custom",0);}
    public void setAccentCustom(int c){prefs.edit().putInt("accent_custom",c).apply();}
    public int cornerRadius(){return Math.max(0,Math.min(3,prefs.getInt("corner_radius",1)));}
    public void setCornerRadius(int v){prefs.edit().putInt("corner_radius",Math.max(0,Math.min(3,v))).apply();}
    public int glassOpacity(){int v=prefs.getInt("glass_opacity",-1);return v<0?-1:Math.max(60,Math.min(255,v));}
    public void setGlassOpacity(int v){prefs.edit().putInt("glass_opacity",v<0?-1:Math.max(60,Math.min(255,v))).apply();}
    public int fontScale(){return Math.max(0,Math.min(3,prefs.getInt("font_scale",1)));}
    public void setFontScale(int v){prefs.edit().putInt("font_scale",Math.max(0,Math.min(3,v))).apply();}
    public int density(){return Math.max(0,Math.min(1,prefs.getInt("density",0)));}
    public void setDensity(int v){prefs.edit().putInt("density",Math.max(0,Math.min(1,v))).apply();}
    public int driftSpeed(){return Math.max(0,Math.min(2,prefs.getInt("drift_speed",1)));}
    public void setDriftSpeed(int v){prefs.edit().putInt("drift_speed",Math.max(0,Math.min(2,v))).apply();}
    public int pressEffect(){return Math.max(0,Math.min(3,prefs.getInt("press_effect",0)));}
    public void setPressEffect(int v){prefs.edit().putInt("press_effect",Math.max(0,Math.min(3,v))).apply();}
    public int hapticStrength(){return Math.max(0,Math.min(2,prefs.getInt("haptic_strength",1)));}
    public void setHapticStrength(int v){prefs.edit().putInt("haptic_strength",Math.max(0,Math.min(2,v))).apply();}
    public int customDuration(){return Logic.clampCustom(prefs.getInt("custom_duration",100),50,200);}
    public void setCustomDuration(int v){prefs.edit().putInt("custom_duration",Logic.clampCustom(v,50,200)).apply();}
    public int customOvershoot(){return Logic.clampCustom(prefs.getInt("custom_overshoot",100),0,200);}
    public void setCustomOvershoot(int v){prefs.edit().putInt("custom_overshoot",Logic.clampCustom(v,0,200)).apply();}
    public int customStaggerMs(){return Logic.clampCustom(prefs.getInt("custom_stagger_ms",45),0,200);}
    public void setCustomStaggerMs(int v){prefs.edit().putInt("custom_stagger_ms",Logic.clampCustom(v,0,200)).apply();}
    public int customDirection(){return Logic.clampCustom(prefs.getInt("custom_direction",0),0,4);}
    public void setCustomDirection(int v){prefs.edit().putInt("custom_direction",Logic.clampCustom(v,0,4)).apply();}
    public int customBg(){return prefs.getInt("custom_bg",0);}
    public void setCustomBg(int c){prefs.edit().putInt("custom_bg",c).apply();}
    public int customSurface(){return prefs.getInt("custom_surface",0);}
    public void setCustomSurface(int c){prefs.edit().putInt("custom_surface",c).apply();}
    public int customText(){return prefs.getInt("custom_text",0);}
    public void setCustomText(int c){prefs.edit().putInt("custom_text",c).apply();}
    public boolean batterySaver(){return prefs.getBoolean("battery_saver",false);}
    public void setBatterySaver(boolean b){prefs.edit().putBoolean("battery_saver",b).apply();}
    public boolean dataLimitPause(){return prefs.getBoolean("data_limit_pause",false);}
    public void setDataLimitPause(boolean b){prefs.edit().putBoolean("data_limit_pause",b).apply();}
    public Set<String> alwaysSsids(){return new HashSet<>(prefs.getStringSet("always_ssids",new HashSet<>()));}
    public void setAlwaysSsids(Set<String> s){prefs.edit().putStringSet("always_ssids",new HashSet<>(s)).apply();}
    public boolean haptics(){return prefs.getBoolean("haptics",true);}
    public void setHaptics(boolean b){prefs.edit().putBoolean("haptics",b).apply();}
    public boolean screenshotProtect(){return prefs.getBoolean("screenshot_protect",false);}
    public void setScreenshotProtect(boolean b){prefs.edit().putBoolean("screenshot_protect",b).apply();}
    public boolean autoMobile(){return prefs.getBoolean("auto_mobile",false);}
    public void setAutoMobile(boolean b){
        SharedPreferences.Editor e=prefs.edit().putBoolean("auto_mobile",b);
        // Explicitly enabling automation after Disconnect-restore is a
        // new instruction: clear the explicit-off suppression, else the
        // feature the user just turned on would be dead until a manual
        // connect. (Kill switch re-arms; no blackhole while simply off.)
        if(b)e.putBoolean("auto_connect_suppressed",false)
                .putBoolean("kill_suspended",false);
        e.apply();
    }
    public int dataAlertMb(){return Math.max(0,Math.min(1000000,prefs.getInt("data_alert_mb",0)));}
    public void setDataAlertMb(int v){prefs.edit().putInt("data_alert_mb",Math.max(0,Math.min(1000000,v))).apply();}
    public int appLockTimeoutMin(){return Math.max(0,Math.min(1440,prefs.getInt("app_lock_timeout",0)));}
    public void setAppLockTimeoutMin(int v){prefs.edit().putInt("app_lock_timeout",Math.max(0,Math.min(1440,v))).apply();}

    public int mtu() { int v = prefs.getInt("mtu", 0); return v <= 0 ? 0 : Math.max(576, Math.min(1500, v)); }
    public void setMtu(int v) { prefs.edit().putInt("mtu",
            v <= 0 ? 0 : Math.max(576, Math.min(1500, v))).apply(); }
    public int keepalive() { return Math.max(0, Math.min(600, prefs.getInt("keepalive", 0))); }
    public void setKeepalive(int v) { prefs.edit().putInt("keepalive",
            Math.max(0, Math.min(600, v))).apply(); }

    public boolean lanBypass() { return prefs.getBoolean("lan_bypass", false); }
    public void setLanBypass(boolean b) { prefs.edit().putBoolean("lan_bypass", b).apply(); }
    public boolean blockIpv6() { return prefs.getBoolean("block_ipv6", true); }
    public void setBlockIpv6(boolean b) { prefs.edit().putBoolean("block_ipv6", b).apply(); }

    public boolean autoMtu() { return prefs.getBoolean("auto_mtu", true); }
    public void setAutoMtu(boolean b) { prefs.edit().putBoolean("auto_mtu", b).apply(); }
    public boolean autoFailover() { return prefs.getBoolean("auto_failover", true); }
    public void setAutoFailover(boolean b) { prefs.edit().putBoolean("auto_failover", b).apply(); }
    public boolean startOnBoot() { return prefs.getBoolean("start_on_boot", false); }
    public void setStartOnBoot(boolean b) {
        SharedPreferences.Editor e = prefs.edit().putBoolean("start_on_boot", b);
        if (b) e.putBoolean("auto_connect_suppressed", false)
                .putBoolean("kill_suspended", false);
        e.apply();
    }
    /** All-day mode preset: real switches only — auto-failover/reconnect,
     *  start on boot, status notification. Battery exemption is prompted
     *  separately because Android requires the user's own tap. */
    public boolean allDayMode() { return prefs.getBoolean("all_day_mode", false); }
    public void setAllDayMode(boolean b) {
        SharedPreferences.Editor e = prefs.edit().putBoolean("all_day_mode", b);
        if (b) e.putBoolean("auto_failover", true)
                .putBoolean("start_on_boot", true)
                .putBoolean("auto_connect_suppressed", false)
                .putBoolean("kill_suspended", false)
                .putBoolean("status_notification", true);
        e.apply();
    }

    public boolean autoWifi() { return prefs.getBoolean("auto_wifi", false); }
    public void setAutoWifi(boolean b) {
        SharedPreferences.Editor e = prefs.edit().putBoolean("auto_wifi", b);
        if (b) e.putBoolean("auto_connect_suppressed", false)
                .putBoolean("kill_suspended", false);
        e.apply();
    }

    public Set<String> trustedSsids() {
        return new HashSet<>(prefs.getStringSet("trusted_ssids", new HashSet<>()));
    }
    public void setTrustedSsids(Set<String> s) {
        prefs.edit().putStringSet("trusted_ssids", new HashSet<>(s)).apply();
    }

    public String applyTo(String conf) {
        // Profile values win when the user setting is 0 (= profile):
        // forcing keepalive 25 / MTU 1420 over a provider-tuned profile
        // broke exactly the configs those values were tuned for. Defaults
        // are only filled in when the profile itself omits them.
        int ka = keepalive();
        if (ka == 0 && !Logic.allPeersHave(conf, "PersistentKeepalive"))
            ka = 25; // NAT mappings alive on mobile; profile silent
        int m = mtu();
        if (m == 0 && autoMtu() && Logic.configValue(conf, "MTU") == null)
            m = 1420; // WireGuard standard for a 1500 path, profile silent
        String profileDns = Logic.configValue(conf, "DNS");
        String dns = Logic.effectiveDns(adBlock(), dnsValue(), profileDns);
        if (lanBypass() && Logic.dnsListHasPrivate(dns))
            // Private resolver (10/8, 172.16/12, 192.168/16, CGNAT, ULA…)
            // is LAN-bypassed and would leak/fail: use tunnel DNS
            // (ad-blocking pair while ad-block is on).
            dns = adBlock() ? Logic.ADGUARD_DNS : "1.1.1.1, 1.0.0.1";
        return Logic.applySettings(conf, dns, m, ka, lanBypass(), blockIpv6());
    }

    public static String joinSsids(Set<String> s) {
        String[] a = s.toArray(new String[0]);
        Arrays.sort(a);
        return String.join(", ", a);
    }
}
