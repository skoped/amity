package com.amity.app.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.OvershootInterpolator;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Programmatic Material 3 Expressive UI toolkit (no AndroidX, no Compose).
 *
 * <p>Material 3 Expressive is not available as platform widgets, so the pieces that matter are
 * built here from plain views and tokens: wallpaper-derived dynamic colour on Android 12+
 * (with a dark M3 baseline palette otherwise), tonal surfaces, a varied shape scale (large
 * rounded cards and pill buttons), emphasised display/headline type, and springy press and
 * entrance motion. {@link #init(Context)} must be called before an activity builds its views.
 */
public final class Ui {
    private Ui() {}

    // ---- Palette (set by init; the values below are the M3 dark baseline fallback) ----
    public static int BG = 0xFF141218;
    public static int BG_DEEP = 0xFF0F0D13;
    public static int SURFACE = 0xFF1D1B20;
    public static int SURFACE_2 = 0xFF2B2930;
    public static int BORDER = 0xFF49454F;
    public static int TEXT = 0xFFE6E0E9;
    public static int MUTED = 0xFFCAC4D0;
    public static int FAINT = 0xFF938F99;
    public static int ACCENT = 0xFFD0BCFF;
    public static int ACCENT_DARK = 0xFFB69DF8;
    public static int ON_ACCENT = 0xFF381E72;
    public static int ACCENT_CONTAINER = 0xFF4F378B;
    public static int ON_ACCENT_CONTAINER = 0xFFEADDFF;
    public static int ACCENT_SOFT = 0xFF332D41;
    public static int TEAL = 0xFF7FDBCA;
    public static int OK = 0xFF6DD58C;
    public static int OK_BG = 0xFF12301F;
    public static int WARN = 0xFFFFB4A2;
    public static int WARN_BG = 0xFF3A1D1A;
    public static int WARN_BORDER = 0xFF6B3A33;
    public static int ERR = 0xFFF2B8B5;
    public static int ERR_BG = 0xFF3B1A1E;
    public static int ERR_BORDER = 0xFF6B2F38;
    public static int HERO_START = 0xFF4F378B;
    public static int HERO_END = 0xFF2D2545;
    public static int ON_HERO = 0xFFF2ECFF;
    public static int ON_HERO_MUTED = 0xFFD6CCEB;
    public static int CODE_BG = 0xFF0F0D13;
    public static int CODE_BORDER = 0xFF322F37;
    public static int CODE_TEXT = 0xFFD6D0E0;

    /** Loads the Expressive palette: wallpaper dynamic colour on Android 12+, M3 baseline before. */
    public static void init(Context c) {
        if (c == null) return;
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                int a1_100 = sys(c, android.R.color.system_accent1_100);
                int a1_200 = sys(c, android.R.color.system_accent1_200);
                int a1_300 = sys(c, android.R.color.system_accent1_300);
                int a1_600 = sys(c, android.R.color.system_accent1_600);
                int a1_700 = sys(c, android.R.color.system_accent1_700);
                int a1_800 = sys(c, android.R.color.system_accent1_800);
                int a1_900 = sys(c, android.R.color.system_accent1_900);
                int a3_200 = sys(c, android.R.color.system_accent3_200);
                int a3_300 = sys(c, android.R.color.system_accent3_300);
                int a3_900 = sys(c, android.R.color.system_accent3_900);
                int n1_50 = sys(c, android.R.color.system_neutral1_50);
                int n1_100 = sys(c, android.R.color.system_neutral1_100);
                int n1_200 = sys(c, android.R.color.system_neutral1_200);
                int n1_700 = sys(c, android.R.color.system_neutral1_700);
                int n1_800 = sys(c, android.R.color.system_neutral1_800);
                int n1_900 = sys(c, android.R.color.system_neutral1_900);
                int n2_800 = sys(c, android.R.color.system_neutral2_800);
                int n2_900 = sys(c, android.R.color.system_neutral2_900);
                BG = mix(n1_900, a1_900, 0.06f);
                BG_DEEP = mix(n2_900, 0xFF000000, 0.25f);
                SURFACE = mix(n1_900, a1_100, 0.07f);
                SURFACE_2 = mix(n2_800, a1_200, 0.10f);
                BORDER = mix(n1_700, a1_200, 0.14f);
                TEXT = mix(n1_50, a1_100, 0.20f);
                MUTED = mix(n1_100, a1_100, 0.10f);
                FAINT = mix(n1_200, n1_900, 0.28f);
                ACCENT = a1_200;
                ACCENT_DARK = a1_300;
                ON_ACCENT = mix(a1_900, 0xFF000000, 0.15f);
                ACCENT_CONTAINER = a1_700;
                ON_ACCENT_CONTAINER = a1_100;
                ACCENT_SOFT = mix(SURFACE_2, a1_300, 0.22f);
                TEAL = mix(a3_200, 0xFF7FDBCA, 0.35f);
                OK = 0xFF7ADB9A;
                OK_BG = mix(SURFACE, 0xFF1E5B36, 0.45f);
                WARN = mix(a3_200, 0xFFFFB4A2, 0.45f);
                WARN_BG = mix(SURFACE, 0xFF6B2E26, 0.48f);
                WARN_BORDER = mix(WARN_BG, WARN, 0.35f);
                ERR = 0xFFFFB4AB;
                ERR_BG = mix(SURFACE, 0xFF7A2A32, 0.42f);
                ERR_BORDER = mix(ERR_BG, ERR, 0.35f);
                HERO_START = mix(a1_700, a1_800, 0.25f);
                HERO_END = mix(a1_900, BG, 0.35f);
                ON_HERO = a1_100;
                ON_HERO_MUTED = mix(a1_100, a1_700, 0.25f);
                CODE_BG = mix(n1_900, 0xFF000000, 0.30f);
                CODE_BORDER = mix(n1_800, n1_700, 0.4f);
                CODE_TEXT = mix(n1_100, a1_200, 0.20f);
            } catch (RuntimeException ignored) {
                // Dynamic colours are optional; keep the baseline palette.
            }
        }
    }

    private static int sys(Context c, int id) {
        return c.getColor(id);
    }

    /** Blends two ARGB colours; f = 0 returns a, f = 1 returns b. */
    public static int mix(int a, int b, float f) {
        float g = Math.max(0f, Math.min(1f, f));
        int aa = (a >>> 24) & 0xff, ar = (a >>> 16) & 0xff, ag = (a >>> 8) & 0xff, ab = a & 0xff;
        int ba = (b >>> 24) & 0xff, br = (b >>> 16) & 0xff, bg = (b >>> 8) & 0xff, bb = b & 0xff;
        int ra = Math.round(aa + (ba - aa) * g);
        int rr = Math.round(ar + (br - ar) * g);
        int rg = Math.round(ag + (bg - ag) * g);
        int rb = Math.round(ab + (bb - ab) * g);
        return (ra << 24) | (rr << 16) | (rg << 8) | rb;
    }

    public static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xff) << 24);
    }

    // ---- Shape --------------------------------------------------------------------------

    public static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics()));
    }

    public static GradientDrawable round(int color, Context c, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static GradientDrawable stroke(int fill, int strokeColor, Context c, float radiusDp) {
        GradientDrawable g = round(fill, c, radiusDp);
        g.setStroke(Math.max(1, dp(c, 1)), strokeColor);
        return g;
    }

    public static GradientDrawable gradient(int start, int end, Context c, float radiusDp) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{start, end});
        g.setShape(GradientDrawable.RECTANGLE);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    // ---- Type ---------------------------------------------------------------------------

    public static TextView text(Context c, CharSequence s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setLineSpacing(dp(c, 2), 1.12f);
        t.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        t.setIncludeFontPadding(false);
        return t;
    }

    /** Expressive display style: the largest type, tight tracking, heavy weight. */
    public static TextView display(Context c, CharSequence s, int color) {
        TextView t = text(c, s, 42, color, true);
        t.setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL));
        t.setLetterSpacing(-0.03f);
        t.setLineSpacing(dp(c, -2), 0.92f);
        return t;
    }

    /** Emphasised headline for card titles and screens. */
    public static TextView headline(Context c, CharSequence s, int color) {
        TextView t = text(c, s, 23, color, true);
        t.setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL));
        t.setLetterSpacing(-0.01f);
        return t;
    }

    public static TextView title(Context c, CharSequence s, int color) {
        return text(c, s, 19, color, true);
    }

    /** Monospace code/output block with a deep rounded container. */
    public static TextView code(Context c, CharSequence s) {
        TextView t = text(c, s, 11.5f, CODE_TEXT, false);
        t.setTypeface(Typeface.MONOSPACE);
        t.setLineSpacing(dp(c, 2), 1.1f);
        t.setTextIsSelectable(true);
        t.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));
        t.setBackground(stroke(CODE_BG, CODE_BORDER, c, 16));
        return t;
    }

    /** Uppercase micro-label with letter spacing. */
    public static TextView eyebrow(Context c, CharSequence s, int color) {
        TextView t = text(c, s, 11, color, true);
        t.setLetterSpacing(0.14f);
        t.setAllCaps(true);
        return t;
    }

    // ---- Motion -------------------------------------------------------------------------

    /** Adds the Expressive press response: quick squeeze, springy overshoot on release. */
    public static View pressable(View v) {
        final Context c = v.getContext();
        final float pressed = 0.955f;
        v.setOnTouchListener((view, ev) -> {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                view.animate().cancel();
                view.animate().scaleX(pressed).scaleY(pressed).setDuration(90).start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                view.animate().cancel();
                view.animate().scaleX(1f).scaleY(1f)
                        .setInterpolator(new OvershootInterpolator(2.4f))
                        .setDuration(340).start();
            }
            return false;
        });
        return v;
    }

    /** Staggered entrance for a column of cards: fade and rise with a light overshoot. */
    public static void animateIn(ViewGroup column) {
        int delay = 0;
        for (int i = 0; i < column.getChildCount(); i++) {
            View v = column.getChildAt(i);
            if (v.getVisibility() != View.VISIBLE) continue;
            v.setAlpha(0f);
            v.setTranslationY(dp(v.getContext(), 22));
            v.animate().alpha(1f).translationY(0f)
                    .setStartDelay(delay)
                    .setInterpolator(new OvershootInterpolator(0.8f))
                    .setDuration(460).start();
            delay += 55;
        }
    }

    // ---- Components ---------------------------------------------------------------------

    public static Button button(Context c, String label, boolean primary) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        b.setLetterSpacing(0.01f);
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setMinHeight(dp(c, 56));
        b.setMinimumHeight(dp(c, 56));
        b.setPadding(dp(c, 18), dp(c, 14), dp(c, 18), dp(c, 14));
        b.setStateListAnimator(null);

        int normal, pressed, disabled, textNormal, textDisabled;
        if (primary) {
            normal = ACCENT;
            pressed = ACCENT_DARK;
            disabled = mix(SURFACE_2, ACCENT, 0.12f);
            textNormal = ON_ACCENT;
            textDisabled = FAINT;
        } else {
            // Tonal secondary button: accent-tinted container with accent text.
            normal = ACCENT_SOFT;
            pressed = mix(ACCENT_SOFT, ACCENT, 0.22f);
            disabled = mix(SURFACE, SURFACE_2, 0.5f);
            textNormal = ACCENT;
            textDisabled = FAINT;
        }
        GradientDrawable n = round(normal, c, 100);
        GradientDrawable p = round(pressed, c, 100);
        GradientDrawable d = round(disabled, c, 100);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{-android.R.attr.state_enabled}, d);
        bg.addState(new int[]{android.R.attr.state_pressed}, p);
        bg.addState(new int[]{}, n);
        b.setBackground(bg);
        b.setTextColor(new ColorStateList(
                new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}},
                new int[]{textDisabled, textNormal}));
        pressable(b);
        return b;
    }

    /** Standard surface card: 28 dp corners, tonal fill, hairline outline. */
    public static LinearLayout card(Context c) {
        return card(c, SURFACE);
    }

    public static LinearLayout card(Context c, int fill) {
        LinearLayout v = new LinearLayout(c);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(c, 22), dp(c, 20), dp(c, 22), dp(c, 20));
        v.setBackground(stroke(fill, BORDER, c, 28));
        v.setElevation(dp(c, 1));
        return v;
    }

    /** Hero container: large 36 dp corners, primary-container gradient. */
    public static LinearLayout hero(Context c) {
        LinearLayout v = new LinearLayout(c);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(c, 24), dp(c, 22), dp(c, 24), dp(c, 22));
        v.setBackground(gradient(HERO_START, HERO_END, c, 36));
        v.setElevation(dp(c, 2));
        return v;
    }

    /** Soft inset block for notes and status inside a card. */
    public static LinearLayout inset(Context c, int fill) {
        LinearLayout v = new LinearLayout(c);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(c, 16), dp(c, 14), dp(c, 16), dp(c, 14));
        v.setBackground(round(fill, c, 22));
        return v;
    }

    public static LinearLayout horizontal(Context c) {
        LinearLayout v = new LinearLayout(c);
        v.setOrientation(LinearLayout.HORIZONTAL);
        v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }

    public static View space(Context c, float dp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(c, dp)));
        return v;
    }

    /** A label/value line inside a card. */
    public static LinearLayout kv(Context c, String label, String value, int valueColor) {
        LinearLayout row = horizontal(c);
        row.setPadding(0, dp(c, 6), 0, dp(c, 6));
        TextView k = text(c, label, 14, MUTED, false);
        k.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.42f));
        TextView v = text(c, value, 14, valueColor, true);
        v.setGravity(Gravity.END);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.58f));
        row.addView(k);
        row.addView(v);
        return row;
    }

    public static TextView pill(Context c, String s, int fg, int bg, int border) {
        TextView t = text(c, s, 11, fg, true);
        t.setLetterSpacing(0.08f);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 13), dp(c, 7), dp(c, 13), dp(c, 7));
        t.setBackground(border == 0 ? round(bg, c, 100) : stroke(bg, border, c, 100));
        return t;
    }

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static LinearLayout.LayoutParams lpMatch() {
        return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    public static LinearLayout.LayoutParams lpMatchTop(float topDp, Context c) {
        LinearLayout.LayoutParams lp = lpMatch();
        lp.topMargin = dp(c, topDp);
        return lp;
    }
}