package com.anlandnext;

import android.content.Context;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;

/**
 * Multiline editor with the look and feel of the Termux terminal: black
 * surface, monospace glyphs and a visible cursor.  It accepts Enter
 * (unlike the old single-line env field) because the droidspaces -E file
 * is line oriented: one {@code KEY=VALUE} per line.
 */
public final class TerminalEditText extends EditText {
    public TerminalEditText(Context c) {
        super(c);
        setSingleLine(false);
        setHorizontallyScrolling(false);
        setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        setImeOptions(EditorInfo.IME_FLAG_NO_ENTER_ACTION
                | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setClickable(true);
        setLongClickable(true);
        setTextIsSelectable(true);
        setCursorVisible(true);
        setSelectAllOnFocus(false);
        setGravity(Gravity.TOP | Gravity.START);
        setTypeface(Typeface.MONOSPACE);
        setTextSize(12);
        setTextColor(0xffd8dee9);
        setHintTextColor(0xff5c6b7a);
        setBackgroundColor(0xff05080b);
        setPadding(dp(12), dp(10), dp(12), dp(10));
        setLineSpacing(0f, 1.12f);
        setVerticalScrollBarEnabled(true);
        setScrollBarStyle(View.SCROLLBARS_INSIDE_INSET);
        setOverScrollMode(View.OVER_SCROLL_NEVER);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
