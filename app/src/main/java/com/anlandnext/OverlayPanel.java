package com.anlandnext;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.TextView;

/** Full-screen dim + card used for the start menu, container picker and
 *  long-press menus.  It is a WindowManager overlay (not a Dialog) because
 *  the caller is a Service. */
class OverlayPanel {
    final Context context;
    final FrameLayout root;
    final LinearLayout card;
    final LinearLayout body;
    private final WindowManager windowManager;
    private final WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
    private final TextView titleView;
    private final TextView subtitleView;
    private final LinearLayout header;
    private final TextView closeAction;
    private Runnable closeRunnable;
    /** Decides whether an outside touch should still dismiss this panel. */
    interface OutsideTouchFilter { boolean shouldDismiss(android.view.MotionEvent e); }
    private OutsideTouchFilter outsideTouchFilter;
    private boolean shown;
    private final boolean taskbarStyle;
    private final boolean fillScreen;
    private final int bottomInsetPx;
    private final int screenHeight;

    OverlayPanel(Context c, int gravity, int widthDp, int bottomMarginDp, int sideMarginDp) {
        this(c, gravity, widthDp, bottomMarginDp, sideMarginDp, 0, false);
    }

    /** {@code flyout}: transparent, anchored above the taskbar button at
     *  {@code anchorX}; otherwise the existing dimmed full-screen panel. */
    OverlayPanel(Context c, int gravity, int widthDp, int bottomMarginDp,
                 int sideMarginDp, int anchorX, boolean flyout) {
        this(c, gravity, widthDp, bottomMarginDp, sideMarginDp, anchorX, flyout, false);
    }

    /** {@code taskbarStyle}: flat, square Taskbar-like menu (no dim, no
     *  header/shadow), flush with the taskbar. */
    OverlayPanel(Context c, int gravity, int widthDp, int bottomMarginDp,
                 int sideMarginDp, int anchorX, boolean flyout, boolean taskbarStyle) {
        this(c, gravity, widthDp, bottomMarginDp, sideMarginDp, anchorX, flyout,
                taskbarStyle, false);
    }

    /** {@code fillScreen} makes the start menu occupy exactly the display
     *  area from the screen top down to the taskbar top. */
    OverlayPanel(Context c, int gravity, int widthDp, int bottomMarginDp,
                 int sideMarginDp, int anchorX, boolean flyout, boolean taskbarStyle,
                 boolean fillScreen) {
        context = c;
        this.taskbarStyle = taskbarStyle;
        this.fillScreen = fillScreen;
        this.bottomInsetPx = Ui.dp(c, bottomMarginDp);
        this.screenHeight = Ui.screenSize(c)[1];
        windowManager = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        root = new FrameLayout(c);
        root.setBackgroundColor(flyout ? 0x00000000 : 0x99000000);
        root.setOnClickListener(v -> dismiss());

        card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.rounded(0xff232a32, 14, Ui.BORDER, 1, c));
        card.setElevation(Ui.dpf(c, 16));
        card.setClickable(true);
        card.setOnClickListener(v -> { });
        int pad = Ui.dp(c, 16);
        card.setPadding(pad, pad, pad, pad);

        header = new LinearLayout(c);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titles = new LinearLayout(c);
        titles.setOrientation(LinearLayout.VERTICAL);
        titleView = Ui.text(c, "", 20, Ui.TEXT, true);
        subtitleView = Ui.text(c, "", 11, Ui.MUTED, false);
        subtitleView.setPadding(0, Ui.dp(c, 3), 0, 0);
        titles.addView(titleView);
        titles.addView(subtitleView);
        header.addView(titles, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        closeAction = Ui.action(c, "✕", "关闭", v -> {
            if (closeRunnable != null) closeRunnable.run();
            else dismiss();
        });
        header.addView(closeAction);

        View rule = new View(c);
        rule.setBackgroundColor(0xff34404b);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(c, 0.7f)));
        rlp.topMargin = Ui.dp(c, 12);
        rlp.bottomMargin = Ui.dp(c, 8);

        body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);

        LinearLayout content = new LinearLayout(c);
        content.setOrientation(LinearLayout.VERTICAL);
        content.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        content.addView(rule, rlp);
        content.addView(body, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        int[] screen = Ui.screenSize(c);
        int maxWidth = Math.max(Ui.dp(c, 220), screen[0] - 2 * Ui.dp(c, sideMarginDp));
        int wantedWidth = widthDp <= 0 ? maxWidth : Ui.dp(c, widthDp);
        int cardWidth = Math.min(wantedWidth, maxWidth);
        int side = Ui.dp(c, sideMarginDp);
        int left = 0;
        FrameLayout.LayoutParams clp;
        if (flyout) {
            left = anchorX - cardWidth / 2;
            left = Math.max(side, Math.min(left, screen[0] - side - cardWidth));
            clp = new FrameLayout.LayoutParams(cardWidth,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.LEFT);
            clp.setMargins(left, Ui.dp(c, 24), 0, Ui.dp(c, bottomMarginDp));
            card.setElevation(Ui.dpf(c, 14));
        } else {
            clp = new FrameLayout.LayoutParams(cardWidth,
                    FrameLayout.LayoutParams.WRAP_CONTENT, gravity);
            clp.setMargins(side, Ui.dp(c, 24), side, Ui.dp(c, bottomMarginDp));
        }

        if (taskbarStyle) {
            card.setBackground(Ui.rounded(0xff1a2027, 0, 0x663daee9, 1, c));
            card.setElevation(0);
            card.setPadding(Ui.dp(c, 8), 0, Ui.dp(c, 8), 0);
            View accent = new View(c);
            accent.setBackgroundColor(0xff3daee9);
            card.addView(accent, 0, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(c, 2))));
            content.setPadding(0, Ui.dp(c, 8), 0, 0);
            // Every taskbar menu (start, users, apps, settings) occupies a
            // fixed area from the screen middle down to the taskbar top.
            // Only the content inside the card scrolls, so later UI additions
            // can never grow past those bounds.
            ScrollView inner = new ScrollView(c);
            inner.setFillViewport(false);
            inner.setVerticalScrollBarEnabled(true);
            inner.addView(content, new ScrollView.LayoutParams(
                    ScrollView.LayoutParams.MATCH_PARENT,
                    ScrollView.LayoutParams.WRAP_CONTENT));
            card.addView(inner, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
            root.addView(card, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
        } else {
            card.addView(content, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            ScrollView scroll = new ScrollView(c);
            scroll.setFillViewport(true);
            scroll.setClipToPadding(false);
            scroll.setVerticalScrollBarEnabled(true);
            FrameLayout frame = new FrameLayout(c);
            frame.setMinimumHeight(screen[1]);
            frame.addView(card, clp);
            scroll.addView(frame, new ScrollView.LayoutParams(
                    ScrollView.LayoutParams.MATCH_PARENT,
                    ScrollView.LayoutParams.WRAP_CONTENT));
            scroll.setOnClickListener(v -> dismiss());
            root.addView(scroll, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
        }

        lp.type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        lp.format = PixelFormat.TRANSLUCENT;
        lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        if (taskbarStyle) {
            lp.width = cardWidth;
            int half = screen[1] / 2;
            int h = Math.max(1, screen[1] - bottomInsetPx - half);
            lp.height = h;
            lp.x = left;
            lp.y = Math.max(0, screen[1] - bottomInsetPx - h);
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            lp.flags |= WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
            root.setBackgroundColor(0x00000000);
            root.setOnTouchListener((v, e) -> {
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_OUTSIDE) {
                    if (outsideTouchFilter != null && !outsideTouchFilter.shouldDismiss(e))
                        return true;
                    dismiss();
                    return true;
                }
                return false;
            });
        } else {
            lp.width = screen[0];
            lp.height = screen[1];
            lp.x = 0;
            lp.y = 0;
            lp.gravity = Gravity.TOP | Gravity.LEFT;
        }
        lp.setTitle("Anland overlay panel");
    }

    void setHeader(String title, String subtitle) {
        titleView.setText(title);
        subtitleView.setText(subtitle == null ? "" : subtitle);
        Ui.setVisible(subtitleView, subtitle != null && !subtitle.isEmpty());
    }

    /** Make this overlay able to receive the IME and text selection keys. */
    void setInputFocusable() {
        lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED;
        if (shown) {
            try { windowManager.updateViewLayout(root, lp); } catch (Exception ignored) { }
        }
    }

    /** Override the default outside-touch dismissal for taskbar menus. */
    void setOutsideTouchFilter(OutsideTouchFilter filter) {
        outsideTouchFilter = filter;
    }

    void setHeaderCloseVisible(boolean visible) {
        closeAction.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    void setHeaderCloseAction(Runnable action) {
        closeRunnable = action;
    }

    void addHeaderAction(int iconRes, String desc, View.OnClickListener click) {
        ImageView b = new ImageView(context);
        b.setImageResource(iconRes);
        b.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        b.setContentDescription(desc);
        int pad = Ui.dp(context, 8);
        b.setPadding(pad, 0, pad, 0);
        b.setMinimumWidth(Ui.dp(context, 38));
        b.setMinimumHeight(Ui.dp(context, 36));
        b.setBackground(Ui.ripple(context, 0x22ffffff, Ui.dp(context, 6)));
        b.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = Ui.dp(context, 2);
        header.addView(b, Math.max(0, header.getChildCount() - 1), lp);
    }

    void addHeaderAction(String glyph, String desc, View.OnClickListener click) {
        TextView b = Ui.action(context, glyph, desc, click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = Ui.dp(context, 2);
        header.addView(b, Math.max(0, header.getChildCount() - 1), lp);
    }

    void clearBody() {
        body.removeAllViews();
    }

    void addRow(View v) {
        body.addView(v, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    ScrollView addScrollBody() {
        ScrollView sc = new ScrollView(context);
        sc.setFillViewport(false);
        sc.addView(body, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        card.addView(sc, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return sc;
    }

    void setCardMaxHeight(int px) {
        card.setLayoutParams(card.getLayoutParams());
        card.setMinimumHeight(0);
        card.setMinimumWidth(0);
        // FrameLayout.LayoutParams has no maxHeight; subclasses use a scroll
        // body instead, this is a layout hint for the card's content.
        card.setClipToOutline(true);
    }

    private void placeTaskbarMenu() {
        if (!shown || !taskbarStyle) return;
        int h = root.getHeight();
        if (h <= 0) {
            root.postDelayed(this::placeTaskbarMenu, 16);
            return;
        }
        int y = Math.max(0, screenHeight - bottomInsetPx - h);
        if (y != lp.y) {
            lp.y = y;
            try { windowManager.updateViewLayout(root, lp); } catch (Exception ignored) { }
        }
        root.setAlpha(1f);
    }

    void show() {
        if (shown) return;
        try {
            windowManager.addView(root, lp);
            shown = true;
        } catch (Exception ignored) { }
    }

    void dismiss() {
        if (!shown) return;
        shown = false;
        try { windowManager.removeViewImmediate(root); } catch (Exception ignored) { }
    }

    boolean isShown() { return shown; }

    /** Keep a panel above a newly raised window/taskbar. */
    void bringToFrontOnScreen() {
        if (!shown) return;
        try {
            windowManager.removeViewImmediate(root);
            windowManager.addView(root, lp);
        } catch (Exception ignored) { }
    }

    /** Standard menu row: glyph, title, subtitle, click. */
    View menuRow(String glyph, String title, String subtitle, View.OnClickListener click) {
        LinearLayout row = Ui.row(context);
        row.setPadding(Ui.dp(context, 10), Ui.dp(context, 12),
                Ui.dp(context, 10), Ui.dp(context, 12));
        row.setBackground(Ui.ripple(context, 0x22ffffff, Ui.dp(context, 8)));
        TextView g = Ui.text(context, glyph, 20, Ui.ACCENT, false);
        g.setGravity(Gravity.CENTER);
        g.setMinWidth(Ui.dp(context, 36));
        row.addView(g);
        LinearLayout texts = Ui.column(context);
        texts.setPadding(Ui.dp(context, 8), 0, 0, 0);
        texts.addView(Ui.text(context, title, 15, Ui.TEXT, true));
        if (subtitle != null && !subtitle.isEmpty())
            texts.addView(Ui.text(context, subtitle, 11, Ui.MUTED, false));
        row.addView(texts, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.setOnClickListener(click);
        return row;
    }

    private static final class MaxHeightScrollView extends ScrollView {
        private final int maxHeight;

        MaxHeightScrollView(Context c, int maxHeight) {
            super(c);
            this.maxHeight = maxHeight;
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int mode = MeasureSpec.getMode(heightSpec);
            int size = MeasureSpec.getSize(heightSpec);
            if (mode == MeasureSpec.UNSPECIFIED || size > maxHeight) {
                heightSpec = MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST);
            }
            super.onMeasure(widthSpec, heightSpec);
        }
    }
}
