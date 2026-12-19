package com.anlandnext;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.anlandnext.terminal.TermuxSession;
import com.anlandnext.terminal.TermuxViewClient;
import com.termux.view.TerminalView;

/** Floating terminal window: KWin/Konsole v25_2 chrome + the real Termux
 *  {@link TerminalView} and terminal emulator. */
final class TerminalWindow extends FloatingWindowFrame {
    interface Host {
        Callbacks callbacks();
        void openTerminalDecoration(TerminalWindow window);
        void closeTerminal(TerminalWindow window);
    }

    private final Host host;
    final TermuxSession session;
    private final TerminalView terminalView;
    private LinearLayout selectionToolbar;

    TerminalWindow(Context c, TermuxSession session, Host host,
                   int x, int y, int width, int height) {
        super(c, host.callbacks());
        this.host = host;
        this.session = session;

        setWindowNumber("#" + session.sequence);
        setTitle(session.displayName(), null);
        setIcon(R.drawable.ic_window_terminal);

        terminalView = new TerminalView(c, null);
        // The XML Termux layout sets these attributes; direct construction
        // must set them explicitly or requestFocus()/IME never works.
        terminalView.setFocusable(true);
        terminalView.setFocusableInTouchMode(true);
        terminalView.setClickable(true);
        terminalView.setBackgroundColor(Color.BLACK);
        terminalView.setTextSize(new Prefs(c).terminalTextSizeSp());
        terminalView.setTerminalViewClient(new TermuxViewClient(
                new TermuxViewClient.Owner() {
                    @Override public void showKeyboard() { TerminalWindow.this.showKeyboard(); }
                    @Override public void onScale(float scale) {
                        int size = new Prefs(c).terminalTextSizeSp();
                        if (scale > 1.1f) size++;
                        else if (scale < 0.9f) size--;
                        setFontSize(size);
                    }
                    @Override public void copyModeChanged(boolean selecting) {
                        if (selectionToolbar != null)
                            selectionToolbar.setVisibility(selecting ? View.VISIBLE : View.GONE);
                    }
                }));

        FrameLayout contentHost = new FrameLayout(c);
        contentHost.addView(terminalView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        selectionToolbar = buildSelectionToolbar(c);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        tlp.setMargins(Ui.dp(c, 8), Ui.dp(c, 8), 0, 0);
        contentHost.addView(selectionToolbar, tlp);
        setContent(contentHost);

        buildWindowParams(Math.max(Ui.dp(c, 220), width), Math.max(Ui.dp(c, 160), height), x, y);
        updateBounds(x, y, lp.width, lp.height);

        session.setListener(new TermuxSession.Listener() {
            @Override public void onChanged(TermuxSession s) {
                terminalView.post(() -> terminalView.onScreenUpdated());
            }
            @Override public void onExited(TermuxSession s, int code) {
                terminalView.post(() -> setTitle(s.displayName(), null));
            }
            @Override public void onTitleChanged(TermuxSession s, String title) { }
        });

        // TerminalView measures first, then starts/resizes the pty.
        terminalView.post(() -> terminalView.attachSession(session.terminal));
    }

    private LinearLayout buildSelectionToolbar(Context c) {
        LinearLayout bar = new LinearLayout(c);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundResource(R.drawable.bg_selection_toolbar);
        bar.setElevation(Ui.dpf(c, 8));
        bar.setVisibility(View.GONE);
        bar.setPadding(Ui.dp(c, 4), Ui.dp(c, 4), Ui.dp(c, 4), Ui.dp(c, 4));

        TextView copy = selectionButton(c, "复制", R.drawable.ic_selection_copy);
        copy.setOnClickListener(v -> {
            String text = terminalView.getSelectedText();
            if (text != null && !text.isEmpty()) {
                ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Anland terminal", text));
                Toast.makeText(c, "已复制", Toast.LENGTH_SHORT).show();
            }
            terminalView.stopTextSelectionMode();
        });
        bar.addView(copy);

        View divider = new View(c);
        divider.setBackgroundColor(0xff3e5061);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(1, Ui.dp(c, 20));
        dlp.setMargins(Ui.dp(c, 2), 0, Ui.dp(c, 2), 0);
        bar.addView(divider, dlp);

        TextView paste = selectionButton(c, "粘贴", R.drawable.ic_selection_paste);
        paste.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence text = cm.getPrimaryClip().getItemAt(0).coerceToText(c);
                if (text != null) {
                    byte[] bytes = text.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    session.terminal.write(bytes, 0, bytes.length);
                }
            }
            terminalView.stopTextSelectionMode();
        });
        bar.addView(paste);
        return bar;
    }

    private TextView selectionButton(Context c, String text, int icon) {
        TextView t = Ui.text(c, text, 12, 0xfff1f5f9, false);
        t.setGravity(Gravity.CENTER);
        t.setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0);
        t.setCompoundDrawablePadding(Ui.dp(c, 6));
        t.setPadding(Ui.dp(c, 10), 0, Ui.dp(c, 10), 0);
        t.setMinHeight(Ui.dp(c, 36));
        t.setBackgroundResource(R.drawable.bg_selection_button);
        return t;
    }

    void setFontSize(int sp) {
        sp = Prefs.clamp(sp, 9, 26);
        new Prefs(context).setTerminalTextSizeSp(sp);
        terminalView.setTextSize(sp);
    }

    @Override protected void onSettings() {
        host.openTerminalDecoration(this);
    }

    @Override protected void onFrameFocus(boolean focused) {
        if (focused && keyboardWanted) showImeNow();
    }

    @Override protected void showKeyboard() {
        keyboardWanted = true;
        ensureWindowFocusable();
        terminalView.requestFocus();
        terminalView.requestFocusFromTouch();
        // Once the overlay is focusable the window focus arrives
        // asynchronously; giving it a moment makes the IME attach reliably
        // on Android 10–16.
        terminalView.postDelayed(this::showImeNow, 80);
    }

    private void showImeNow() {
        if (!keyboardWanted) return;
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsetsController c = terminalView.getWindowInsetsController();
            if (c != null) c.show(android.view.WindowInsets.Type.ime());
        }
        InputMethodManager imm = (InputMethodManager) context
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(terminalView, 0);
    }

    @Override protected void onWindowShown() {
        if (!terminalView.hasFocus()) terminalView.requestFocus();
        terminalView.postDelayed(() -> {
            terminalView.requestFocus();
            terminalView.onScreenUpdated();
        }, 50);
    }

    @Override protected void onReleaseFocus() {
        keyboardWanted = false;
        InputMethodManager imm = (InputMethodManager) context
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(terminalView.getWindowToken(), 0);
        if (terminalView.isSelectingText()) terminalView.stopTextSelectionMode();
        if (selectionToolbar != null) selectionToolbar.setVisibility(View.GONE);
    }

    @Override protected void onWindowHidden() {
        keyboardWanted = false;
        InputMethodManager imm = (InputMethodManager) context
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(terminalView.getWindowToken(), 0);
        if (terminalView.isSelectingText()) terminalView.stopTextSelectionMode();
        if (selectionToolbar != null) selectionToolbar.setVisibility(View.GONE);
    }
}
