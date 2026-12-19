package com.anlandnext;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.Build;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.anlandnext.awl.Awl;

import java.util.List;

/** The floating taskbar: start menu, terminal emulator and one activity
 *  button per Linux GUI window.  Buttons live in a horizontal scroller so a
 *  long activity list never pushes the start menu off screen. */
final class TaskbarView extends FrameLayout {
    interface Host {
        void showStartMenu(int anchorX);
        void showContainerPicker();
        void showSessionList();
        void toggleGuiWindow(Awl.WlWindow window);
        void showWindowMenu(Awl.WlWindow window, int anchorX);
        void refreshWindows();
        void stopTaskbar();
        void onTaskbarCollapsed(boolean collapsed);
    }

    private final Context context;
    private final Host host;
    private final Prefs prefs;
    private final WindowManager windowManager;
    private final WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
    private final LinearLayout bar;
    private final LinearLayout activityList;
    private final FrameLayout terminalSlot;
    private final TextView terminalBadge;
    private final FrameLayout collapsedHandle;
    private final LinearLayout terminalButton;
    private final View startButton;
    private final int expandedHeight;
    private final int collapsedHeight;
    private final int collapsedWidth;

    private boolean collapsed;
    private boolean shown;
    private float collapsedDownX;
    private long lastPress;
    private int activeTerminalCount;

    TaskbarView(Context c, Host host) {
        super(c);
        this.context = c;
        this.host = host;
        this.prefs = new Prefs(c);
        this.windowManager = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        expandedHeight = Ui.dp(c, 58);
        collapsedHeight = Ui.dp(c, 12);
        collapsedWidth = Ui.dp(c, 76);

        bar = new LinearLayout(c);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(c, 4), 0, Ui.dp(c, 4), 0);
        bar.setBackground(Ui.gradient(0xf2232a32, 0xf2151a20, 14, c));
        addView(bar, new LayoutParams(LayoutParams.MATCH_PARENT, expandedHeight));

        View topLine = new View(c);
        topLine.setBackgroundColor(0xaa3daee9);
        LayoutParams tlp = new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(c, 1.5f),
                Gravity.TOP | Gravity.LEFT);
        addView(topLine, tlp);

        LinearLayout start = makeIconButton("☰", "开始菜单");
        startButton = start;
        start.setOnClickListener(v -> host.showStartMenu(anchorCenter(v)));
        start.setOnLongClickListener(v -> {
            setCollapsed(true);
            return true;
        });
        bar.addView(start, new LinearLayout.LayoutParams(Ui.dp(c, 48), Ui.dp(c, 52)));

        terminalSlot = new FrameLayout(c);
        terminalButton = makeIconButton(">_", "终端模拟器");
        terminalButton.setOnClickListener(v -> {
            if (activeTerminalCount > 0) host.showSessionList();
            else host.showContainerPicker();
        });
        terminalButton.setOnLongClickListener(v -> {
            host.showSessionList();
            return true;
        });
        terminalSlot.addView(terminalButton, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        terminalBadge = Ui.text(c, "0", 9, 0xffffffff, true);
        terminalBadge.setGravity(Gravity.CENTER);
        terminalBadge.setBackground(Ui.rounded(Ui.ACCENT, 8, c));
        terminalBadge.setVisibility(GONE);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(Ui.dp(c, 16), Ui.dp(c, 16),
                Gravity.TOP | Gravity.RIGHT);
        blp.setMargins(0, Ui.dp(c, 4), Ui.dp(c, 3), 0);
        terminalSlot.addView(terminalBadge, blp);
        bar.addView(terminalSlot, new LinearLayout.LayoutParams(Ui.dp(c, 52), Ui.dp(c, 52)));

        View divider = new View(c);
        divider.setBackgroundColor(0x665b6672);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(1, Ui.dp(c, 30));
        dlp.setMargins(Ui.dp(c, 2), 0, Ui.dp(c, 3), 0);
        bar.addView(divider, dlp);

        HorizontalScrollView scroll = new HorizontalScrollView(c);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        scroll.setFillViewport(true);
        activityList = new LinearLayout(c);
        activityList.setOrientation(LinearLayout.HORIZONTAL);
        activityList.setGravity(Gravity.CENTER_VERTICAL);
        scroll.addView(activityList, new HorizontalScrollView.LayoutParams(
                HorizontalScrollView.LayoutParams.WRAP_CONTENT,
                HorizontalScrollView.LayoutParams.MATCH_PARENT));
        bar.addView(scroll, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        collapsedHandle = new FrameLayout(c);
        collapsedHandle.setBackground(Ui.rounded(0xb3000000, 6, c));
        collapsedHandle.setAlpha(0.9f);
        TextView hint = Ui.text(c, "☰  ›", 10, 0xccffffff, true);
        hint.setGravity(Gravity.CENTER);
        collapsedHandle.addView(hint, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        collapsedHandle.setVisibility(GONE);
        collapsedHandle.setOnTouchListener(this::onCollapsedTouch);
        addView(collapsedHandle, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        lp.type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        lp.format = PixelFormat.TRANSLUCENT;
        lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        lp.gravity = Gravity.BOTTOM | Gravity.LEFT;
        lp.width = WindowManager.LayoutParams.MATCH_PARENT;
        lp.height = expandedHeight;
        lp.setTitle("Anland taskbar");
        applyTaskbarAlpha();
    }

    private LinearLayout makeIconButton(String glyph, String desc) {
        LinearLayout b = new LinearLayout(context);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setGravity(Gravity.CENTER);
        b.setContentDescription(desc);
        b.setBackground(Ui.ripple(context, 0x33ffffff, Ui.dp(context, 9)));
        TextView icon = Ui.text(context, glyph, 20, Ui.TEXT, false);
        icon.setGravity(Gravity.CENTER);
        icon.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        b.addView(icon, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return b;
    }

    boolean showTaskbar() {
        if (shown) return true;
        try {
            windowManager.addView(this, lp);
            shown = true;
            return true;
        } catch (Exception e) {
            android.util.Log.e("anland-taskbar", "addView(taskbar) failed", e);
            return false;
        }
    }

    void hideTaskbar() {
        if (!shown) return;
        try { windowManager.removeViewImmediate(this); } catch (Exception ignored) { }
        shown = false;
    }

    /** Re-add the taskbar at the top of WindowManager's overlay z-order. */
    void bringToFrontOnScreen() {
        if (!shown) return;
        try {
            windowManager.removeViewImmediate(this);
            windowManager.addView(this, lp);
        } catch (Exception e) {
            android.util.Log.e("anland-taskbar", "taskbar raise failed", e);
        }
    }

    boolean isCollapsed() { return collapsed; }

    int taskbarHeight() { return collapsed ? collapsedHeight : expandedHeight; }

    int topOnScreen() {
        int[] loc = new int[2];
        getLocationOnScreen(loc);
        return loc[1];
    }

    void setCollapsed(boolean value) {
        if (collapsed == value) return;
        collapsed = value;
        bar.setVisibility(value ? GONE : VISIBLE);
        collapsedHandle.setVisibility(value ? VISIBLE : GONE);
        lp.width = value ? collapsedWidth : WindowManager.LayoutParams.MATCH_PARENT;
        lp.height = value ? collapsedHeight : expandedHeight;
        if (shown) {
            try { windowManager.updateViewLayout(this, lp); } catch (Exception ignored) { }
        }
        host.onTaskbarCollapsed(value);
    }

    void expand() { setCollapsed(false); }

    private boolean onCollapsedTouch(View v, MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                collapsedDownX = e.getRawX();
                lastPress = System.currentTimeMillis();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (e.getRawX() - collapsedDownX > Ui.dp(context, 26)) {
                    // Swipe right: the black strip slides back out into the bar.
                    setCollapsed(false);
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (System.currentTimeMillis() - lastPress < 220) {
                    // A simple tap also restores it; the drag gesture remains
                    // the primary interaction described by the taskbar spec.
                    setCollapsed(false);
                }
                return true;
            default:
                return false;
        }
    }

    void refreshWindows(List<Awl.WlWindow> windows, List<TerminalSessionInfo> terminals,
                        java.util.Set<Long> openGuiIds) {
        activityList.removeAllViews();
        activeTerminalCount = terminals == null ? 0 : terminals.size();
        if (activeTerminalCount > 0) {
            terminalBadge.setText(activeTerminalCount > 99 ? "99+" : String.valueOf(activeTerminalCount));
            terminalBadge.setVisibility(VISIBLE);
        } else {
            terminalBadge.setVisibility(GONE);
        }

        if (windows == null || windows.isEmpty()) {
            TextView empty = Ui.text(context, "无 Linux 活动", 11, Ui.MUTED, false);
            empty.setPadding(Ui.dp(context, 14), 0, Ui.dp(context, 14), 0);
            empty.setGravity(Gravity.CENTER);
            activityList.addView(empty, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, Ui.dp(context, 48)));
            return;
        }
        int index = 1;
        for (Awl.WlWindow w : windows) {
            boolean open = openGuiIds != null && openGuiIds.contains(w.id);
            LinearLayout b = makeActivityButton("◈",
                    labelFor(w), open, index++);
            b.setOnClickListener(v -> host.toggleGuiWindow(w));
            b.setOnLongClickListener(v -> {
                host.showWindowMenu(w, anchorCenter(v));
                return true;
            });
            activityList.addView(b, new LinearLayout.LayoutParams(
                    Ui.dp(context, 74), Ui.dp(context, 52)));
        }
    }

    private int anchorCenter(View v) {
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        return loc[0] + v.getWidth() / 2;
    }

    /** True when a screen-space point is on the start button: taps there must
     *  reach the button (and toggle the start menu), not dismiss it as an
     *  outside touch first. */
    boolean isStartButtonAt(float screenX, float screenY) {
        if (startButton == null || !startButton.isShown()) return false;
        int[] loc = new int[2];
        startButton.getLocationOnScreen(loc);
        return screenX >= loc[0] && screenX < loc[0] + startButton.getWidth()
                && screenY >= loc[1] && screenY < loc[1] + startButton.getHeight();
    }

    private String labelFor(Awl.WlWindow w) {
        String t = w.title;
        if (t == null || t.trim().isEmpty()) t = "窗口 " + w.id;
        t = t.trim();
        return t.length() > 12 ? t.substring(0, 11) + "…" : t;
    }

    private LinearLayout makeActivityButton(String glyph, String label, boolean active, int index) {
        LinearLayout b = new LinearLayout(context);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setGravity(Gravity.CENTER);
        b.setBackground(active
                ? Ui.rounded(0x443daee9, 8, Ui.ACCENT, 1, context)
                : Ui.ripple(context, 0x33ffffff, Ui.dp(context, 8)));
        TextView icon = Ui.text(context, glyph, 16, active ? Ui.ACCENT : Ui.TEXT, false);
        icon.setGravity(Gravity.CENTER);
        b.addView(icon, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        TextView text = Ui.text(context, label, 9, active ? Ui.TEXT : Ui.MUTED, false);
        text.setSingleLine(true);
        text.setEllipsize(android.text.TextUtils.TruncateAt.END);
        text.setGravity(Gravity.CENTER);
        text.setPadding(Ui.dp(context, 3), 0, Ui.dp(context, 3), Ui.dp(context, 4));
        b.addView(text, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        b.setContentDescription("活动 " + index + "：" + label);
        return b;
    }

    void applyTaskbarAlpha() {
        int a = prefs.taskbarAlpha();
        // v25_2 titlebar palette: the taskbar uses the same Breeze gradient,
        // border colour and 12dp corner radius as the floating windows.
        android.graphics.drawable.GradientDrawable bg = Ui.gradient(
                Ui.argb(0xff3a4656, a), Ui.argb(0xff202730, a), 12, context);
        bg.setStroke(Ui.dp(context, 1), 0x99596E82);
        bar.setBackground(bg);
    }

    static final class TerminalSessionInfo {
        final String name;
        final boolean running;
        TerminalSessionInfo(String n, boolean r) { name = n; running = r; }
    }
}
