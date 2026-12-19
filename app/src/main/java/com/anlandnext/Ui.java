package com.anlandnext;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.ColorDrawable;
import android.content.res.ColorStateList;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Shared visual language: KDE Breeze-inspired dark chrome used by the taskbar,
 *  start menu and every floating window. */
final class Ui {
    static final int BG = 0xff1b2026;
    static final int PANEL = 0xff232a32;
    static final int PANEL_HI = 0xff2b3440;
    static final int BORDER = 0xff4a5a68;
    static final int TEXT = 0xffeff0f1;
    static final int MUTED = 0xff9aa4ae;
    static final int ACCENT = 0xff3daee9;
    static final int GREEN = 0xff2ecc71;
    static final int AMBER = 0xfff39c12;
    static final int RED = 0xffda4453;

    private Ui() { }

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics()));
    }

    static float dpf(Context c, float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics());
    }

    static GradientDrawable rounded(int color, float radiusDp, Context c) {
        return rounded(color, radiusDp, 0, 0, c);
    }

    static GradientDrawable rounded(int color, float radiusDp, int stroke,
                                    int strokeDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        d.setCornerRadius(dpf(c, radiusDp));
        if (strokeDp > 0) d.setStroke(dp(c, strokeDp), stroke);
        return d;
    }

    static GradientDrawable gradient(int top, int bottom, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{top, bottom});
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dpf(c, radiusDp));
        return d;
    }

    static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        t.setIncludeFontPadding(false);
        return t;
    }

    static TextView mono(Context c, String s, float sp, int color) {
        TextView t = text(c, s, sp, color, false);
        t.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
        return t;
    }

    static TextView action(Context c, String glyph, String description,
                           View.OnClickListener click) {
        TextView t = text(c, glyph, 18, TEXT, false);
        t.setGravity(Gravity.CENTER);
        t.setContentDescription(description);
        int pad = dp(c, 9);
        t.setPadding(pad, 0, pad, 0);
        t.setMinWidth(dp(c, 38));
        t.setMinHeight(dp(c, 36));
        t.setBackground(ripple(c, 0x22ffffff, dp(c, 6)));
        t.setOnClickListener(click);
        return t;
    }

    static RippleDrawable ripple(Context c, int color, float radiusPx) {
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.RECTANGLE);
        mask.setCornerRadius(radiusPx);
        mask.setColor(Color.WHITE);
        return new RippleDrawable(ColorStateList.valueOf(color),
                new ColorDrawable(Color.TRANSPARENT), mask);
    }

    static LinearLayout row(Context c) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    static LinearLayout column(Context c) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.VERTICAL);
        return r;
    }

    static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    static LinearLayout.LayoutParams weight(float w) {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, w);
    }

    static void setVisible(View v, boolean visible) {
        if (v != null) v.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    static int argb(int color, int alpha) {
        return (color & 0x00ffffff) | ((alpha & 0xff) << 24);
    }

    /** Physical display size; includes the area normally covered by the
     *  navigation/status bars, which are hidden by {@link SystemBars}. */
    static int[] screenSize(Context c) {
        android.view.WindowManager wm =
                (android.view.WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        if (wm != null && android.os.Build.VERSION.SDK_INT >= 30) {
            try {
                // Maximum metrics include the area normally occupied by the
                // status/navigation bars, which the immersive host hides.
                android.graphics.Rect b = wm.getMaximumWindowMetrics().getBounds();
                if (b.width() > 0 && b.height() > 0) return new int[]{b.width(), b.height()};
            } catch (Throwable ignored) {
                try {
                    android.graphics.Rect b = wm.getCurrentWindowMetrics().getBounds();
                    if (b.width() > 0 && b.height() > 0) return new int[]{b.width(), b.height()};
                } catch (Throwable ignored2) { }
            }
        }
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        if (wm != null && wm.getDefaultDisplay() != null) wm.getDefaultDisplay().getRealMetrics(dm);
        else c.getResources().getDisplayMetrics();
        if (dm.widthPixels <= 0) dm = c.getResources().getDisplayMetrics();
        return new int[]{dm.widthPixels, dm.heightPixels};
    }

    /**
     * Display bounds excluding the status/navigation bars even when the bars
     * are currently hidden.  The terminal's maximized state uses this so its
     * fullscreen surface never draws over the system bars.
     */
    static int[] usableBounds(Context c) {
        android.view.WindowManager wm =
                (android.view.WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        if (wm != null && android.os.Build.VERSION.SDK_INT >= 30) {
            try {
                android.view.WindowMetrics m = wm.getMaximumWindowMetrics();
                android.graphics.Rect b = m.getBounds();
                android.graphics.Insets i = m.getWindowInsets().getInsetsIgnoringVisibility(
                        android.view.WindowInsets.Type.systemBars()
                                | android.view.WindowInsets.Type.displayCutout());
                if (b.width() > 0 && b.height() > 0
                        && (i.top > 0 || i.bottom > 0)) {
                    return new int[]{b.left + i.left, b.top + i.top,
                            b.right - i.right, b.bottom - i.bottom};
                }
            } catch (Throwable ignored) { }
        }
        int[] full = screenSize(c);
        int status = 0;
        int nav = 0;
        android.content.res.Resources r = c.getResources();
        int sid = r.getIdentifier("status_bar_height", "dimen", "android");
        if (sid > 0) status = r.getDimensionPixelSize(sid);
        int nid = r.getIdentifier("navigation_bar_height", "dimen", "android");
        if (nid > 0) nav = r.getDimensionPixelSize(nid);
        return new int[]{0, status, full[0], Math.max(status + 1, full[1] - nav)};
    }
}
