package com.anlandnext.terminal;

import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;

import com.termux.shared.termux.terminal.TermuxTerminalViewClientBase;
import com.termux.terminal.TerminalSession;

/** TerminalView client for the floating terminal: keyboard, scaling and
 *  clipboard hooks; all editing is delegated to the real Termux view. */
public final class TermuxViewClient extends TermuxTerminalViewClientBase {
    private static final String TAG = "anland-termux-view";

    public interface Owner {
        void showKeyboard();
        void onScale(float scale);
        void copyModeChanged(boolean selecting);
    }

    private final Owner owner;

    public TermuxViewClient(Owner owner) {
        this.owner = owner;
    }

    @Override public void onSingleTapUp(MotionEvent event) {
        owner.showKeyboard();
    }

    @Override public boolean onLongPress(MotionEvent event) {
        // let TerminalView start its native selection handles
        return false;
    }

    @Override public float onScale(float scale) {
        owner.onScale(scale);
        return 1.0f;
    }

    @Override public boolean shouldBackButtonBeMappedToEscape() { return false; }
    @Override public boolean shouldEnforceCharBasedInput() { return false; }
    @Override public boolean shouldUseCtrlSpaceWorkaround() { return false; }
    @Override public boolean isTerminalViewSelected() { return true; }
    @Override public void copyModeChanged(boolean copyMode) {
        owner.copyModeChanged(copyMode);
    }
    @Override public boolean onKeyDown(int keyCode, KeyEvent e, TerminalSession session) {
        return false;
    }
    @Override public boolean onKeyUp(int keyCode, KeyEvent e) { return false; }
    @Override public boolean readControlKey() { return false; }
    @Override public boolean readAltKey() { return false; }
    @Override public boolean readShiftKey() { return false; }
    @Override public boolean readFnKey() { return false; }
    @Override public boolean onCodePoint(int codePoint, boolean ctrlDown, TerminalSession session) {
        return false;
    }
    @Override public void onEmulatorSet() { }
    @Override public void logError(String tag, String message) { Log.e(TAG, message); }
    @Override public void logWarn(String tag, String message) { Log.w(TAG, message); }
    @Override public void logInfo(String tag, String message) { Log.i(TAG, message); }
    @Override public void logDebug(String tag, String message) { Log.d(TAG, message); }
    @Override public void logVerbose(String tag, String message) { Log.v(TAG, message); }
    @Override public void logStackTraceWithMessage(String tag, String message, Exception e) {
        Log.e(TAG, message, e);
    }
    @Override public void logStackTrace(String tag, Exception e) { Log.e(TAG, "terminal", e); }
}
