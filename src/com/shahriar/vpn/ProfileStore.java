package com.shahriar.vpn;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.io.FileInputStream;

/** Profiles live only in app-private storage. Configs contain private keys. */
public final class ProfileStore {
    public static final class Profile {
        public String id;        // internal tunnel name, e.g. shahriar1
        public String name;      // display name
        public String country;   // display label
        public String conf;      // full wg-quick config text
        public boolean favourite; public int order;
        public String tag = ""; // group/tag label, e.g. Work, Fast
        public boolean inPool = true; // in fastest/failover auto pool
    }

    private static final Object LOCK = new Object();
    private static List<Profile> cache; // invalidated on add/save/delete
    /** A WireGuard config is ~1 KB; anything huge is corrupt/hostile. */
    public static final int MAX_CONF_BYTES = 256 * 1024;
    private static final int MAX_CACHED_PROFILES = 500;
    private final File dir;
    private final SharedPreferences prefs;
    private final Context app;

    public ProfileStore(Context ctx) {
        app = ctx.getApplicationContext();
        dir = new File(ctx.getFilesDir(), "profiles");
        if (!dir.exists()) dir.mkdirs();
        prefs = ctx.getSharedPreferences("shahriar_vpn", Context.MODE_PRIVATE);
    }

    public SharedPreferences prefs() { return prefs; }

    private static Profile copy(Profile p) {
        Profile c = new Profile();
        c.id = p.id; c.name = p.name; c.country = p.country; c.conf = p.conf;
        c.favourite = p.favourite; c.order = p.order; c.inPool = p.inPool; c.tag = p.tag;
        return c;
    }
    public List<Profile> list() {
      synchronized (LOCK) {
        if (cache != null) {
            List<Profile> out = new ArrayList<>();
            for (Profile p : cache) out.add(copy(p));
            return out;
        }
        List<Profile> out = new ArrayList<>();
        File[] files = dir.listFiles((d, n) -> n.endsWith(".conf"));
        if (files == null) return out;
        java.util.Arrays.sort(files);
        for (File f : files) {
            try {
                if (f.length() > MAX_CONF_BYTES) {
                    AppLog.log(app, "Profile file too large, skipped: "
                            + f.getName() + " (" + f.length() + " bytes)");
                    continue;
                }
                Profile p = new Profile();
                p.id = f.getName().replace(".conf", "");
                p.conf = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                Properties meta = new Properties();
                File mf = new File(dir, p.id + ".meta");
                // Corrupt meta must not make the whole profile vanish.
                if (mf.exists()) try (FileInputStream in = new FileInputStream(mf)) {
                    meta.load(in);
                } catch (Exception e) {
                    meta.clear();
                    AppLog.log(app, "Corrupt profile meta (kept profile "
                            + "with defaults): " + p.id);
                }
                p.name = meta.getProperty("name", p.id);
                p.country = meta.getProperty("country", "");
                p.favourite = Boolean.parseBoolean(meta.getProperty("favourite","false"));
                try{p.order=Integer.parseInt(meta.getProperty("order","0"));}catch(Exception e){p.order=0;}
                p.inPool = Boolean.parseBoolean(meta.getProperty("pool","true"));
                p.tag = meta.getProperty("tag", "");
                out.add(p);
            } catch (Exception e) {
                AppLog.log(app, "Corrupt/unreadable profile skipped: "
                        + f.getName() + " (" + e.getClass().getSimpleName() + ")");
            }
        }
        out.sort((a,b)-> a.favourite!=b.favourite ? (a.favourite?-1:1)
                : a.order!=b.order ? Integer.compare(a.order,b.order) : a.id.compareTo(b.id));
        if (out.size() <= MAX_CACHED_PROFILES) {
            cache = new ArrayList<>();
            for (Profile p : out) cache.add(copy(p));
        } else {
            cache = null; // cap: never pin an unbounded profile cache
            AppLog.log(app, "Profile cache skipped: " + out.size()
                    + " profiles over cap");
        }
        return out;
      }
    }

    public Profile add(String name, String country, String conf) throws Exception {
      synchronized (LOCK) {
        int n = prefs.getInt("counter", 0) + 1;
        // commit(): apply() could lose the counter on process death and
        // the next add would overwrite an existing profile file.
        prefs.edit().putInt("counter", n).commit();
        while (new File(dir, Logic.tunnelId(n) + ".conf").exists()) {
            n++;
            prefs.edit().putInt("counter", n).commit();
        }
        Profile p = new Profile();
        p.id = Logic.tunnelId(n);
        p.name = name; p.country = country; p.conf = conf;
        cache = null;
        save(p);
        return p;
      }
    }

    public void save(Profile p) throws Exception {
      synchronized (LOCK) {
        if (p.id == null || !p.id.matches("shahriar\\d+"))
            throw new java.io.IOException("bad profile id");
        if (p.conf == null
                || p.conf.getBytes(StandardCharsets.UTF_8).length > MAX_CONF_BYTES)
            throw new java.io.IOException("profile config too large");
        write(new File(dir, p.id + ".conf"), p.conf);
        Properties meta = new Properties();
        meta.setProperty("name", p.name == null ? p.id : p.name);
        meta.setProperty("country", p.country == null ? "" : p.country);
        meta.setProperty("favourite", String.valueOf(p.favourite));
        meta.setProperty("order", String.valueOf(p.order));
        meta.setProperty("pool", String.valueOf(p.inPool));
        meta.setProperty("tag", p.tag == null ? "" : p.tag);
        File mf = new File(dir, p.id + ".meta");
        File tmp = new File(dir, p.id + ".meta.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            meta.store(out, "Aegis VPN profile");
            out.getFD().sync();
        }
        if (!tmp.renameTo(mf)) { tmp.delete(); throw new java.io.IOException("meta save failed"); }
        cache = null;
      }
    }

    /** Raw delete. Callers deleting the active/connecting profile must
     *  go through VpnController.deleteProfile (disconnects first). */
    public void delete(Profile p) {
      synchronized (LOCK) {
        if (p.id == null || !p.id.matches("shahriar\\d+")) return;
        boolean wasActive = p.id.equals(activeId());
        if (!new File(dir, p.id + ".conf").delete())
            AppLog.log(app, "Profile conf delete failed: " + p.id);
        new File(dir, p.id + ".meta").delete();
        cache = null;
        SharedPreferences.Editor e = prefs.edit()
                .remove("ping_" + p.id).remove("ping_at_" + p.id);
        if (wasActive) e.remove("active");
        if (p.id.equals(prefs.getString("tunnel_profile", null)))
            e.remove("tunnel_profile");
        e.commit();
      }
    }

    public String activeId() { return prefs.getString("active", null); }
    public void setActive(String id) { prefs.edit().putString("active", id).apply(); }

    public Profile byId(String id) {
        if (id == null) return null;
        for (Profile p : list()) if (p.id.equals(id)) return p;
        return null;
    }

    private static void write(File f, String text) throws Exception {
        // Atomic: process death mid-write must not corrupt the profile
        // (private key) — write temp, fsync, rename over.
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        tmp.setReadable(false, false); tmp.setReadable(true, true);
        tmp.setWritable(false, false); tmp.setWritable(true, true);
        if (!tmp.renameTo(f)) { tmp.delete(); throw new java.io.IOException("save failed"); }
    }
}
