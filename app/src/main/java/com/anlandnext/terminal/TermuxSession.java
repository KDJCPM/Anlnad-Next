package com.anlandnext.terminal;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.util.Log;

import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import com.termux.terminal.TerminalSession;

/**
 * Droidspaces-backed session running on the real Termux terminal emulator
 * (the terminal-view/terminal-emulator libraries used by the v25_2
 * Termux:Float patch).
 */
public final class TermuxSession {
    private static final String TAG = "anland-termux";

    public interface Listener {
        void onChanged(TermuxSession session);
        void onExited(TermuxSession session, int code);
        void onTitleChanged(TermuxSession session, String title);
    }

    public final String container;
    public final int sequence;
    public final TerminalSession terminal;
    private final Context context;
    private final Client client;
    private Listener listener;
    private volatile boolean exited;

    private TermuxSession(Context context, String container, int sequence,
                          TerminalSession terminal, Client client) {
        this.context = context;
        this.container = container;
        this.sequence = sequence;
        this.terminal = terminal;
        this.client = client;
        this.client.owner = this;
    }

    public static TermuxSession open(Context context, String container, int sequence, String script) {
        String command = "export TERM=xterm-256color LANG=C.UTF-8; su -c "
                + RootShell.quote(script);
        String inheritedPath = System.getenv("PATH");
        if (inheritedPath == null || inheritedPath.isEmpty())
            inheritedPath = "/sbin:/system/sbin:/system/bin:/system/xbin";
        String path = inheritedPath + ":/debug_ramdisk:/sbin:/system/sbin:/system/bin:/system/xbin";
        String[] env = {
                "TERM=xterm-256color",
                "COLORTERM=truecolor",
                "LANG=C.UTF-8",
                "HOME=/data/local/tmp",
                "TMPDIR=/data/local/tmp",
                "SHELL=/system/bin/sh",
                "PWD=/",
                "PATH=" + path
        };
        Client client = new Client();
        TerminalSession ts;
        try {
            // argv[0] is the process name; the shell needs "-c" at argv[1].
            ts = new TerminalSession("/system/bin/sh", "/",
                    new String[]{"sh", "-c", command}, env, 2000, client);
        } catch (Throwable t) {
            Log.e(TAG, "TerminalSession create failed", t);
            throw t;
        }
        TermuxSession s = new TermuxSession(context.getApplicationContext(),
                container, sequence, ts, client);
        // The real Termux session starts its pty on the first emulator
        // initialization; TerminalView.attachSession() will resize it later.
        ts.initializeEmulator(80, 24, 8, 16);
        return s;
    }

    public void setListener(Listener l) { listener = l; }

    public String displayName() { return container + " " + sequence; }

    public boolean isRunning() {
        return !exited && terminal.isRunning();
    }

    public void close() {
        try { terminal.finishIfRunning(); } catch (Throwable ignored) { }
    }

    private Context context() { return context; }

    private static final class Client extends TermuxTerminalSessionClientBase {
        TermuxSession owner;

        @Override public void onTextChanged(TerminalSession session) {
            if (owner != null && owner.listener != null) owner.listener.onChanged(owner);
        }

        @Override public void onTitleChanged(TerminalSession session) {
            if (owner != null && owner.listener != null)
                owner.listener.onTitleChanged(owner, session.getTitle());
        }

        @Override public void onSessionFinished(TerminalSession session) {
            if (owner != null) {
                owner.exited = true;
                if (owner.listener != null)
                    owner.listener.onExited(owner, session.getExitStatus());
            }
        }

        @Override public void onCopyTextToClipboard(TerminalSession session, String text) {
            if (owner == null) return;
            ClipboardManager cm = (ClipboardManager) owner.context()
                    .getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Anland terminal", text));
        }

        @Override public void onPasteTextFromClipboard(TerminalSession session) {
            if (owner == null) return;
            ClipboardManager cm = (ClipboardManager) owner.context()
                    .getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || cm.getPrimaryClip() == null || cm.getPrimaryClip().getItemCount() == 0)
                return;
            CharSequence t = cm.getPrimaryClip().getItemAt(0).coerceToText(owner.context());
            if (t != null) {
                byte[] bytes = t.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                session.write(bytes, 0, bytes.length);
            }
        }

        @Override public void onBell(TerminalSession session) { }
        @Override public void onColorsChanged(TerminalSession session) {
            if (owner != null && owner.listener != null) owner.listener.onChanged(owner);
        }
        @Override public void onTerminalCursorStateChange(boolean state) { }
        @Override public void setTerminalShellPid(TerminalSession session, int pid) { }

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
}
