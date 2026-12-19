package com.anlandnext;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * KWin/Konsole floating window chrome reused from Termux:Float v25_2
 * ({@code konsole-float-v25_2.patch}): 38dp gradient titlebar, accent line,
 * rounded bordered window, edge resize, drag, double-tap maximize and the
 * window decoration / minimize / maximize / close buttons.
 *
 * <p>The v25_2 layout is kept verbatim except that a keyboard button is
 * inserted between window decoration and minimize.  The content area is
 * generic: Linux GUI windows put a SurfaceView there, the terminal puts the
 * real Termux {@code TerminalView}.</p>
 */
abstract class FloatingWindowFrame extends FrameLayout {
    interface Callbacks {
        void onMinimize(FloatingWindowFrame frame);
        void onClose(FloatingWindowFrame frame);
        void onWindowFocusChanged(FloatingWindowFrame frame, boolean focused);
        void onWindowTouched(FloatingWindowFrame frame);
        void onFullscreenChanged(FloatingWindowFrame frame, boolean fullscreen);
        void onBoundsChanged(FloatingWindowFrame frame);
        void onStyleChanged(FloatingWindowFrame frame);
    }

    protected final Context context;
    protected final WindowManager windowManager;
    protected final WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
    protected final Callbacks callbacks;
    protected final Prefs prefs;
    protected final FrameLayout content;
    private final WindowStyle style = new WindowStyle();

    private final View titleBar;
    private final View titleIdentity;
    private final ImageView iconView;
    private final TextView windowNumberView;
    private final TextView sessionTitleView;
    private final ImageButton settingsButton;
    private final ImageButton keyboardButton;
    private final ImageButton minimizeButton;
    private final ImageButton maximizeButton;
    private final ImageButton closeButton;

    protected boolean shown;
    protected int screenWidth, screenHeight;

    private int restoreX, restoreY, restoreW, restoreH;
    private boolean maximized;
    private String maximizeLabel = "最大化";
    private float downRawX, downRawY;
    private int startX, startY, startW, startH;
    private int resizeMode;   // 0 none, 1 left, 2 right, 3 bottom
    private boolean dragging;
    private long lastTitleTap;
    private boolean raising;
    private boolean windowFocusable;
    private float gestureDownX, gestureDownY;
    private boolean gestureMoved;
    private Runnable raiseOnHold;
    protected boolean keyboardWanted;

    private static final int MODE_NONE = 0, MODE_LEFT = 1, MODE_RIGHT = 2, MODE_BOTTOM = 3;

    FloatingWindowFrame(Context c, Callbacks callbacks) {
        super(c);
        this.context = c;
        this.callbacks = callbacks;
        this.raiseOnHold = () -> {
            if (!gestureMoved) callbacks.onWindowTouched(this);
        };
        this.prefs = new Prefs(c);
        style.alpha = prefs.windowAlpha();
        style.titlebarHeightDp = prefs.titlebarHeightDp();
        style.borderWidthDp = prefs.borderWidthDp();
        this.windowManager = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);

        LayoutInflater.from(c).inflate(R.layout.float_window, this, true);
        titleBar = findViewById(R.id.title_bar);
        titleIdentity = findViewById(R.id.title_identity);
        iconView = (ImageView) findViewById(R.id.title_icon);
        windowNumberView = (TextView) findViewById(R.id.title_window_number);
        sessionTitleView = (TextView) findViewById(R.id.session_title);
        settingsButton = (ImageButton) findViewById(R.id.settings_button);
        keyboardButton = (ImageButton) findViewById(R.id.keyboard_button);
        minimizeButton = (ImageButton) findViewById(R.id.minimize_button);
        maximizeButton = (ImageButton) findViewById(R.id.maximize_button);
        closeButton = (ImageButton) findViewById(R.id.close_button);
        content = (FrameLayout) findViewById(R.id.window_content);

        settingsButton.setOnClickListener(v -> onSettings());
        keyboardButton.setOnClickListener(v -> showKeyboard());
        minimizeButton.setOnClickListener(v -> minimizeFrame());
        maximizeButton.setOnClickListener(v -> onMaximizeRequested());
        updateMaximizeButton();
        closeButton.setOnClickListener(v -> closeFrame());

        int[] screen = Ui.screenSize(c);
        screenWidth = screen[0];
        screenHeight = screen[1];

        titleBar.getLayoutParams().height = Ui.dp(c, style.titlebarHeightDp);
        applyChrome();
        setupDrag(titleIdentity);
        setupResizeEdges();
    }

    /* ---- content / title ---- */

    protected void setContent(View view) {
        content.removeAllViews();
        content.addView(view, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    }

    protected void setIcon(int resId) {
        if (iconView != null) iconView.setImageResource(resId);
    }

    protected void setWindowNumber(String number) {
        if (windowNumberView != null) windowNumberView.setText(number);
    }

    protected void setTitle(String title, String subtitle) {
        if (sessionTitleView != null) {
            sessionTitleView.setText(title == null || title.isEmpty() ? "Anland" : title);
        }
    }

    protected String titleText() {
        return sessionTitleView == null ? "" : sessionTitleView.getText().toString();
    }

    /* ---- window appearance ---- */

    protected void applyChrome() {
        int border = Math.max(0, Ui.dp(context, style.borderWidthDp));
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(0xFF12171D);
        bg.setCornerRadius(Ui.dpf(context, 12));
        if (border > 0) bg.setStroke(border, 0x99596E82);
        setBackground(bg);
        setPadding(border, border, border, border);
        setClipToOutline(true);
        invalidateOutline();

        int titleH = Ui.dp(context, style.titlebarHeightDp);
        if (titleBar.getLayoutParams().height != titleH) {
            titleBar.getLayoutParams().height = titleH;
            titleBar.requestLayout();
        }
        applyAlpha();
    }

    protected void applyAlpha() {
        lp.alpha = Math.max(0.30f, Math.min(1f, style.alpha / 255f));
    }

    void setWindowAlpha(int alpha) {
        style.alpha = Prefs.clamp(alpha, 76, 255);
        applyAlpha();
        if (shown) {
            try { windowManager.updateViewLayout(this, lp); } catch (Exception ignored) { }
        }
        if (callbacks != null) callbacks.onStyleChanged(this);
    }

    int windowAlpha() { return style.alpha; }

    int windowTitlebarHeightDp() { return style.titlebarHeightDp; }

    int windowBorderWidthDp() { return style.borderWidthDp; }

    int windowScalePercent() { return style.scalePercent; }

    void resetWindowStyle() {
        int oldScale = style.scalePercent;
        style.alpha = 230;
        style.titlebarHeightDp = 38;
        style.borderWidthDp = 1;
        style.scalePercent = oldScale;
        applyChrome();
        setWindowScalePercent(100);
        if (callbacks != null) callbacks.onStyleChanged(this);
    }

    /** Scales this window's outer bounds, independently of every other window. */
    void setWindowScalePercent(int percent) {
        percent = Prefs.clamp(percent, 50, 150);
        if (percent == style.scalePercent) return;
        if (maximized) {
            style.scalePercent = percent;
            return;
        }
        float ratio = percent / (float) style.scalePercent;
        int newW = Math.max(Ui.dp(context, 220), Math.round(lp.width * ratio));
        int newH = Math.max(Ui.dp(context, 160), Math.round(lp.height * ratio));
        newW = Math.min(newW, screenWidth);
        newH = Math.min(newH, screenHeight);
        style.scalePercent = percent;
        updateBounds(lp.x, lp.y, newW, newH);
        if (callbacks != null) {
            callbacks.onBoundsChanged(this);
            callbacks.onStyleChanged(this);
        }
    }

    void setChromeTitlebarHeight(int dp) {
        style.titlebarHeightDp = Prefs.clamp(dp, 32, 64);
        applyChrome();
        if (callbacks != null) callbacks.onStyleChanged(this);
    }

    void setChromeBorderWidth(int dp) {
        style.borderWidthDp = Prefs.clamp(dp, 0, 8);
        applyChrome();
        if (callbacks != null) callbacks.onStyleChanged(this);
    }

    /** Apply persisted outer geometry; used when restoring a hidden window. */
    void applyPersistedGeometry(int width, int height) {
        int w = Math.max(Ui.dp(context, 220), width);
        int h = Math.max(Ui.dp(context, 160), height);
        updateBounds(lp.x, lp.y, w, h);
    }

    /** Apply a persisted style without changing the window geometry. */
    void applyPersistedState(float opacity, float windowScale,
                             int titlebarDp, int borderDp) {
        style.alpha = Prefs.clamp(Math.round(opacity * 255f), 76, 255);
        style.scalePercent = Prefs.clamp(Math.round(windowScale * 100f), 50, 150);
        style.titlebarHeightDp = Prefs.clamp(titlebarDp, 32, 64);
        style.borderWidthDp = Prefs.clamp(borderDp, 0, 8);
        applyChrome();
    }

    /* ---- WindowManager lifecycle ---- */

    protected void buildWindowParams(int width, int height, int x, int y) {
        lp.type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        lp.format = PixelFormat.TRANSLUCENT;
        lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.width = width;
        lp.height = height;
        lp.x = x;
        lp.y = y;
        // Leave softInputMode unspecified, like Termux:Float.  ADJUST_PAN on a
        // non-Activity overlay can prevent some IMEs from attaching.
        if (Build.VERSION.SDK_INT >= 30) {
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        } else if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        lp.setTitle("Konsole Float");
        applyAlpha();
    }

    boolean showWindow() {
        if (shown) {
            try { windowManager.updateViewLayout(this, lp); } catch (Exception ignored) { }
            return true;
        }
        try {
            windowManager.addView(this, lp);
            shown = true;
            onWindowShown();
            if (maximized && callbacks != null)
                callbacks.onFullscreenChanged(this, true);
            return true;
        } catch (Exception e) {
            android.util.Log.e("anland-float", "addView failed", e);
            return false;
        }
    }

    void hideWindow() {
        if (!shown) return;
        releaseWindowFocus();
        if (maximized && callbacks != null) callbacks.onFullscreenChanged(this, false);
        onWindowHidden();
        try { windowManager.removeViewImmediate(this); } catch (Exception ignored) { }
        shown = false;
    }

    boolean isWindowShown() { return shown; }

    /**
     * Re-add the overlay at the end of WindowManager's z-order.  Android has
     * no public "raise" call for application overlay windows; remove/add is
     * the deterministic way to make the clicked window the topmost one.
     */
    void raiseOverlay() {
        if (!shown || raising) return;
        raising = true;
        // Capture before remove: detaching the window can deliver a focus-loss
        // callback that hides the IME and clears keyboardWanted.
        final boolean restoreKeyboard = keyboardWanted;
        try {
            windowManager.removeViewImmediate(this);
            windowManager.addView(this, lp);
            onWindowShown();
            if (restoreKeyboard) {
                postDelayed(this::showKeyboard, 90);
            }
        } catch (Exception e) {
            android.util.Log.e("anland-float", "raiseOverlay failed", e);
            shown = false;
        } finally {
            raising = false;
        }
    }

    int windowX() { return lp.x; }
    int windowY() { return lp.y; }
    int windowWidth() { return lp.width; }
    int windowHeight() { return lp.height; }

    protected void closeFrame() {
        if (callbacks != null) callbacks.onClose(this);
    }

    protected void minimizeFrame() {
        if (callbacks != null) callbacks.onMinimize(this);
    }

    protected abstract void onWindowShown();
    protected abstract void onWindowHidden();
    protected abstract void onSettings();
    protected abstract void showKeyboard();

    protected void onFrameFocus(boolean focused) {
        if (callbacks != null) callbacks.onWindowFocusChanged(this, focused);
    }

    @Override public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (!hasWindowFocus && windowFocusable && !raising) {
            // Once another window owns focus, drop focusability again so the
            // application underneath can keep using its own IME.
            post(this::releaseWindowFocus);
        }
        onFrameFocus(hasWindowFocus);
    }

    /** Called by terminal/GUI keyboard actions, never merely by showing a window. */
    protected void ensureWindowFocusable() {
        if (!windowFocusable) {
            windowFocusable = true;
            lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            if (shown) {
                try { windowManager.updateViewLayout(this, lp); } catch (Exception ignored) { }
            }
        }
        requestFocus();
    }

    /** Return focus/IME to the app underneath when the user touches elsewhere. */
    void releaseWindowFocus() {
        if (!windowFocusable) return;
        windowFocusable = false;
        lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        clearFocus();
        if (shown) {
            try { windowManager.updateViewLayout(this, lp); } catch (Exception ignored) { }
        }
        onReleaseFocus();
    }

    /** Hook for subclasses to hide their IME/selection state. */
    protected void onReleaseFocus() { }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_OUTSIDE) {
            // Touching any other app/taskbar must release our focus before that
            // app asks for the IME.
            releaseWindowFocus();
        } else if (action == MotionEvent.ACTION_DOWN) {
            // A hold raises without lifting the finger.  A tap or drag is
            // raised on release so the child keeps receiving the whole gesture
            // (WindowManager raise is remove/add and would cancel it).
            gestureMoved = false;
            gestureDownX = event.getRawX();
            gestureDownY = event.getRawY();
            removeCallbacks(raiseOnHold);
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (!gestureMoved) {
                float dx = event.getRawX() - gestureDownX;
                float dy = event.getRawY() - gestureDownY;
                int slop = android.view.ViewConfiguration.get(context).getScaledTouchSlop();
                if (Math.hypot(dx, dy) > slop) {
                    gestureMoved = true;
                    removeCallbacks(raiseOnHold);
                }
            }
        } else if (action == MotionEvent.ACTION_UP) {
            removeCallbacks(raiseOnHold);
            final FloatingWindowFrame self = this;
            post(() -> {
                if (callbacks != null) callbacks.onWindowTouched(self);
            });
        } else if (action == MotionEvent.ACTION_CANCEL) {
            removeCallbacks(raiseOnHold);
        }
        return super.dispatchTouchEvent(event);
    }

    /* ---- drag / resize / maximize ---- */

    private void setupDrag(View handle) {
        handle.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = e.getRawX();
                    downRawY = e.getRawY();
                    startX = lp.x;
                    startY = lp.y;
                    startW = lp.width;
                    startH = lp.height;
                    dragging = false;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    // v25_2: a maximized window is fixed at the display bounds.
                    if (maximized) return true;
                    float dx = e.getRawX() - downRawX;
                    float dy = e.getRawY() - downRawY;
                    if (!dragging && Math.hypot(dx, dy) > Ui.dp(context, 5)) dragging = true;
                    if (dragging) {
                        lp.x = clampX(startX + (int) dx, lp.width);
                        lp.y = clampY(startY + (int) dy, lp.height);
                        try { windowManager.updateViewLayout(this, lp); } catch (Exception ignored) { }
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP: {
                    long now = System.currentTimeMillis();
                    if (!dragging && now - lastTitleTap < 350) onMaximizeRequested();
                    lastTitleTap = now;
                    if (dragging && callbacks != null) callbacks.onBoundsChanged(this);
                    dragging = false;
                    return true;
                }
                default:
                    return false;
            }
        });
    }

    private void setupResizeEdges() {
        int edge = Ui.dp(context, 14);
        addResizeEdge(MODE_LEFT, edge, Gravity.START);
        addResizeEdge(MODE_RIGHT, edge, Gravity.END);
        addResizeEdge(MODE_BOTTOM, edge, Gravity.BOTTOM);
    }

    private void addResizeEdge(int mode, int thickness, int gravity) {
        View edge = new View(context);
        edge.setBackgroundColor(Color.TRANSPARENT);
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(
                mode == MODE_BOTTOM ? FrameLayout.LayoutParams.MATCH_PARENT : thickness,
                mode == MODE_BOTTOM ? thickness : FrameLayout.LayoutParams.MATCH_PARENT,
                gravity);
        p.topMargin = mode == MODE_BOTTOM ? 0 : Ui.dp(context, prefs.titlebarHeightDp());
        addView(edge, p);
        edge.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    // v25_2 does not resize a maximized window.
                    if (maximized) return true;
                    resizeMode = mode;
                    downRawX = e.getRawX();
                    downRawY = e.getRawY();
                    startW = lp.width;
                    startH = lp.height;
                    startX = lp.x;
                    startY = lp.y;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (resizeMode == MODE_NONE) return false;
                    int dx = (int) (e.getRawX() - downRawX);
                    int dy = (int) (e.getRawY() - downRawY);
                    int minW = Ui.dp(context, 220), minH = Ui.dp(context, 160);
                    if (resizeMode == MODE_LEFT) {
                        int w = Math.max(minW, startW - dx);
                        int x = startX + (startW - w);
                        x = Math.max(0, x);
                        lp.x = x;
                        lp.width = Math.min(w, screenWidth - x);
                    } else if (resizeMode == MODE_RIGHT) {
                        lp.width = Math.max(minW, Math.min(startW + dx, screenWidth - startX));
                    } else {
                        lp.height = Math.max(minH, Math.min(startH + dy,
                                screenHeight - startY));
                    }
                    try { windowManager.updateViewLayout(this, lp); } catch (Exception ignored) { }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    resizeMode = MODE_NONE;
                    if (callbacks != null) callbacks.onBoundsChanged(this);
                    return true;
                default:
                    return false;
            }
        });
    }

    /** GUI windows override this to launch the original fullscreen Activity. */
    protected void onMaximizeRequested() { toggleMaximize(); }

    protected void setMaximizeActionLabel(String label) {
        if (label != null && !label.isEmpty()) maximizeLabel = label;
        updateMaximizeButton();
    }

    private void toggleMaximize() {
        if (!maximized) {
            restoreX = lp.x;
            restoreY = lp.y;
            restoreW = lp.width;
            restoreH = lp.height;
            maximized = true;
            // Terminal windows maximize over the usable display only: never
            // over the status/navigation bar areas.
            int[] u = Ui.usableBounds(context);
            updateBounds(u[0], u[1], Math.max(1, u[2] - u[0]), Math.max(1, u[3] - u[1]));
        } else {
            maximized = false;
            updateBounds(restoreX, restoreY, restoreW, restoreH);
        }
        updateMaximizeButton();
        if (callbacks != null) {
            callbacks.onFullscreenChanged(this, maximized);
            callbacks.onBoundsChanged(this);
        }
    }

    private void updateMaximizeButton() {
        if (maximizeButton == null) return;
        maximizeButton.setImageResource(maximized
                ? R.drawable.ic_window_restore : R.drawable.ic_window_maximize);
        maximizeButton.setContentDescription(maximized ? "还原窗口" : maximizeLabel);
    }

    void refreshScreenSize() {
        int[] screen = Ui.screenSize(context);
        screenWidth = screen[0];
        screenHeight = screen[1];
        if (shown) {
            int w = Math.min(lp.width, screenWidth);
            int h = Math.min(lp.height, screenHeight);
            if (maximized) {
                int[] u = Ui.usableBounds(context);
                updateBounds(u[0], u[1], Math.max(1, u[2] - u[0]), Math.max(1, u[3] - u[1]));
            } else updateBounds(lp.x, lp.y, w, h);
            if (callbacks != null) callbacks.onBoundsChanged(this);
        }
    }

    protected int clampX(int x, int w) {
        return Math.max(0, Math.min(x, Math.max(0, screenWidth - w)));
    }

    protected int clampY(int y, int h) {
        // v25_2 WindowGeometry.move(): only the display bounds constrain the
        // window.  The taskbar is a topmost overlay, not a layout boundary, so
        // a window may be dragged down behind it.
        return Math.max(0, Math.min(y, Math.max(0, screenHeight - h)));
    }

    void updateBounds(int x, int y, int w, int h) {
        lp.x = clampX(x, w);
        lp.y = clampY(y, h);
        lp.width = w;
        lp.height = h;
        if (shown) {
            try { windowManager.updateViewLayout(this, lp); } catch (Exception ignored) { }
        }
    }
}
