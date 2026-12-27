package com.amity.app.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Tiny programmatic UI toolkit; the app deliberately has no AndroidX dependency. */
public final class Ui {
    private Ui() {}

    public static final int BG = 0xFF0B1020;
    public static final int BG_DEEP = 0xFF070B16;
    public static final int SURFACE = 0xFF121A2E;
    public static final int SURFACE_2 = 0xFF19243D;
    public static final int BORDER = 0xFF263454;
    public static final int TEXT = 0xFFEAF0FF;
    public static final int MUTED = 0xFF97A6C6;
    public static final int FAINT = 0xFF667594;
    public static final int ACCENT = 0xFF4F8CFF;
    public static final int ACCENT_DARK = 0xFF356FD6;
    public static final int TEAL = 0xFF36D1C4;
    public static final int OK = 0xFF4ADE80;
    public static final int WARN = 0xFFFFB454;
    public static final int ERR = 0xFFFF6B6B;
    public static final int ERR_BG = 0xFF3A1D28;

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

    /** Uppercase micro-label with letter spacing. */
    public static TextView eyebrow(Context c, CharSequence s, int color) {
        TextView t = text(c, s, 11, color, true);
        t.setLetterSpacing(0.14f);
        t.setAllCaps(true);
        return t;
    }

    public static Button button(Context c, String label, boolean primary) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setMinHeight(dp(c, 50));
        b.setMinimumHeight(dp(c, 50));
        b.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));
        b.setStateListAnimator(null);

        int normal = primary ? ACCENT : SURFACE_2;
        int pressed = primary ? ACCENT_DARK : 0xFF233251;
        int disabled = primary ? 0xFF25314B : SURFACE;
        GradientDrawable n = stroke(normal, primary ? ACCENT : BORDER, c, 15);
        GradientDrawable p = stroke(pressed, primary ? ACCENT_DARK : ACCENT, c, 15);
        GradientDrawable d = stroke(disabled, primary ? 0xFF2B3854 : 0xFF1C2740, c, 15);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{-android.R.attr.state_enabled}, d);
        bg.addState(new int[]{android.R.attr.state_pressed}, p);
        bg.addState(new int[]{}, n);
        b.setBackground(bg);

        int textNormal = primary ? 0xFF071226 : TEXT;
        int textDisabled = FAINT;
        b.setTextColor(new ColorStateList(
                new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}},
                new int[]{textDisabled, textNormal}));
        return b;
    }

    public static LinearLayout card(Context c) {
        LinearLayout v = new LinearLayout(c);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(c, 18), dp(c, 16), dp(c, 18), dp(c, 16));
        v.setBackground(stroke(SURFACE, BORDER, c, 20));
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
        TextView v = text(c, value, 14, valueColor, false);
        v.setGravity(Gravity.END);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.58f));
        row.addView(k);
        row.addView(v);
        return row;
    }

    public static TextView pill(Context c, String s, int fg, int bg, int border) {
        TextView t = text(c, s, 11, fg, true);
        t.setLetterSpacing(0.06f);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 10), dp(c, 5), dp(c, 10), dp(c, 5));
        t.setBackground(stroke(bg, border, c, 100));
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
