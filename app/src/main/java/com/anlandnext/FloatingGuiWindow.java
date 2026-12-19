package com.anlandnext;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;

import com.anlandnext.awl.AwlOverlayHost;

/**
 * One Linux GUI toplevel in a v25_2 KWin/Konsole floating window.  The
 * titlebar is the same chrome as the terminal windows; the content surface is
 * the daemon's Wayland render target.
 */
final class FloatingGuiWindow extends FloatingWindowFrame {
    interface Host {
        Callbacks callbacks();
        void openWindowDecoration(FloatingGuiWindow window);
        void toggleFullscreen(FloatingGuiWindow window);
        void closeGuiWindow(FloatingGuiWindow window);
    }

    final long daemonId;
    private final Host host;
    private final SurfaceView surfaceView;
    private final EditText hiddenInput;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final IBinder ctrlToken;
    private final long hostSeq;
    private String daemonTitle;
    private boolean surfaceAttached;
    private int lastW, lastH;
    private boolean closing;
    private boolean suppressDaemonClose;
    private boolean restoreAsFullscreen;
    private boolean initialFullscreen;
    /** Set by a real touch; the daemon's IME requests are honoured only after
     *  that so a newly auto-opened window cannot pop the keyboard and take
     *  focus away from the Android app the user is working in. */
    private boolean userInteracted;
    /** Last focus reported to the daemon; repeated leaves are suppressed so
     *  hide/focus-loss/panel paths never send an unpaired keyboard leave. */
    private boolean daemonFocus;
    /** A text field asked for the IME while the window had not been touched
     *  yet; open it on the first real touch instead of stealing focus now. */
    private boolean pendingImeShow;

    FloatingGuiWindow(Context c, long daemonId, String title, int index, Host host,
                      int x, int y, int width, int height, int hostSeq) {
        super(c, host.callbacks());
        this.daemonId = daemonId;
        this.daemonTitle = title;
        this.host = host;
        this.hostSeq = hostSeq;
        this.ctrlToken = new OverlayCtrl();

        setWindowNumber("#" + index);
        setTitle(displayTitle(title, daemonId), null);
        setIcon(R.drawable.ic_window_terminal);
        setMaximizeActionLabel("最大化/窗口化");

        surfaceView = new SurfaceView(c);
        surfaceView.getHolder().setFormat(PixelFormat.RGBX_8888);
        surfaceView.setFocusable(true);
        surfaceView.setFocusableInTouchMode(true);
        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) { }
            @Override public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
                if (w <= 0 || h <= 0) return;
                if (!surfaceAttached) {
                    int rc = AwlOverlayHost.attach(daemonId, w, h, holder.getSurface(),
                            ctrlToken, FloatingGuiWindow.this.hostSeq);
                    if (rc == 0) {
                        surfaceAttached = true;
                        lastW = w; lastH = h;
                    } else {
                        main.post(() -> {
                            Toast.makeText(c, "窗口已结束或 daemon 不可用", Toast.LENGTH_SHORT).show();
                            if (!closing) {
                                closing = true;
                                host.closeGuiWindow(FloatingGuiWindow.this);
                            }
                        });
                    }
                } else if (w != lastW || h != lastH) {
                    AwlOverlayHost.resize(daemonId, w, h);
                    lastW = w; lastH = h;
                }
            }
            @Override public void surfaceDestroyed(SurfaceHolder holder) {
                if (surfaceAttached) {
                    AwlOverlayHost.detach(daemonId, FloatingGuiWindow.this.hostSeq);
                    surfaceAttached = false;
                }
            }
        });
        FrameLayout surfaceHost = new FrameLayout(c);
        surfaceHost.addView(surfaceView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        hiddenInput = makeHiddenInput(c);
        surfaceHost.addView(hiddenInput, new FrameLayout.LayoutParams(2, 2, Gravity.TOP | Gravity.LEFT));
        setContent(surfaceHost);

        surfaceView.setOnTouchListener(this::onSurfaceTouch);
        surfaceView.setOnGenericMotionListener((v, e) -> onSurfaceGeneric(e));
        buildWindowParams(Math.max(Ui.dp(c, 220), width), Math.max(Ui.dp(c, 160), height), x, y);
        updateBounds(x, y, lp.width, lp.height);
    }

    private static String displayTitle(String t, long id) {
        return t == null || t.trim().isEmpty() ? "Linux 窗口 " + id : t.trim();
    }

    private EditText makeHiddenInput(Context c) {
        EditText e = new EditText(c) {
            @Override public InputConnection onCreateInputConnection(EditorInfo out) {
                out.inputType = InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
                out.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
                        | EditorInfo.IME_FLAG_NO_FULLSCREEN
                        | EditorInfo.IME_ACTION_NONE;
                return new BaseInputConnection(this, false) {
                    @Override public boolean commitText(CharSequence text, int pos) {
                        if (text != null) AwlOverlayHost.text(daemonId, AwlOverlayHost.IME_COMMIT,
                                0, 0, text.toString());
                        return true;
                    }
                    @Override public boolean setComposingText(CharSequence text, int pos) {
                        if (text != null) AwlOverlayHost.text(daemonId, AwlOverlayHost.IME_PREEDIT,
                                0, 0, text.toString());
                        return true;
                    }
                    @Override public boolean finishComposingText() {
                        AwlOverlayHost.text(daemonId, AwlOverlayHost.IME_PREEDIT, 0, 0, "");
                        return true;
                    }
                    @Override public boolean deleteSurroundingText(int before, int after) {
                        if (before > 0) AwlOverlayHost.text(daemonId, AwlOverlayHost.IME_DELETE, before, 0, "");
                        if (after > 0) AwlOverlayHost.text(daemonId, AwlOverlayHost.IME_DELETE, 0, after, "");
                        return true;
                    }
                    @Override public boolean sendKeyEvent(KeyEvent event) {
                        if (event.getAction() == KeyEvent.ACTION_DOWN) sendAndroidKey(event);
                        return true;
                    }
                };
            }
        };
        e.setBackgroundColor(0x00000000);
        e.setTextColor(0x00000000);
        e.setCursorVisible(false);
        // A fully transparent 1x1 view can be skipped by some IMEs; keep it
        // effectively invisible but still a live, attached editor target.
        e.setAlpha(0.01f);
        e.setEnabled(false);
        e.setFocusable(false);
        e.setFocusableInTouchMode(false);
        e.setClickable(false);
        e.setLongClickable(false);
        e.setImeOptions(EditorInfo.IME_ACTION_NONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        return e;
    }

    void updateDaemonTitle(String title) {
        daemonTitle = title;
        setTitle(displayTitle(title, daemonId), null);
    }

    String daemonTitle() { return daemonTitle; }

    @Override protected void onSettings() {
        host.openWindowDecoration(this);
    }

    @Override protected void onMaximizeRequested() {
        host.toggleFullscreen(this);
    }

    void prepareFullscreenHost() { suppressDaemonClose = true; }
    void clearFullscreenHost() { suppressDaemonClose = false; }

    void setRestoreAsFullscreen(boolean value) { restoreAsFullscreen = value; }
    boolean shouldRestoreAsFullscreen() { return restoreAsFullscreen; }

    void applyPersistedState(WindowStore.State st) {
        if (st == null) return;
        applyPersistedState(st.opacity, st.windowScale, st.titleBarDp, st.borderDp);
        if (st.widthDp > 0 && st.heightDp > 0) {
            applyPersistedGeometry(Ui.dp(getContext(), st.widthDp),
                    Ui.dp(getContext(), st.heightDp));
        }
        initialFullscreen = st.fullscreen;
        restoreAsFullscreen = st.fullscreen;
    }

    boolean consumeInitialFullscreen() {
        boolean value = initialFullscreen;
        initialFullscreen = false;
        return value;
    }

    @Override protected void showKeyboard() {
        keyboardWanted = true;
        userInteracted = true;
        pendingImeShow = false;
        ensureWindowFocusable();
        hiddenInput.setAlpha(0.01f);
        hiddenInput.setVisibility(View.VISIBLE);
        hiddenInput.setEnabled(true);
        hiddenInput.setFocusable(true);
        hiddenInput.setFocusableInTouchMode(true);
        hiddenInput.requestFocus();
        hiddenInput.requestFocusFromTouch();
        main.postDelayed(() -> {
            if (!keyboardWanted) return;
            if (Build.VERSION.SDK_INT >= 30) {
                android.view.WindowInsetsController c = hiddenInput.getWindowInsetsController();
                if (c != null) c.show(android.view.WindowInsets.Type.ime());
            }
            InputMethodManager imm = (InputMethodManager) context
                    .getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(hiddenInput, 0);
            notifyDaemonFocus(true);
        }, 60);
    }

    private void hideKeyboard() {
        keyboardWanted = false;
        InputMethodManager imm = (InputMethodManager) context
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(hiddenInput.getWindowToken(), 0);
    }

    @Override protected void onWindowShown() {
        main.postDelayed(() -> {
            surfaceView.requestFocus();
            notifyDaemonFocus(true);
        }, 50);
    }

    @Override protected void onWindowHidden() {
        keyboardWanted = false;
        userInteracted = false;
        pendingImeShow = false;
        hideKeyboard();
        notifyDaemonFocus(false);
        if (surfaceAttached) {
            AwlOverlayHost.detach(daemonId, hostSeq);
            surfaceAttached = false;
        }
    }

    @Override protected void onFrameFocus(boolean focused) {
        notifyDaemonFocus(focused);
        if (focused && keyboardWanted) {
            // The window focus can arrive after showKeyboard's first try;
            // show again now that the IME has a focused window to attach to.
            showKeyboard();
        } else if (!focused) {
            hideKeyboard();
        }
    }

    @Override protected void onReleaseFocus() {
        keyboardWanted = false;
        userInteracted = false;
        pendingImeShow = false;
        hideKeyboard();
        notifyDaemonFocus(false);
    }

    private void notifyDaemonFocus(boolean on) {
        if (on) {
            // Repeated enters are intentional: the daemon turns a keyboard
            // enter into a text-input enter, which is what re-opens the IME
            // after the user taps a text field again.
            daemonFocus = true;
            AwlOverlayHost.focus(daemonId, true);
        } else if (daemonFocus) {
            daemonFocus = false;
            AwlOverlayHost.focus(daemonId, false);
        }
    }

    private boolean onSurfaceTouch(View v, MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                userInteracted = true;
                requestFocus();
                notifyDaemonFocus(true);
                if (pendingImeShow) showKeyboard();
                sendTouch(AwlOverlayHost.IN_TOUCH_DOWN, e, 0);
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                sendTouch(AwlOverlayHost.IN_TOUCH_DOWN, e, e.getActionIndex());
                return true;
            case MotionEvent.ACTION_MOVE:
                for (int i = 0; i < e.getPointerCount(); i++)
                    sendTouch(AwlOverlayHost.IN_TOUCH_MOTION, e, i);
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                sendTouch(AwlOverlayHost.IN_TOUCH_UP, e, e.getActionIndex());
                return true;
            case MotionEvent.ACTION_UP:
                sendTouch(AwlOverlayHost.IN_TOUCH_UP, e, e.getActionIndex());
                return true;
            case MotionEvent.ACTION_CANCEL:
                for (int i = 0; i < e.getPointerCount(); i++)
                    AwlOverlayHost.input(daemonId, AwlOverlayHost.IN_TOUCH_CANCEL,
                            e.getPointerId(i), 0, 0, 0, 0, 0);
                return true;
            default:
                return false;
        }
    }

    private void sendTouch(int type, MotionEvent e, int idx) {
        AwlOverlayHost.input(daemonId, type, e.getPointerId(idx),
                e.getX(idx), e.getY(idx), 0, 0, 0);
    }

    private boolean onSurfaceGeneric(MotionEvent e) {
        if (e.getActionMasked() != MotionEvent.ACTION_SCROLL) return false;
        float v = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
        float h = e.getAxisValue(MotionEvent.AXIS_HSCROLL);
        if (v == 0 && h == 0) return false;
        AwlOverlayHost.input(daemonId, AwlOverlayHost.IN_PTR_ENTER, 0,
                e.getX(), e.getY(), 0, 0, 0);
        AwlOverlayHost.input(daemonId, AwlOverlayHost.IN_PTR_AXIS, 0,
                -v, h, e.getX(), e.getY(), 0);
        return true;
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int kc = event.getKeyCode();
        if (kc == KeyEvent.KEYCODE_VOLUME_UP || kc == KeyEvent.KEYCODE_VOLUME_DOWN
                || kc == KeyEvent.KEYCODE_VOLUME_MUTE
                || kc == KeyEvent.KEYCODE_BACK)
            return super.dispatchKeyEvent(event);
        if (event.getAction() != KeyEvent.ACTION_DOWN || event.getRepeatCount() > 0) return true;
        sendAndroidKey(event);
        return true;
    }

    private void sendAndroidKey(KeyEvent event) {
        int sc = event.getScanCode();
        if (sc == 0) sc = fallbackScan(event.getKeyCode());
        if (sc > 0) AwlOverlayHost.input(daemonId, AwlOverlayHost.IN_KEY, sc, 0, 0, 1, 0,
                event.getMetaState());
        if (sc > 0) AwlOverlayHost.input(daemonId, AwlOverlayHost.IN_KEY, sc, 0, 0, 0, 0, 0);
    }

    private static int fallbackScan(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER: return AwlOverlayHost.KEY_ENTER;
            case KeyEvent.KEYCODE_DEL: return AwlOverlayHost.KEY_BACKSPACE;
            case KeyEvent.KEYCODE_FORWARD_DEL: return AwlOverlayHost.KEY_DELETE;
            case KeyEvent.KEYCODE_TAB: return AwlOverlayHost.KEY_TAB;
            case KeyEvent.KEYCODE_ESCAPE: return AwlOverlayHost.KEY_ESC;
            case KeyEvent.KEYCODE_DPAD_UP: return AwlOverlayHost.KEY_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return AwlOverlayHost.KEY_DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT: return AwlOverlayHost.KEY_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return AwlOverlayHost.KEY_RIGHT;
            case KeyEvent.KEYCODE_MOVE_HOME: return AwlOverlayHost.KEY_HOME;
            case KeyEvent.KEYCODE_MOVE_END: return AwlOverlayHost.KEY_END;
            case KeyEvent.KEYCODE_PAGE_UP: return AwlOverlayHost.KEY_PAGEUP;
            case KeyEvent.KEYCODE_PAGE_DOWN: return AwlOverlayHost.KEY_PAGEDOWN;
            default: return 0;
        }
    }

    /** Daemon control endpoint: descriptor "anland.ICtrl". */
    private final class OverlayCtrl extends Binder {
        private static final String DESC = "anland.ICtrl";
        private static final int C_CLOSE = 1, C_TITLE = 2, C_IME_SHOW = 3, C_IME_HIDE = 4;

        OverlayCtrl() { attachInterface(null, DESC); }

        @Override protected boolean onTransact(int code, android.os.Parcel data,
                                               android.os.Parcel reply, int flags)
                throws android.os.RemoteException {
            if (code < FIRST_CALL_TRANSACTION || code > LAST_CALL_TRANSACTION)
                return super.onTransact(code, data, reply, flags);
            try { data.enforceInterface(DESC); } catch (Exception e) { return false; }
            if (code == C_CLOSE) {
                if (suppressDaemonClose) {
                    // The daemon evicted this overlay because the fullscreen
                    // Activity took the surface.  That is a maximize, not a
                    // client close.
                    return true;
                }
                main.post(() -> {
                    if (!closing) {
                        closing = true;
                        host.closeGuiWindow(FloatingGuiWindow.this);
                    }
                });
                return true;
            }
            if (code == C_TITLE) {
                String t = data.readString();
                if (t != null && !t.isEmpty()) main.post(() -> updateDaemonTitle(t));
                return true;
            }
            if (code == C_IME_SHOW) {
                main.post(() -> {
                    if (userInteracted) showKeyboard();
                    else pendingImeShow = true;
                });
                return true;
            }
            if (code == C_IME_HIDE) {
                main.post(() -> {
                    pendingImeShow = false;
                    hideKeyboard();
                });
                return true;
            }
            return true;
        }

        private void showKeyboard() { FloatingGuiWindow.this.showKeyboard(); }
        private void hideKeyboard() { FloatingGuiWindow.this.hideKeyboard(); }
    }
}
