package com.anlandnext.awl;

import android.os.IBinder;
import android.view.Surface;

/**
 * Overlay-window hosting helpers for consumer apps that render a Wayland
 * toplevel in a {@code TYPE_APPLICATION_OVERLAY} window instead of an
 * Activity.  The Activity path in {@link AwlWindowActivity} remains the
 * supported default; this class only exposes the binder primitives that a
 * WindowManager-based host needs:
 *
 * <ul>
 *   <li>{@link #attach} — report an overlay Surface and the control/death
 *       token for a window (same wire call as AwlWindowActivity);</li>
 *   <li>{@link #detach} — tell the daemon the Surface is gone (minimize);</li>
 *   <li>{@link #resize} — tell the client the new Surface size;</li>
 *   <li>{@link #input}/{@link #text} — feed Android input into the client;</li>
 *   <li>{@link #focus}/{@link #close} — focus and close.</li>
 * </ul>
 *
 * <p>All methods are safe from any thread.  The daemon applies the same
 * package/uid ownership checks as the Activity path.</p>
 */
public final class AwlOverlayHost {
    /** Input event types — mirror of the daemon's AWL_IN_* (awl.h). */
    public static final int IN_PTR_ENTER = 1;
    public static final int IN_PTR_LEAVE = 2;
    public static final int IN_PTR_MOTION = 3;
    public static final int IN_PTR_BUTTON = 4;
    public static final int IN_PTR_AXIS = 5;
    public static final int IN_PTR_REL = 6;
    public static final int IN_KEY = 9;
    public static final int IN_TOUCH_DOWN = 11;
    public static final int IN_TOUCH_MOTION = 12;
    public static final int IN_TOUCH_UP = 13;
    public static final int IN_TOUCH_CANCEL = 14;

    /** IME text operations — mirror of awl.h AWL_IME_*. */
    public static final int IME_COMMIT = 1;
    public static final int IME_PREEDIT = 2;
    public static final int IME_DELETE = 3;
    public static final int IME_CURSOR = 4;

    /** Linux evdev key codes used by Android's fallback key mapping. */
    public static final int KEY_ESC = 1, KEY_BACKSPACE = 14, KEY_TAB = 15,
            KEY_ENTER = 28, KEY_LEFT = 105, KEY_RIGHT = 106,
            KEY_UP = 103, KEY_DOWN = 108, KEY_HOME = 102, KEY_END = 107,
            KEY_DELETE = 111, KEY_PAGEUP = 104, KEY_PAGEDOWN = 109;

    private AwlOverlayHost() { }

    /** Report a Surface for {@code id}. Returns 0 on success. */
    public static int attach(long id, int width, int height, Surface surface,
                             IBinder controlToken, long hostSeq) {
        return AwlClient.surface(id, width, height, surface, controlToken, hostSeq);
    }

    /** Surface removed (minimize): the daemon fully detaches the window. */
    public static void detach(long id, long hostSeq) {
        AwlClient.pause(id, hostSeq);
    }

    /** Surface size changed. */
    public static int resize(long id, int width, int height) {
        return AwlClient.resize(id, width, height);
    }

    /** Focus notification (ACTIVATED + keyboard enter/leave). */
    public static int focus(long id, boolean focused) {
        return AwlClient.focus(id, focused);
    }

    /** Ask the client to close the window. */
    public static int close(long id) {
        return AwlClient.close(id);
    }

    /** Send one input event; see the IN_* constants. */
    public static void input(long id, int type, int code, float x, float y,
                             float v1, float v2, int meta) {
        AwlClient.input(id, type, code, x, y, v1, v2, meta);
    }

    /** Send an IME text operation; see the IME_* constants. */
    public static void text(long id, int op, int a, int b, String text) {
        AwlClient.ime(id, op, a, b, text);
    }
}
