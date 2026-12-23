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

/**
 * Design system v1.2 — obsidian ink, one violet->cyan signature gradient,
 * S-shield identity, dotted world map, hairlines, restraint everywhere.
 */
public final class Ui {
    public static boolean dark = true;
    public static int BG, BG2, CARD, CARD2, STROKE, TEXT, MUTED, FAINT,
            ACCENT, ACCENT2, DANGER, AMBER, ON_ACCENT, NAV_BG;

    public static void init(Context ctx) {
        int theme = ctx.getSharedPreferences("shahriar_vpn", Context.MODE_PRIVATE)
                .getInt("theme", 0); // 0 system, 1 dark, 2 light
        boolean sysDark = (ctx.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        dark = theme == 1 || (theme == 0 && sysDark) || theme == 0 && !sysDark && false;
        if (theme == 0) dark = true; // premium dark is the brand default
        if (dark) {
            BG = 0xFF06070D; BG2 = 0xFF0B0D1A; CARD = 0xCC12141F; CARD2 = 0xFF171A29;
            STROKE = 0xFF262B3D; TEXT = 0xFFF2F3F8; MUTED = 0xFF9BA3B8; FAINT = 0xFF626B82;
            ACCENT = 0xFF8B7CFF; ACCENT2 = 0xFF38E1D4; DANGER = 0xFFFF6473;
            AMBER = 0xFFE8B45A; ON_ACCENT = 0xFFFFFFFF; NAV_BG = 0xFA090B14;
        } else {
            BG = 0xFFF4F5F9; BG2 = 0xFFECEEF6; CARD = 0xF7FFFFFF; CARD2 = 0xFFEFF1F8;
            STROKE = 0xFFDFE3EE; TEXT = 0xFF11131D; MUTED = 0xFF5A6378; FAINT = 0xFF929BB0;
            ACCENT = 0xFF6D5DF6; ACCENT2 = 0xFF0FB5A8; DANGER = 0xFFE0445A;
            AMBER = 0xFFC98A1E; ON_ACCENT = 0xFFFFFFFF; NAV_BG = 0xFAFFFFFF;
        }
    }

    public static Typeface medium() { return Typeface.create("sans-serif-medium", Typeface.NORMAL); }
    public static Typeface regular() { return Typeface.create("sans-serif", Typeface.NORMAL); }
    public static Typeface light() { return Typeface.create("sans-serif-light", Typeface.NORMAL); }

    public static GradientDrawable rounded(Context c, int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusDp * c.getResources().getDisplayMetrics().density);
        return g;
    }

    public static GradientDrawable glassCard(Context c) {
        float d = c.getResources().getDisplayMetrics().density;
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{CARD, dark ? 0xB80D0F1A : 0xE8F7F8FC});
        g.setCornerRadius(20 * d);
        g.setStroke(Math.max(1, (int) d), STROKE);
        return g;
    }

    public static GradientDrawable gradientPill(Context c, int c1, int c2, int radiusDp) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT, new int[]{c1, c2});
        g.setCornerRadius(radiusDp * c.getResources().getDisplayMetrics().density);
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

    /** Obsidian background: faint violet aura + dotted world map up top. */
    public static final class BgView extends View {
        private float phase = 0f;
        public BgView(Context c) { super(c); }
        // continent blobs in normalised map space (x,y,rx,ry)
        private static final float[][] LAND = {
            {0.16f,0.30f,0.13f,0.16f},{0.24f,0.62f,0.07f,0.17f},
            {0.47f,0.26f,0.07f,0.11f},{0.52f,0.55f,0.09f,0.19f},
            {0.68f,0.30f,0.17f,0.17f},{0.78f,0.55f,0.06f,0.10f},
            {0.86f,0.74f,0.07f,0.09f}};
        @Override protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight();
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setShader(new LinearGradient(0, 0, w * 0.4f, h, BG2, BG, Shader.TileMode.CLAMP));
            cv.drawRect(0, 0, w, h, p);
            phase += 0.012f;
            float ax = (float) Math.sin(phase) * w * 0.10f;
            float ay = (float) Math.cos(phase * 0.8f) * h * 0.03f;
            glow(cv, w * 0.30f + ax, h * 0.16f + ay, w * 0.80f, ACCENT, dark ? 40 : 22);
            glow(cv, w * 0.85f - ax, h * 0.34f - ay, w * 0.62f, ACCENT2, dark ? 26 : 16);
            glow(cv, w * 0.55f + ax * 0.6f, h * 0.92f, w * 0.70f, ACCENT, dark ? 18 : 10);
            // aurora ribbons: two soft diagonal bands
            Paint band = new Paint(Paint.ANTI_ALIAS_FLAG);
            band.setStyle(Paint.Style.STROKE);
            band.setStrokeCap(Paint.Cap.ROUND);
            for (int i = 0; i < 2; i++) {
                Path bp = new Path();
                float y0 = h * (0.10f + i * 0.07f) + ay * (i == 0 ? 1 : -1);
                bp.moveTo(-w * 0.1f, y0 + h * 0.05f);
                bp.cubicTo(w * 0.3f, y0 - h * 0.06f, w * 0.65f, y0 + h * 0.07f,
                        w * 1.1f, y0 - h * 0.03f);
                band.setStrokeWidth(h * 0.045f);
                int bc = i == 0 ? ACCENT : ACCENT2;
                band.setColor(Color.argb(dark ? 13 : 9, Color.red(bc),
                        Color.green(bc), Color.blue(bc)));
                cv.drawPath(bp, band);
            }
            // Aurora animates only while actually on screen (battery).
            if (isShown() && getWindowVisibility() == View.VISIBLE)
                postInvalidateDelayed(80);
            // dotted world map, upper third, very quiet
            float mapW = w * 1.04f, mapH = mapW * 0.46f, ox = -w * 0.02f, oy = h * 0.11f;
            float step = mapW / 46f;
            p.setShader(null); p.setStyle(Paint.Style.FILL);
            for (float y = 0; y < mapH; y += step) {
                for (float x = 0; x < mapW; x += step) {
                    float nx = x / mapW, ny = y / mapH;
                    for (float[] b : LAND) {
                        float dx = (nx - b[0]) / b[2], dy = (ny - b[1]) / b[3];
                        if (dx * dx + dy * dy < 1f) {
                            float fade = 1f - ny * 0.55f;
                            p.setColor(Color.argb((int) ((dark ? 34 : 28) * fade),
                                    Color.red(MUTED), Color.green(MUTED), Color.blue(MUTED)));
                            cv.drawCircle(ox + x, oy + y, step * 0.14f, p);
                            break;
                        }
                    }
                }
            }
        }
        private void glow(Canvas cv, float x, float y, float r, int color, int alpha) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            int c = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
            p.setShader(new RadialGradient(x, y, r, c, Color.TRANSPARENT, Shader.TileMode.CLAMP));
            cv.drawCircle(x, y, r, p);
        }
    }

    /** S-shield identity mark: hairline shield, gradient S ribbon (tunnel arc). */
    public static void drawLogo(Canvas cv, float cx, float cy, float size, boolean onDark) {
        float u = size / 100f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        // shield outline
        Path sh = new Path();
        sh.moveTo(cx, cy - 44*u);
        sh.cubicTo(cx + 14*u, cy - 36*u, cx + 26*u, cy - 34*u, cx + 36*u, cy - 33*u);
        sh.lineTo(cx + 36*u, cy + 2*u);
        sh.cubicTo(cx + 36*u, cy + 26*u, cx + 20*u, cy + 38*u, cx, cy + 46*u);
        sh.cubicTo(cx - 20*u, cy + 38*u, cx - 36*u, cy + 26*u, cx - 36*u, cy + 2*u);
        sh.lineTo(cx - 36*u, cy - 33*u);
        sh.cubicTo(cx - 26*u, cy - 34*u, cx - 14*u, cy - 36*u, cx, cy - 44*u);
        sh.close();
        p.setStyle(Paint.Style.FILL);
        p.setShader(new LinearGradient(cx, cy - 46*u, cx, cy + 46*u,
                onDark ? 0xFF191D2E : 0xFFFFFFFF, onDark ? 0xFF0C0E18 : 0xFFECEEF6,
                Shader.TileMode.CLAMP));
        cv.drawPath(sh, p);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.4f * u);
        p.setColor(onDark ? 0xFF3A4160 : 0xFFC9CFE2);
        cv.drawPath(sh, p);
        // S ribbon
        Path sPath = new Path();
        sPath.moveTo(cx + 15*u, cy - 20*u);
        sPath.cubicTo(cx + 8*u, cy - 28*u, cx - 14*u, cy - 27*u, cx - 14*u, cy - 14*u);
        sPath.cubicTo(cx - 14*u, cy - 2*u, cx + 15*u, cy - 1*u, cx + 15*u, cy + 11*u);
        sPath.cubicTo(cx + 15*u, cy + 24*u, cx - 8*u, cy + 27*u, cx - 16*u, cy + 18*u);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(9f * u);
        p.setShader(new LinearGradient(cx - 18*u, cy - 28*u, cx + 18*u, cy + 28*u,
                ACCENT, ACCENT2, Shader.TileMode.CLAMP));
        cv.drawPath(sPath, p);
        p.setShader(null);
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
        public static final int OFF = 0, CONNECTING = 1, ON = 2, BLOCKED = 3;
        private int state = OFF;
        private float phase = 0f;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        public HeroView(Context c) { super(c); setClickable(true); }
        public void setState(int s) { state = s; invalidate(); }
        public int getState() { return state; }

        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            float cx = w / 2f, cy = h / 2f;
            float ringR = Math.min(w, h) / 2f - dp(14);
            float discR = ringR - dp(17);
            int main = state == ON ? ACCENT2 : state == BLOCKED ? DANGER
                    : state == CONNECTING ? ACCENT : FAINT;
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
            p.setStrokeWidth(dp(2));
            for (int i = 0; i < 48; i++) {
                double a = i * Math.PI / 24;
                float r1 = ringR + dp(6), r2 = ringR + dp(i % 12 == 0 ? 11 : 8);
                p.setColor(Color.argb(i % 12 == 0 ? 110 : 46, Color.red(MUTED),
                        Color.green(MUTED), Color.blue(MUTED)));
                cv.drawLine(cx + (float) Math.cos(a) * r1, cy + (float) Math.sin(a) * r1,
                        cx + (float) Math.cos(a) * r2, cy + (float) Math.sin(a) * r2, p);
            }
            // state arc, thin and precise
            RectF arc = new RectF(cx - ringR, cy - ringR, cx + ringR, cy + ringR);
            p.setStrokeWidth(dp(3));
            if (state == ON) {
                p.setShader(new android.graphics.SweepGradient(cx, cy,
                        new int[]{ACCENT, ACCENT2, ACCENT}, null));
                float pulse = 0.82f + 0.18f * (float) Math.sin(phase * 2f);
                p.setAlpha((int) (255 * pulse));
                cv.drawArc(arc, -90, 360, false, p);
                p.setShader(null); p.setAlpha(255);
            } else if (state == CONNECTING) {
                p.setColor(ACCENT);
                cv.drawArc(arc, phase * 240f, 96, false, p);
                p.setColor(ACCENT2);
                cv.drawArc(arc, phase * 240f + 180, 40, false, p);
            } else if (state == BLOCKED) {
                p.setColor(DANGER);
                for (int i = 0; i < 4; i++) cv.drawArc(arc, i * 90f + 10, 58, false, p);
            }
            // glass disc + S-shield mark (no power glyph)
            p.setStyle(Paint.Style.FILL);
            p.setShader(new LinearGradient(cx, cy - discR, cx, cy + discR,
                    dark ? 0xFF151827 : 0xFFFFFFFF, dark ? 0xFF0B0D17 : 0xFFEFF1F8,
                    Shader.TileMode.CLAMP));
            cv.drawCircle(cx, cy, discR, p);
            p.setShader(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, dp(1)));
            p.setColor(Color.argb(dark ? 70 : 90, 255, 255, 255));
            if (!dark) p.setColor(STROKE);
            cv.drawCircle(cx, cy, discR - dp(1), p);
            drawLogo(cv, cx, cy, discR * 1.18f, dark);
            if ((state == ON || state == CONNECTING) && isShown()
                    && getWindowVisibility() == View.VISIBLE)
                postInvalidateDelayed(50);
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
            p.setStrokeWidth(1.9f * u);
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
        private OnToggle listener;
        public ToggleView(Context c, boolean initial) {
            super(c); on = initial; t = on ? 1f : 0f; setClickable(true);
            setOnClickListener(v -> setOn(!on, true));
        }
        public boolean isOn() { return on; }
        public void setListener(OnToggle l) { listener = l; }
        public void setOn(boolean value, boolean notify) {
            if (on == value) { invalidate(); return; }
            on = value;
            animate().cancel();
            final float from = t, to = on ? 1f : 0f;
            android.animation.ValueAnimator a =
                    android.animation.ValueAnimator.ofFloat(from, to);
            a.setDuration(220);
            a.addUpdateListener(an -> { t = (Float) an.getAnimatedValue(); invalidate(); });
            a.start();
            if (notify && listener != null) listener.onToggle(on);
        }
        @Override protected void onMeasure(int w, int h) {
            float d = getResources().getDisplayMetrics().density;
            setMeasuredDimension((int) (56 * d), (int) (32 * d));
        }
        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            int off = dark ? 0xFF2A2F45 : 0xFFD5DAEA;
            int col = blend(off, ACCENT, t);
            p.setColor(col);
            cv.drawRoundRect(new RectF(0, 0, w, h), h / 2f, h / 2f, p);
            float r = h / 2f - h * 0.12f;
            float cx = h / 2f + t * (w - h);
            p.setColor(0xFFFFFFFF);
            p.setShadowLayer(h * 0.12f, 0, h * 0.05f, 0x55000000);
            cv.drawCircle(cx, h / 2f, r, p);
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
        public GraphView(Context c) { super(c); }
        public void setData(long[] v, String[] l) { values = v; labels = l; invalidate(); }
        @Override protected void onDraw(Canvas cv) {
            if (values.length == 0) return;
            float w = getWidth(), h = getHeight();
            float d = getResources().getDisplayMetrics().density;
            long max = 1;
            for (long v : values) max = Math.max(max, v);
            float slot = w / values.length;
            float barW = Math.min(slot * 0.52f, 34 * d);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
            tp.setColor(MUTED); tp.setTextSize(11 * d); tp.setTextAlign(Paint.Align.CENTER);
            float base = h - 22 * d;
            for (int i = 0; i < values.length; i++) {
                float bh = Math.max(4 * d, (base - 14 * d) * values[i] / (float) max);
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
