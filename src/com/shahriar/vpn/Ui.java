package com.shahriar.vpn;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.animation.ValueAnimator;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.provider.Settings;

/**
 * Design system v1.8 — ink-navy layers, one mint accent, status colours systematic,
 * S-shield identity, dotted world map, hairlines, restraint everywhere.
 * Tokens follow design-system layering (primitive palette -> semantic roles
 * below -> component helpers); motion follows M3 Expressive (spatial spring
 * for position/scale, critically-damped effects for colour/alpha) and
 * motion-design-craft durations. Hero moment = connect ring; rest quiet.
 */
public final class Ui {
    public static boolean dark = true;
    public static int BG, BG2, CARD, CARD2, STROKE, TEXT, MUTED, FAINT,
            ACCENT, ACCENT2, DANGER, AMBER, ON_ACCENT, NAV_BG;

    // Central motion state: loaded once in init(), refreshed by reload()
    // when a picker changes it. Every screen reads THIS, never prefs
    // directly, so one style change applies everywhere at once and no
    // per-screen override can fight another.
    public static int motionStyle = Logic.DEFAULT_ANIM_STYLE;
    public static int motionSpeed = 1;
    public static int pressEffect = 0;
    public static boolean motionStagger = true;
    public static int driftSpeed = 1;
    public static boolean batterySaver = false;
    public static float radiusFactor = 1f;
    public static float fontScale = 1f;
    public static float densityFactor = 1f;
    public static int cardAlpha = 255;
    public static int customDuration = 100, customOvershoot = 100;
    public static int customStaggerMs = 45, customDirection = 0;

    public static void init(Context ctx) {
        android.content.SharedPreferences prefs = ctx.getSharedPreferences(
                "shahriar_vpn", Context.MODE_PRIVATE);
        int theme = prefs.getInt("theme", 0); // 0 system, 1 dark, 2 light
        boolean sysDark = (ctx.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        // Theme 0 = System: genuinely follows the phone's dark/light mode.
        dark = theme == 1 || (theme == 0 && sysDark);
        int style = Logic.clampUiStyle(prefs.getInt("ui_style", 0));
        int[] pal = Logic.uiPalette(style, dark);
        BG = pal[0]; BG2 = pal[1]; CARD = pal[2]; CARD2 = pal[3]; STROKE = pal[4];
        TEXT = pal[5]; MUTED = pal[6]; FAINT = pal[7]; ACCENT = pal[8];
        ACCENT2 = pal[9]; DANGER = pal[10]; AMBER = pal[11]; ON_ACCENT = pal[12];
        NAV_BG = (0xF2 << 24) | (pal[13] & 0xFFFFFF);
        int cBg = prefs.getInt("custom_bg", 0);
        if (cBg != 0) { BG = cBg; BG2 = blend(cBg, 0xFFFFFFFF, dark ? 0.06f : 0.0f); }
        int cSurf = prefs.getInt("custom_surface", 0);
        if (cSurf != 0) { CARD = cSurf; CARD2 = blend(cSurf, 0xFFFFFFFF, dark ? 0.08f : 0.0f); }
        int cText = prefs.getInt("custom_text", 0);
        if (cText != 0) { TEXT = cText; MUTED = blend(cText, BG, 0.35f); FAINT = blend(cText, BG, 0.5f); }
        int accent = prefs.getInt("accent_custom", 0);
        if (accent != 0) {
            ACCENT = accent;
            ON_ACCENT = Logic.onAccentFor(accent);
        }
        float[] cornerFactors = {0.35f, 1f, 1.55f, 2.3f};
        int corner = Math.max(0, Math.min(3, prefs.getInt("corner_radius", 1)));
        radiusFactor = Logic.UI_RADIUS[style] * cornerFactors[corner];
        int glass = prefs.getInt("glass_opacity", -1);
        cardAlpha = glass < 0 ? Logic.UI_CARD_ALPHA[style]
                : Math.max(60, Math.min(255, glass));
        float[] fontFactors = {0.9f, 1f, 1.12f, 1.25f};
        fontScale = fontFactors[Math.max(0, Math.min(3, prefs.getInt("font_scale", 1)))];
        densityFactor = prefs.getInt("density", 0) == 1 ? 0.88f : 1f;
        reloadMotion(ctx);
    }
    /** Refresh central motion state from prefs (call after any picker). */
    public static void reloadMotion(Context ctx) {
        android.content.SharedPreferences prefs = ctx.getSharedPreferences(
                "shahriar_vpn", Context.MODE_PRIVATE);
        motionStyle = Logic.clampAnimStyle(
                prefs.getInt("anim_style", Logic.DEFAULT_ANIM_STYLE));
        motionSpeed = Math.max(0, Math.min(2, prefs.getInt("anim_speed", 1)));
        pressEffect = Math.max(0, Math.min(3, prefs.getInt("press_effect", 0)));
        motionStagger = prefs.getBoolean("anim_stagger", true);
        driftSpeed = Math.max(0, Math.min(2, prefs.getInt("drift_speed", 1)));
        batterySaver = prefs.getBoolean("battery_saver", false);
        customDuration = Logic.clampCustom(prefs.getInt("custom_duration", 100), 50, 200);
        customOvershoot = Logic.clampCustom(prefs.getInt("custom_overshoot", 100), 0, 200);
        customStaggerMs = Logic.clampCustom(prefs.getInt("custom_stagger_ms", 45), 0, 200);
        customDirection = Logic.clampCustom(prefs.getInt("custom_direction", 0), 0, 4);
    }
    static int blend(int a, int b, float t) {
        return Color.rgb((int) (Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                (int) (Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                (int) (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }
    static int withAlpha(int color, int alpha) {
        return (alpha << 24) | (color & 0xFFFFFF);
    }

    public static Typeface medium() { return Typeface.create("sans-serif-medium", Typeface.NORMAL); }
    public static Typeface regular() { return Typeface.create("sans-serif", Typeface.NORMAL); }
    public static Typeface light() { return Typeface.create("sans-serif-light", Typeface.NORMAL); }
    public static Typeface semibold() { return Typeface.create("sans-serif", Typeface.BOLD); }

    /** Respect Android "Remove animations" (ANIMATOR_DURATION_SCALE == 0). */
    public static boolean reducedMotion(Context c) {
        try {
            return Settings.Global.getFloat(c.getContentResolver(),
                    Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
        } catch (Exception e) { return false; }
    }
    /** Spatial spring feel (position/scale), overshoot kept under ~10%. */
    public static OvershootInterpolator spring() { return new OvershootInterpolator(1.1f); }
    /** Effects easing (colour/alpha): critically damped, never overshoots. */
    public static DecelerateInterpolator effects() { return new DecelerateInterpolator(1.6f); }

    // ---- Animation style engine (v1.8.1): user-chosen style drives every
    // animation in the app. Each style has its own curve + transform
    // (Logic.animCurve / animFrom), so styles look visibly different.
    public static int animStyle(Context c) { return motionStyle; }
    public static int animSpeed(Context c) { return motionSpeed; }
    /** Effective style: system Remove-animations always wins (forces Off). */
    public static int effectiveStyle(Context c) {
        return reducedMotion(c) ? Logic.ANIM_OFF : animStyle(c);
    }
    public static boolean animOn(Context c) {
        return effectiveStyle(c) != Logic.ANIM_OFF;
    }
    public static long dur(Context c, long baseMs) {
        return Math.max(1, Math.round(Logic.animDurationMs(effectiveStyle(c),
                animSpeed(c), baseMs) * customDuration / 100f));
    }
    /** Interpolator that follows the chosen style's own curve. */
    public static android.view.animation.Interpolator styleInterp(Context c) {
        final int s = effectiveStyle(c);
        return t -> Logic.animCurve(s, t);
    }
    /** Colour/alpha/toggle interpolator: style flavour, clamped 0..1. */
    public static android.view.animation.Interpolator effectsInterp(Context c) {
        final int s = effectiveStyle(c);
        return t -> Logic.effectsCurve(s, t);
    }
    private static float clamp01(float v) { return Math.max(0f, Math.min(1f, v)); }
    private static void applyTransform(View v, int style, float t, int dir,
                                       float density) {
        float[] tr = Logic.customTransformAt(style, t, dir, customOvershoot, customDirection);
        v.setAlpha(tr[0]);
        v.setTranslationX(tr[1] * density);
        v.setTranslationY(tr[2] * density);
        v.setScaleX(tr[3]); v.setScaleY(tr[3]);
        v.setRotationX(tr[4]);
        if (tr[4] != 0f) v.setCameraDistance(9000f * density);
    }
    private static void resetTransform(View v) {
        v.setAlpha(1f); v.setTranslationX(0f); v.setTranslationY(0f);
        v.setScaleX(1f); v.setScaleY(1f); v.setRotationX(0f);
    }
    /** Entrance in the chosen style. dir: +1 forward, -1 back, 0 neutral.
     *  One tracked animator per view, generation-guarded: a superseded
     *  animator's cancel/end callbacks are no-ops, so enter/exit/press
     *  can never fight over the same transform (and View tags, which
     *  other code may own, are never touched). */
    private static final java.util.WeakHashMap<View, ValueAnimator>
            trackedAnimators = new java.util.WeakHashMap<>();
    private static final java.util.WeakHashMap<View, Integer>
            trackedGenerations = new java.util.WeakHashMap<>();
    private static final java.util.WeakHashMap<View, View.OnAttachStateChangeListener>
            detachListeners = new java.util.WeakHashMap<>();
    private static int nextGeneration(View v) {
        Integer g = trackedGenerations.get(v);
        int next = (g == null ? 0 : g) + 1;
        trackedGenerations.put(v, next);
        return next;
    }
    private static boolean isCurrent(View v, int generation) {
        Integer g = trackedGenerations.get(v);
        return g != null && g == generation;
    }
    private static void cancelTracked(View v) {
        nextGeneration(v); // supersede: old callbacks become no-ops
        ValueAnimator a = trackedAnimators.remove(v);
        if (a != null) a.cancel();
        View.OnAttachStateChangeListener l = detachListeners.remove(v);
        if (l != null) v.removeOnAttachStateChangeListener(l);
    }
    private static void trackAnimator(View v, ValueAnimator a,
                                      int generation) {
        trackedAnimators.put(v, a);
        View.OnAttachStateChangeListener old = detachListeners.remove(v);
        if (old != null) v.removeOnAttachStateChangeListener(old);
        View.OnAttachStateChangeListener l =
                new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View x) { }
            @Override public void onViewDetachedFromWindow(View x) {
                // Detach cancels the CURRENT animator; its listener
                // (still current generation) resets/finishes once.
                if (isCurrent(v, generation)) a.cancel();
                detachListeners.remove(v);
                v.removeOnAttachStateChangeListener(this);
            }
        };
        detachListeners.put(v, l);
        v.addOnAttachStateChangeListener(l);
    }
    public static void animateEnter(View v, long baseMs, long delayMs, int dir) {
        try { animateEnterImpl(v, baseMs, delayMs, dir); }
        catch (Throwable t) { try { resetTransform(v); } catch (Throwable ignored) { } }
    }
    private static void animateEnterImpl(View v, long baseMs, long delayMs, int dir) {
        Context c = v.getContext();
        int style = effectiveStyle(c);
        v.animate().cancel(); cancelTracked(v);
        if (style == Logic.ANIM_OFF) { resetTransform(v); return; }
        final int generation = nextGeneration(v);
        final float density = v.getResources().getDisplayMetrics().density;
        final int d = dir == 0 ? 1 : dir;
        applyTransform(v, style, 0f, d, density);
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(dur(c, baseMs));
        a.setStartDelay(delayMs);
        a.addUpdateListener(an -> {
            if (isCurrent(v, generation)) applyTransform(v, style,
                    (Float) an.getAnimatedValue(), d, density);
        });
        a.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator an) {
                if (!isCurrent(v, generation)) return;
                trackedAnimators.remove(v);
                resetTransform(v);
            }
            @Override public void onAnimationCancel(android.animation.Animator an) {
                if (!isCurrent(v, generation)) return;
                trackedAnimators.remove(v);
                resetTransform(v);
            }
        });
        trackAnimator(v, a, generation);
        a.start();
    }
    /** Exit in the chosen style (reverse transform, exit ~70% of enter). */
    public static void animateExit(View v, long baseMs, Runnable end) {
        try { animateExitImpl(v, baseMs, end); }
        catch (Throwable t) { try { resetTransform(v); } catch (Throwable ignored) { }
            if (end != null) try { end.run(); } catch (Throwable ignored) { } }
    }
    private static void animateExitImpl(View v, long baseMs, Runnable end) {
        Context c = v.getContext();
        int style = effectiveStyle(c);
        v.animate().cancel(); cancelTracked(v);
        if (style == Logic.ANIM_OFF) { resetTransform(v); if (end != null) end.run(); return; }
        final int generation = nextGeneration(v);
        final float density = v.getResources().getDisplayMetrics().density;
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(dur(c, baseMs));
        // Exit = entrance transform played backwards along the same curve.
        a.addUpdateListener(an -> {
            if (isCurrent(v, generation)) applyTransform(v, style,
                    1f - (Float) an.getAnimatedValue(), 1, density);
        });
        final boolean[] done = {false};
        Runnable finish = () -> {
            // Superseded by a newer enter/press: the exit end action
            // (remove overlay etc.) must NOT run.
            if (done[0] || !isCurrent(v, generation)) return;
            done[0] = true;
            trackedAnimators.remove(v);
            resetTransform(v);
            if (end != null) end.run();
        };
        a.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator an) { finish.run(); }
            @Override public void onAnimationCancel(android.animation.Animator an) { finish.run(); }
        });
        trackAnimator(v, a, generation);
        a.start();
    }

    /** Press feedback in the chosen style: each style presses differently. */
    public static void pressFeedback(View v) {
        try { pressFeedbackImpl(v); }
        catch (Throwable t) { try { resetTransform(v); } catch (Throwable ignored) { } }
    }
    private static void pressFeedbackImpl(View v) {
        Context c = v.getContext();
        int press = pressEffect; // 0 follow style, 1 none, 2 scale, 3 fade
        if (press == 1 || reducedMotion(c)) return;
        int style = press == 2 ? Logic.ANIM_SCALE
                : press == 3 ? Logic.ANIM_FADE : effectiveStyle(c);
        if (style == Logic.ANIM_OFF || style == Logic.ANIM_MINIMAL) return;
        v.animate().cancel(); cancelTracked(v);
        final int generation = nextGeneration(v);
        float density = v.getResources().getDisplayMetrics().density;
        // compress phase, then release along the style's own curve.
        // Both phases are tracked ValueAnimators under one generation:
        // a newer enter/exit/press supersedes the release instead of
        // the old ViewPropertyAnimator end-action starting a fight.
        Runnable release = () -> {
            if (!isCurrent(v, generation)) return;
            ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
            a.setDuration(dur(c, Logic.MOTION_MICRO_MS));
            float sx = v.getScaleX(), sy = v.getScaleY();
            float tx = v.getTranslationX(), ty = v.getTranslationY();
            float rx = v.getRotationX(), al = v.getAlpha();
            a.addUpdateListener(an -> {
                if (!isCurrent(v, generation)) return;
                float k = 1f - Logic.animCurve(style, (Float) an.getAnimatedValue());
                v.setScaleX(1f - (1f - sx) * k);
                v.setScaleY(1f - (1f - sy) * k);
                v.setTranslationX(tx * k);
                v.setTranslationY(ty * k);
                v.setRotationX(rx * k);
                v.setAlpha(clamp01(1f - (1f - al) * k));
            });
            a.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator an) {
                    if (!isCurrent(v, generation)) return;
                    trackedAnimators.remove(v);
                    resetTransform(v);
                }
                @Override public void onAnimationCancel(android.animation.Animator an) {
                    if (!isCurrent(v, generation)) return;
                    trackedAnimators.remove(v);
                    resetTransform(v);
                }
            });
            trackAnimator(v, a, generation);
            a.start();
        };
        switch (style) {
            case Logic.ANIM_FADE: case Logic.ANIM_BLUR_FADE:
                v.setAlpha(0.55f); release.run(); break;
            case Logic.ANIM_SLIDE:
                v.setTranslationX(7 * density); release.run(); break;
            case Logic.ANIM_RISE:
                v.setTranslationY(6 * density); release.run(); break;
            case Logic.ANIM_FLIP:
                v.setCameraDistance(9000f * density);
                v.setRotationX(14f); release.run(); break;
            case Logic.ANIM_SCALE: case Logic.ANIM_ELASTIC:
                v.setScaleX(0.90f); v.setScaleY(0.90f); release.run(); break;
            case Logic.ANIM_BOUNCY:
                v.setScaleX(1.05f); v.setScaleY(0.92f); release.run(); break;
            default: { // Smooth / Spring: quick compress, then release
                ValueAnimator compress = ValueAnimator.ofFloat(1f, 0.965f);
                compress.setDuration(Math.max(1, dur(c, 90)));
                compress.setInterpolator(effects());
                compress.addUpdateListener(an -> {
                    if (!isCurrent(v, generation)) return;
                    float k = (Float) an.getAnimatedValue();
                    v.setScaleX(k); v.setScaleY(k);
                });
                compress.addListener(
                        new android.animation.AnimatorListenerAdapter() {
                    @Override public void onAnimationEnd(
                            android.animation.Animator an) {
                        if (isCurrent(v, generation)) release.run();
                    }
                });
                trackAnimator(v, compress, generation);
                compress.start();
                break;
            }
        }
    }
    /** Ripple foreground clipped to the view's rounded background shape. */
    public static void addRipple(View v, int radiusDp) {
        float d = v.getResources().getDisplayMetrics().density;
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(0xFFFFFFFF);
        mask.setCornerRadius(radiusDp * radiusFactor * d);
        int ripple = Color.argb(dark ? 42 : 34, Color.red(ACCENT2),
                Color.green(ACCENT2), Color.blue(ACCENT2));
        v.setForeground(new RippleDrawable(
                ColorStateList.valueOf(ripple), null, mask));
    }
    /** Staggered entrance for a page's direct children (cards/sections),
     *  each child entering in the chosen style. One entrance layer only:
     *  when children stagger, the page itself does not also slide. */
    public static void staggerIn(android.view.ViewGroup root) {
        try { staggerInImpl(root); }
        catch (Throwable t) { try { resetTransform(root); } catch (Throwable ignored) { } }
    }
    private static void staggerInImpl(android.view.ViewGroup root) {
        Context c = root.getContext();
        int style = effectiveStyle(c);
        if (style == Logic.ANIM_OFF) return;
        boolean stagger = Logic.animStaggers(style) && motionStagger;
        int shown = 0;
        for (int i = 0; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            if (child.getVisibility() == View.GONE) continue;
            long delay = stagger
                    ? Math.round(customStaggerMs * shown
                            * Logic.animSpeedFactor(animSpeed(c)))
                    : 0;
            animateEnter(child, Logic.MOTION_ENTER_MS, delay, 1);
            shown++;
        }
    }

    public static GradientDrawable rounded(Context c, int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusDp * radiusFactor * c.getResources().getDisplayMetrics().density);
        return g;
    }

    public static GradientDrawable outlined(Context c, int fill, int radiusDp) {
        float d = c.getResources().getDisplayMetrics().density;
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{blend(fill, 0xFFFFFFFF, dark ? 0.05f : 0.0f), fill});
        g.setCornerRadius(radiusDp * radiusFactor * d);
        g.setStroke(Math.max(1, (int) d), STROKE);
        return g;
    }

    public static GradientDrawable glassCard(Context c) {
        float d = c.getResources().getDisplayMetrics().density;
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{withAlpha(blend(CARD, 0xFFFFFFFF, dark ? 0.055f : 0.0f), cardAlpha),
                        withAlpha(CARD, cardAlpha)});
        g.setCornerRadius(20 * radiusFactor * d);
        g.setStroke(Math.max(1, (int) d), STROKE);
        return g;
    }

    public static GradientDrawable gradientPill(Context c, int c1, int c2, int radiusDp) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT, new int[]{c1, c2});
        g.setCornerRadius(radiusDp * radiusFactor * c.getResources().getDisplayMetrics().density);
        return g;
    }

    public static String countryCode(String country, String name) {
        String s = ((country == null ? "" : country) + " " + (name == null ? "" : name))
                .toLowerCase(java.util.Locale.US);
        String[][] map = {
                {"singapore", "SG"}, {"japan", "JP"}, {"united states", "US"}, {"usa", "US"},
                {"america", "US"}, {"canada", "CA"}, {"netherlands", "NL"}, {"holland", "NL"},
                {"germany", "DE"}, {"france", "FR"}, {"united kingdom", "GB"}, {"britain", "GB"},
                {"australia", "AU"}, {"hong kong", "HK"}, {"india", "IN"}, {"romania", "RO"},
                {"poland", "PL"}, {"norway", "NO"}, {"switzerland", "CH"}, {"mexico", "MX"},
                {"bangladesh", "BD"}, {"korea", "KR"}, {"spain", "ES"}, {"italy", "IT"},
                {"sweden", "SE"}, {"finland", "FI"}, {"iceland", "IS"}, {"ireland", "IE"}};
        for (String[] e : map) if (s.contains(e[0])) return e[1];
        if (s.contains("us-free") || s.contains("us free")) return "US";
        String t = (country == null ? "" : country.trim());
        if (t.length() >= 2) return t.substring(0, 2).toUpperCase(java.util.Locale.US);
        return "VPN";
    }

    /** Premium background v1.9.3: quiet layered depth — deep vertical
     *  gradient, one soft aurora wash from the top (accent2 -> accent,
     *  very low alpha), faint concentric arcs upper-right, diagonal
     *  sheen, gentle vignette. No dotted map, no blobs: restraint is
     *  what reads professional (Mullvad/Proton lesson). Cached paints,
     *  drift pauses off-screen / reduced-motion / battery saver. */
    public static final class BgView extends View {
        private float phase = 0f;
        private boolean paused = false;
        private boolean invalidateScheduled = false;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        public BgView(Context c) { super(c); }
        /** Pause drift while an overlay covers this background (no dual
         *  BgView animating); resuming restarts drift immediately. */
        public void setPaused(boolean v) {
            if (paused == v) return;
            paused = v;
            if (!v) { invalidateScheduled = false; invalidate(); }
        }
        @Override protected void onDetachedFromWindow() {
            invalidateScheduled = false;
            super.onDetachedFromWindow();
        }
        public boolean isPaused() { return paused; }
        @Override public boolean isOpaque() { return true; }
        @Override protected void onDraw(Canvas cv) {
            invalidateScheduled = false;
            int w = getWidth(), h = getHeight();
            p.setAlpha(255); p.setColor(0xFFFFFFFF); p.setStyle(Paint.Style.FILL);
            // base: deep top -> darker bottom, slight diagonal
            p.setShader(new LinearGradient(0, 0, w * 0.55f, h, BG2, BG, Shader.TileMode.CLAMP));
            cv.drawRect(0, 0, w, h, p);
            p.setShader(null);
            boolean still = paused || !animOn(getContext())
                    || Logic.animDriftFactor(animStyle(getContext())) == 0f
                    || batterySaver;
            if (!still) {
                float[] driftFactors = {0.45f, 1f, 2.1f};
                phase += 0.006f * Logic.animDriftFactor(animStyle(getContext()))
                        * driftFactors[driftSpeed];
            }
            float ax = (float) Math.sin(phase) * w * 0.05f;
            // aurora wash: two overlapping soft glows, top only
            glow(cv, w * 0.28f + ax, -h * 0.06f, w * 0.95f, ACCENT2, dark ? 30 : 16);
            glow(cv, w * 0.78f - ax, -h * 0.02f, w * 0.80f, ACCENT, dark ? 22 : 12);
            // concentric arcs, upper-right, hairline faint
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, w * 0.0016f));
            for (int i = 0; i < 4; i++) {
                float r = w * (0.34f + i * 0.17f);
                p.setColor(Color.argb(dark ? 26 - i * 5 : 30 - i * 6,
                        Color.red(ACCENT2), Color.green(ACCENT2), Color.blue(ACCENT2)));
                cv.drawCircle(w * 1.02f, -h * 0.04f, r, p);
            }
            // diagonal sheen band, barely there
            p.setStyle(Paint.Style.FILL);
            p.setShader(new LinearGradient(0, h * 0.30f, w, h * 0.62f,
                    Color.TRANSPARENT,
                    Color.argb(dark ? 10 : 14, 255, 255, 255), Shader.TileMode.CLAMP));
            cv.drawRect(0, h * 0.30f, w, h * 0.62f, p);
            p.setShader(null);
            // bottom fade to pure BG so nav sits clean
            p.setShader(new LinearGradient(0, h * 0.78f, 0, h,
                    Color.TRANSPARENT, BG, Shader.TileMode.CLAMP));
            cv.drawRect(0, h * 0.78f, w, h, p);
            p.setShader(null);
            if (!still && isShown() && getWindowVisibility() == View.VISIBLE
                    && !invalidateScheduled) {
                invalidateScheduled = true;
                postInvalidateDelayed(90);
            }
        }
        private void glow(Canvas cv, float x, float y, float r, int color, int alpha) {
            int c = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
            p.setStyle(Paint.Style.FILL);
            p.setShader(new RadialGradient(x, y, r, c, Color.TRANSPARENT, Shader.TileMode.CLAMP));
            cv.drawCircle(x, y, r, p);
            p.setShader(null);
        }
    }

    /** Brand mark v1.8: Aegis — bold shield (aegis) with an A cut through it.
     *  Geometric, one accent, legible at launcher size, name-independent. */
    public static void drawLogo(Canvas cv, float cx, float cy, float size, boolean onDark) {
        float u = size / 100f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Path sh = new Path();
        sh.moveTo(cx, cy - 42*u);
        sh.cubicTo(cx + 12*u, cy - 35*u, cx + 24*u, cy - 33*u, cx + 34*u, cy - 32*u);
        sh.lineTo(cx + 34*u, cy + 4*u);
        sh.cubicTo(cx + 34*u, cy + 25*u, cx + 19*u, cy + 37*u, cx, cy + 44*u);
        sh.cubicTo(cx - 19*u, cy + 37*u, cx - 34*u, cy + 25*u, cx - 34*u, cy + 4*u);
        sh.lineTo(cx - 34*u, cy - 32*u);
        sh.cubicTo(cx - 24*u, cy - 33*u, cx - 12*u, cy - 35*u, cx, cy - 42*u);
        sh.close();
        p.setStyle(Paint.Style.FILL);
        p.setShader(new LinearGradient(cx - 34*u, cy - 42*u, cx + 34*u, cy + 44*u,
                ACCENT2, ACCENT, Shader.TileMode.CLAMP));
        cv.drawPath(sh, p);
        p.setShader(null);
        // A: two bold legs + crossbar, endpoint dot = exit node
        Path a = new Path();
        a.moveTo(cx - 16*u, cy + 22*u);
        a.lineTo(cx, cy - 20*u);
        a.lineTo(cx + 16*u, cy + 22*u);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(10f * u);
        p.setColor(onDark ? 0xFF07090F : 0xFFFFFFFF);
        cv.drawPath(a, p);
        cv.drawLine(cx - 8.5f*u, cy + 8*u, cx + 8.5f*u, cy + 8*u, p);
    }

    public static final class LogoView extends View {
        public LogoView(Context c) { super(c); }
        @Override protected void onDraw(Canvas cv) {
            drawLogo(cv, getWidth() / 2f, getHeight() / 2f,
                    Math.min(getWidth(), getHeight()) * 0.96f, dark);
        }
    }

    /** Hero connect button: gradient disc, animated state ring, power glyph. */
    public static final class HeroView extends View {
        public static final int OFF = 0, CONNECTING = 1, ON = 2, BLOCKED = 3, PAUSED = 4, WARNING = 5;
        private int state = OFF;
        private float phase = 0f;
        private int shownColor = FAINT;   // morphs between state colours
        private ValueAnimator morph;
        private boolean invalidateScheduled = false;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        public HeroView(Context c) { super(c); setClickable(true); }
        private int stateColor(int s) {
            return s == ON ? ACCENT : s == BLOCKED ? DANGER
                    : s == WARNING ? DANGER
                    : s == CONNECTING ? AMBER : s == PAUSED ? AMBER : FAINT;
        }
        public void setState(int s) {
            if (s == state) { invalidate(); return; }
            state = s;
            // Effects spring: colour cross-fades, never overshoots.
            if (morph != null) morph.cancel();
            final int from = shownColor, to = stateColor(s);
            if (!animOn(getContext())) { shownColor = to; invalidate(); return; }
            final ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
            morph = a;
            a.setDuration(dur(getContext(), Logic.MOTION_PAGE_MS));
            a.setInterpolator(effectsInterp(getContext()));
            a.addUpdateListener(an -> {
                if (morph != a) return;
                shownColor = Logic.blendArgb(from, to,
                        (Float) an.getAnimatedValue());
                invalidate();
            });
            a.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(
                        android.animation.Animator an) {
                    if (morph == a) { morph = null; shownColor = to; }
                }
                @Override public void onAnimationCancel(
                        android.animation.Animator an) {
                    if (morph == a) morph = null;
                }
            });
            a.start();
        }
        public int getState() { return state; }

        @Override protected void onDetachedFromWindow() {
            if (morph != null) { morph.cancel(); morph = null; }
            invalidateScheduled = false;
            super.onDetachedFromWindow();
        }
        @Override protected void onDraw(Canvas cv) {
            invalidateScheduled = false;
            float w = getWidth(), h = getHeight();
            float cx = w / 2f, cy = h / 2f;
            float ringR = Math.min(w, h) / 2f - dp(14);
            float discR = ringR - dp(17);
            int main = shownColor;
            phase += 0.03f;
            // soft aura only when active
            if (state != OFF) {
                p.setStyle(Paint.Style.FILL);
                p.setShader(new RadialGradient(cx, cy, ringR + dp(10),
                        Color.argb(state == ON ? 46 : 34, Color.red(main),
                                Color.green(main), Color.blue(main)),
                        Color.TRANSPARENT, Shader.TileMode.CLAMP));
                cv.drawCircle(cx, cy, ringR + dp(10), p);
                p.setShader(null);
            }
            // hairline track + orbit ticks
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(dp(1.2f));
            p.setColor(Color.argb(dark ? 90 : 110, Color.red(STROKE),
                    Color.green(STROKE), Color.blue(STROKE)));
            cv.drawCircle(cx, cy, ringR, p);
            // state arc, thin and precise
            RectF arc = new RectF(cx - ringR, cy - ringR, cx + ringR, cy + ringR);
            p.setStrokeWidth(dp(3));
            if (state == ON) {
                p.setShader(new android.graphics.SweepGradient(cx, cy,
                        new int[]{ACCENT2, ACCENT, ACCENT2}, null));
                float pulse = 0.82f + 0.18f * (float) Math.sin(phase * 2f);
                p.setAlpha((int) (255 * pulse));
                cv.drawArc(arc, -90, 360, false, p);
                p.setShader(null); p.setAlpha(255);
            } else if (state == CONNECTING) {
                p.setColor(AMBER);
                cv.drawArc(arc, phase * 240f, 96, false, p);
                p.setColor(ACCENT);
                cv.drawArc(arc, phase * 240f + 180, 40, false, p);
            } else if (state == BLOCKED || state == WARNING) {
                p.setColor(main);
                for (int i = 0; i < 4; i++) cv.drawArc(arc, i * 90f + 10, 58, false, p);
            } else if (state == PAUSED) {
                p.setColor(main);
                cv.drawArc(arc, -90, 180, false, p);
            }
            // glass disc + S-shield mark (no power glyph)
            p.setStyle(Paint.Style.FILL);
            p.setShader(new LinearGradient(cx, cy - discR, cx, cy + discR,
                    CARD2, CARD, Shader.TileMode.CLAMP));
            cv.drawCircle(cx, cy, discR, p);
            p.setShader(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, dp(1)));
            p.setColor(Color.argb(dark ? 70 : 90, 255, 255, 255));
            if (!dark) p.setColor(STROKE);
            cv.drawCircle(cx, cy, discR - dp(1), p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, dp(1)));
            p.setColor(Color.argb(dark ? 42 : 60, Color.red(main), Color.green(main), Color.blue(main)));
            cv.drawCircle(cx, cy, discR - dp(9), p);
            drawLogo(cv, cx, cy, discR * 1.06f, dark);
            if (state == PAUSED) { // pause bars over the mark, unambiguous
                p.setStyle(Paint.Style.FILL);
                p.setColor(Color.argb(dark ? 235 : 245, Color.red(AMBER),
                        Color.green(AMBER), Color.blue(AMBER)));
                float bw = discR * 0.16f, bh = discR * 0.62f, gap = discR * 0.14f;
                cv.drawRoundRect(new RectF(cx - gap - bw, cy - bh / 2,
                        cx - gap, cy + bh / 2), bw / 2, bw / 2, p);
                cv.drawRoundRect(new RectF(cx + gap, cy - bh / 2,
                        cx + gap + bw, cy + bh / 2), bw / 2, bw / 2, p);
            }
            if (animOn(getContext()) && (state == ON || state == CONNECTING || state == WARNING) && isShown()
                    && getWindowVisibility() == View.VISIBLE
                    && !invalidateScheduled) {
                invalidateScheduled = true;
                postInvalidateDelayed(50);
            }
        }
        private float dp(float v) { return v * getResources().getDisplayMetrics().density; }
    }

    /** Vector icons drawn in code — no emoji, no bitmap assets. */
    public static final class IconView extends View {
        public static final int HOME = 0, GLOBE = 1, SHIELD = 2, GEAR = 3, BOLT = 4,
                DOWN = 5, UP = 6, CLOCK = 7, WIFI = 8, LOCK = 9, CHECK = 10,
                GAUGE = 11, LIST = 12, PLUS = 13, QR = 14, CHART = 15;
        private final int kind;
        private int color;
        public IconView(Context c, int kind, int color) {
            super(c); this.kind = kind; this.color = color;
        }
        public void setColor(int c) { color = c; invalidate(); }
        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight(), s = Math.min(w, h);
            float cx = w / 2f, cy = h / 2f, u = s / 24f;
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(color);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.75f * u);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            Path path = new Path();
            switch (kind) {
                case HOME:
                    path.moveTo(cx - 8*u, cy + 1*u); path.lineTo(cx, cy - 8*u);
                    path.lineTo(cx + 8*u, cy + 1*u);
                    path.moveTo(cx - 5.5f*u, cy - 1*u); path.lineTo(cx - 5.5f*u, cy + 8*u);
                    path.lineTo(cx + 5.5f*u, cy + 8*u); path.lineTo(cx + 5.5f*u, cy - 1*u);
                    break;
                case GLOBE:
                    cv.drawCircle(cx, cy, 8.5f*u, p);
                    cv.drawLine(cx - 8.5f*u, cy, cx + 8.5f*u, cy, p);
                    RectF e = new RectF(cx - 4*u, cy - 8.5f*u, cx + 4*u, cy + 8.5f*u);
                    cv.drawOval(e, p);
                    break;
                case SHIELD:
                    path.moveTo(cx, cy - 9*u);
                    path.lineTo(cx + 7*u, cy - 6*u); path.lineTo(cx + 7*u, cy + 1*u);
                    path.quadTo(cx + 7*u, cy + 7*u, cx, cy + 9.5f*u);
                    path.quadTo(cx - 7*u, cy + 7*u, cx - 7*u, cy + 1*u);
                    path.lineTo(cx - 7*u, cy - 6*u); path.close();
                    cv.drawPath(path, p);
                    path.reset();
                    path.moveTo(cx - 3.2f*u, cy + 0.5f*u); path.lineTo(cx - 0.8f*u, cy + 3*u);
                    path.lineTo(cx + 3.6f*u, cy - 2.6f*u);
                    break;
                case GEAR:
                    cv.drawCircle(cx, cy, 3.4f*u, p);
                    for (int i = 0; i < 6; i++) {
                        double a = i * Math.PI / 3;
                        cv.drawLine(cx + (float) Math.cos(a) * 5.6f*u,
                                cy + (float) Math.sin(a) * 5.6f*u,
                                cx + (float) Math.cos(a) * 8.4f*u,
                                cy + (float) Math.sin(a) * 8.4f*u, p);
                    }
                    break;
                case BOLT:
                    path.moveTo(cx + 2*u, cy - 9*u); path.lineTo(cx - 4.5f*u, cy + 1.5f*u);
                    path.lineTo(cx - 0.5f*u, cy + 1.5f*u); path.lineTo(cx - 2*u, cy + 9*u);
                    path.lineTo(cx + 4.5f*u, cy - 1.5f*u); path.lineTo(cx + 0.5f*u, cy - 1.5f*u);
                    path.close();
                    break;
                case DOWN:
                    path.moveTo(cx, cy - 8*u); path.lineTo(cx, cy + 5*u);
                    path.moveTo(cx - 4.5f*u, cy + 0.5f*u); path.lineTo(cx, cy + 5.5f*u);
                    path.lineTo(cx + 4.5f*u, cy + 0.5f*u);
                    path.moveTo(cx - 7*u, cy + 8.5f*u); path.lineTo(cx + 7*u, cy + 8.5f*u);
                    break;
                case UP:
                    path.moveTo(cx, cy + 5*u); path.lineTo(cx, cy - 8*u);
                    path.moveTo(cx - 4.5f*u, cy - 3.5f*u); path.lineTo(cx, cy - 8.5f*u);
                    path.lineTo(cx + 4.5f*u, cy - 3.5f*u);
                    path.moveTo(cx - 7*u, cy + 8.5f*u); path.lineTo(cx + 7*u, cy + 8.5f*u);
                    break;
                case CLOCK:
                    cv.drawCircle(cx, cy, 8.5f*u, p);
                    path.moveTo(cx, cy - 4.5f*u); path.lineTo(cx, cy);
                    path.lineTo(cx + 3.5f*u, cy + 2*u);
                    break;
                case WIFI:
                    for (int i = 0; i < 3; i++) {
                        float r = (4 + i * 3.2f) * u;
                        RectF a = new RectF(cx - r, cy + 5*u - r, cx + r, cy + 5*u + r);
                        cv.drawArc(a, 215, 110, false, p);
                    }
                    p.setStyle(Paint.Style.FILL);
                    cv.drawCircle(cx, cy + 6*u, 1.6f*u, p);
                    break;
                case LOCK:
                    RectF body = new RectF(cx - 6*u, cy - 1*u, cx + 6*u, cy + 8.5f*u);
                    cv.drawRoundRect(body, 2*u, 2*u, p);
                    RectF shackle = new RectF(cx - 4*u, cy - 8.5f*u, cx + 4*u, cy + 2*u);
                    cv.drawArc(shackle, 180, 180, false, p);
                    p.setStyle(Paint.Style.FILL);
                    cv.drawCircle(cx, cy + 3.6f*u, 1.7f*u, p);
                    break;
                case CHECK:
                    path.moveTo(cx - 7*u, cy + 0.5f*u); path.lineTo(cx - 2*u, cy + 5.5f*u);
                    path.lineTo(cx + 7.5f*u, cy - 5*u);
                    break;
                case GAUGE:
                    RectF g = new RectF(cx - 8.5f*u, cy - 8.5f*u, cx + 8.5f*u, cy + 8.5f*u);
                    cv.drawArc(g, 150, 240, false, p);
                    path.moveTo(cx, cy); path.lineTo(cx + 4.5f*u, cy - 4.5f*u);
                    p.setStyle(Paint.Style.FILL);
                    cv.drawCircle(cx, cy, 1.8f*u, p);
                    p.setStyle(Paint.Style.STROKE);
                    break;
                case LIST:
                    for (int i = 0; i < 3; i++) {
                        float y = cy + (i - 1) * 5.5f * u;
                        p.setStyle(Paint.Style.FILL);
                        cv.drawCircle(cx - 6.5f*u, y, 1.5f*u, p);
                        p.setStyle(Paint.Style.STROKE);
                        cv.drawLine(cx - 2.5f*u, y, cx + 7.5f*u, y, p);
                    }
                    break;
                case PLUS:
                    path.moveTo(cx, cy - 7*u); path.lineTo(cx, cy + 7*u);
                    path.moveTo(cx - 7*u, cy); path.lineTo(cx + 7*u, cy);
                    break;
                case QR:
                    p.setStyle(Paint.Style.STROKE);
                    cv.drawRect(cx - 8*u, cy - 8*u, cx - 2*u, cy - 2*u, p);
                    cv.drawRect(cx + 2*u, cy - 8*u, cx + 8*u, cy - 2*u, p);
                    cv.drawRect(cx - 8*u, cy + 2*u, cx - 2*u, cy + 8*u, p);
                    p.setStyle(Paint.Style.FILL);
                    cv.drawRect(cx + 2*u, cy + 2*u, cx + 4.6f*u, cy + 4.6f*u, p);
                    cv.drawRect(cx + 5.4f*u, cy + 5.4f*u, cx + 8*u, cy + 8*u, p);
                    cv.drawCircle(cx - 5*u, cy - 5*u, 1.4f*u, p);
                    cv.drawCircle(cx + 5*u, cy - 5*u, 1.4f*u, p);
                    cv.drawCircle(cx - 5*u, cy + 5*u, 1.4f*u, p);
                    break;
                case CHART:
                    path.moveTo(cx - 8*u, cy + 8*u); path.lineTo(cx + 8.5f*u, cy + 8*u);
                    p.setStyle(Paint.Style.FILL);
                    float[] bars = {5, 9, 6.5f, 12};
                    for (int i = 0; i < 4; i++) {
                        float x = cx - 6.5f*u + i * 4.2f*u;
                        cv.drawRoundRect(new RectF(x, cy + 8*u - bars[i]*u, x + 2.6f*u,
                                cy + 8*u), u, u, p);
                    }
                    p.setStyle(Paint.Style.STROKE);
                    break;
                default:
                    cv.drawCircle(cx, cy, 6*u, p);
            }
            if (!path.isEmpty()) cv.drawPath(path, p);
        }
    }

    /** Animated premium toggle. */
    public static final class ToggleView extends View {
        public interface OnToggle { void onToggle(boolean on); }
        private boolean on;
        private float t;
        private String label = "";
        private OnToggle listener;
        private android.animation.ValueAnimator animator;
        public void setLabel(String l) {
            label = l == null ? "" : l;
            setContentDescription(label + (on ? " on" : " off"));
        }
        public ToggleView(Context c, boolean initial) {
            super(c); on = initial; t = on ? 1f : 0f; setClickable(true);
            setOnClickListener(v -> setOn(!on, true));
        }
        public boolean isOn() { return on; }
        public void setListener(OnToggle l) { listener = l; }
        public void setOn(boolean value, boolean notify) {
            if (on == value) { invalidate(); return; }
            on = value;
            if (!label.isEmpty())
                setContentDescription(label + (on ? " on" : " off"));
            if (animator != null) animator.cancel();
            if (!animOn(getContext())) { t = on ? 1f : 0f; invalidate();
                if (notify && listener != null) listener.onToggle(on); return; }
            final float from = t, to = on ? 1f : 0f;
            final android.animation.ValueAnimator a =
                    android.animation.ValueAnimator.ofFloat(from, to);
            animator = a;
            a.setDuration(dur(getContext(), Logic.MOTION_MICRO_MS));
            a.setInterpolator(effectsInterp(getContext()));
            a.addUpdateListener(an -> {
                if (animator != a) return;
                t = Math.max(0f, Math.min(1f, (Float) an.getAnimatedValue()));
                invalidate();
            });
            a.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(
                        android.animation.Animator an) {
                    if (animator == a) { animator = null; t = to; invalidate(); }
                }
                @Override public void onAnimationCancel(
                        android.animation.Animator an) {
                    if (animator == a) animator = null;
                }
            });
            a.start();
            if (notify && listener != null) listener.onToggle(on);
        }
        @Override protected void onDetachedFromWindow() {
            if (animator != null) { animator.cancel(); animator = null; }
            t = on ? 1f : 0f;
            super.onDetachedFromWindow();
        }
        @Override protected void onMeasure(int w, int h) {
            float d = getResources().getDisplayMetrics().density;
            // 48dp minimum touch target; visual track stays 32dp tall.
            setMeasuredDimension((int) (56 * d), (int) (48 * d));
        }
        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), fullH = getHeight();
            float d = getResources().getDisplayMetrics().density;
            float h = Math.min(fullH, 32 * d);
            float top = (fullH - h) / 2f;
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            int off = CARD2;
            int col = blend(off, ACCENT, t);
            p.setColor(col);
            cv.drawRoundRect(new RectF(0, top, w, top + h), h / 2f, h / 2f, p);
            float r = h / 2f - h * 0.12f;
            float cx = h / 2f + t * (w - h);
            p.setColor(0xFFFFFFFF);
            p.setShadowLayer(h * 0.12f, 0, h * 0.05f, 0x55000000);
            cv.drawCircle(cx, top + h / 2f, r, p);
        }
        private static int blend(int a, int b, float t) {
            return Color.rgb(
                    (int) (Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                    (int) (Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                    (int) (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
        }
    }

    /** Simple premium bar graph for data-usage history. */
    public static final class GraphView extends View {
        private long[] values = new long[0];
        private String[] labels = new String[0];
        private float grow = 1f;
        private boolean inverted = false;
        private ValueAnimator animator;
        /** Ping graph: lower is better, so lower values get TALLER bars. */
        public void setInverted(boolean v) { inverted = v; invalidate(); }
        public GraphView(Context c) { super(c); }
        public void setData(long[] v, String[] l) {
            boolean changed = !java.util.Arrays.equals(values, v);
            values = v; labels = l;
            if (animator != null) { animator.cancel(); animator = null; }
            if (changed && animOn(getContext())) {
                final int style = effectiveStyle(getContext());
                final ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
                animator = a;
                a.setDuration(dur(getContext(), Logic.MOTION_ENTER_MS));
                a.addUpdateListener(an -> {
                    if (animator != a) return;
                    grow = Logic.effectsCurve(style,
                            (Float) an.getAnimatedValue());
                    invalidate();
                });
                a.addListener(new android.animation.AnimatorListenerAdapter() {
                    @Override public void onAnimationEnd(
                            android.animation.Animator an) {
                        if (animator == a) { animator = null; grow = 1f; }
                    }
                    @Override public void onAnimationCancel(
                            android.animation.Animator an) {
                        if (animator == a) animator = null;
                    }
                });
                a.start();
            } else { grow = 1f; invalidate(); }
        }
        @Override protected void onDetachedFromWindow() {
            if (animator != null) { animator.cancel(); animator = null; }
            grow = 1f;
            super.onDetachedFromWindow();
        }
        @Override protected void onDraw(Canvas cv) {
            if (values.length == 0) return;
            float w = getWidth(), h = getHeight();
            float d = getResources().getDisplayMetrics().density;
            long max = 1, min = Long.MAX_VALUE;
            for (long v : values) { max = Math.max(max, v); min = Math.min(min, v); }
            if (min == Long.MAX_VALUE) min = 0;
            float slot = w / values.length;
            float barW = Math.min(slot * 0.52f, 34 * d);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
            tp.setColor(MUTED); tp.setTextSize(11 * d * fontScale); tp.setTextAlign(Paint.Align.CENTER);
            float base = h - 22 * d;
            for (int i = 0; i < values.length; i++) {
                float frac = inverted
                        ? (max <= min ? 1f
                            : 1f - (values[i] - min) / (float) (max - min) * 0.85f)
                        : values[i] / (float) max;
                float bh = Math.max(4 * d, (base - 14 * d) * frac) * grow;
                float x = slot * i + (slot - barW) / 2f;
                p.setShader(new LinearGradient(0, base - bh, 0, base,
                        ACCENT, ACCENT2, Shader.TileMode.CLAMP));
                cv.drawRoundRect(new RectF(x, base - bh, x + barW, base),
                        barW / 2f, barW / 2f, p);
                if (i < labels.length)
                    cv.drawText(labels[i], slot * i + slot / 2f, h - 6 * d, tp);
            }
        }
    }
}
