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
 * Design system v1.1 — tokens + custom-drawn premium components.
 * Direction: deep-navy layered glass, emerald/cyan accent, one hero moment
 * (the connect ring), everything else quiet. Light theme mirrors tokens.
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
            BG = 0xFF070B14; BG2 = 0xFF0D1730; CARD = 0xE6131E33; CARD2 = 0xFF182642;
            STROKE = 0xFF24365C; TEXT = 0xFFF4F7FC; MUTED = 0xFF93A7C9; FAINT = 0xFF5E7194;
            ACCENT = 0xFF2EE6A8; ACCENT2 = 0xFF38BDF8; DANGER = 0xFFFF5C6C;
            AMBER = 0xFFFFB84D; ON_ACCENT = 0xFF04241A; NAV_BG = 0xF20C1425;
        } else {
            BG = 0xFFEDF2FA; BG2 = 0xFFDCE9FA; CARD = 0xF2FFFFFF; CARD2 = 0xFFE7EFFB;
            STROKE = 0xFFD3E0F2; TEXT = 0xFF0E1B2E; MUTED = 0xFF54688A; FAINT = 0xFF8AA0BE;
            ACCENT = 0xFF0DBE8B; ACCENT2 = 0xFF0E93D8; DANGER = 0xFFE63E52;
            AMBER = 0xFFD98A12; ON_ACCENT = 0xFFFFFFFF; NAV_BG = 0xF2FFFFFF;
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
                new int[]{CARD, dark ? 0xD90E1830 : 0xE6F4F8FE});
        g.setCornerRadius(24 * d);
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

    /** Layered background: vertical gradient + two soft accent glows. */
    public static final class BgView extends View {
        public BgView(Context c) { super(c); }
        @Override protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight();
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setShader(new LinearGradient(0, 0, 0, h, BG2, BG, Shader.TileMode.CLAMP));
            cv.drawRect(0, 0, w, h, p);
            glow(cv, w * 0.85f, h * 0.02f, w * 0.75f, ACCENT, dark ? 46 : 30);
            glow(cv, w * 0.05f, h * 0.42f, w * 0.65f, ACCENT2, dark ? 34 : 22);
            glow(cv, w * 0.9f, h * 0.95f, w * 0.6f, 0xFF7C5CFF, dark ? 26 : 16);
        }
        private void glow(Canvas cv, float x, float y, float r, int color, int alpha) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            int c = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
            p.setShader(new RadialGradient(x, y, r, c, Color.TRANSPARENT, Shader.TileMode.CLAMP));
            cv.drawCircle(x, y, r, p);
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
            float ringR = Math.min(w, h) / 2f - dp(10);
            float discR = ringR - dp(26);
            int main = state == ON ? ACCENT : state == BLOCKED ? DANGER
                    : state == CONNECTING ? AMBER : ACCENT2;
            phase += 0.035f;

            // outer glow
            p.setStyle(Paint.Style.FILL);
            int ga = state == ON ? 70 : state == BLOCKED ? 55 : 34;
            p.setShader(new RadialGradient(cx, cy, ringR + dp(8),
                    Color.argb(ga, Color.red(main), Color.green(main), Color.blue(main)),
                    Color.TRANSPARENT, Shader.TileMode.CLAMP));
            cv.drawCircle(cx, cy, ringR + dp(8), p);
            p.setShader(null);

            // track ring
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(dp(7));
            p.setColor(Color.argb(dark ? 60 : 70, Color.red(STROKE),
                    Color.green(STROKE), Color.blue(STROKE)));
            cv.drawCircle(cx, cy, ringR, p);

            // state ring
            RectF arc = new RectF(cx - ringR, cy - ringR, cx + ringR, cy + ringR);
            p.setColor(main);
            if (state == ON) {
                float pulse = 0.75f + 0.25f * (float) Math.sin(phase * 2.2f);
                p.setAlpha((int) (255 * pulse));
                cv.drawArc(arc, -90, 360, false, p);
            } else if (state == CONNECTING) {
                cv.drawArc(arc, phase * 260f, 110, false, p);
            } else if (state == BLOCKED) {
                for (int i = 0; i < 4; i++)
                    cv.drawArc(arc, i * 90f + 8, 62, false, p);
            } else {
                p.setAlpha(150);
                cv.drawArc(arc, -90, 70, false, p);
            }
            p.setAlpha(255);

            // disc
            p.setStyle(Paint.Style.FILL);
            int top = state == ON ? 0xFF34F0B2 : state == BLOCKED ? 0xFF8A2434
                    : dark ? 0xFF1B2C4E : 0xFFFFFFFF;
            int bot = state == ON ? 0xFF0DBE8B : state == BLOCKED ? 0xFF5E1622
                    : dark ? 0xFF101D36 : 0xFFE4EEFC;
            p.setShader(new LinearGradient(cx, cy - discR, cx, cy + discR,
                    top, bot, Shader.TileMode.CLAMP));
            cv.drawCircle(cx, cy, discR, p);
            p.setShader(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, dp(1)));
            p.setColor(Color.argb(90, 255, 255, 255));
            cv.drawCircle(cx, cy, discR - dp(1), p);

            // power glyph
            int glyph = state == ON ? ON_ACCENT : state == BLOCKED ? 0xFFFFFFFF : main;
            p.setColor(glyph);
            p.setStrokeWidth(dp(7));
            p.setStrokeCap(Paint.Cap.ROUND);
            float gr = discR * 0.42f;
            RectF garc = new RectF(cx - gr, cy - gr + dp(4), cx + gr, cy + gr + dp(4));
            cv.drawArc(garc, -55, 290, false, p);
            cv.drawLine(cx, cy - gr - dp(8), cx, cy - dp(2), p);

            if (state == ON || state == CONNECTING) postInvalidateDelayed(33);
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
            int off = dark ? 0xFF26365A : 0xFFC9D8EE;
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
