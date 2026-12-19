package com.anlandnext;

import android.content.Context;
import android.content.SharedPreferences;

/** Small typed wrapper around the taskbar's SharedPreferences. */
final class Prefs {
    private static final String FILE = "anland_taskbar";

    final SharedPreferences sp;

    Prefs(Context context) {
        sp = context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    int taskbarAlpha() { return clamp(sp.getInt("taskbar_alpha", 232), 64, 255); }
    void setTaskbarAlpha(int v) { sp.edit().putInt("taskbar_alpha", clamp(v, 64, 255)).apply(); }

    int terminalTextSizeSp() { return clamp(sp.getInt("terminal_text_sp", 12), 9, 26); }
    void setTerminalTextSizeSp(int v) { sp.edit().putInt("terminal_text_sp", clamp(v, 9, 26)).apply(); }

    int windowAlpha() { return clamp(sp.getInt("window_alpha", 230), 76, 255); }
    void setWindowAlpha(int v) { sp.edit().putInt("window_alpha", clamp(v, 76, 255)).apply(); }

    int titlebarHeightDp() { return clamp(sp.getInt("titlebar_height_dp", 38), 32, 64); }
    void setTitlebarHeightDp(int v) { sp.edit().putInt("titlebar_height_dp", clamp(v, 32, 64)).apply(); }

    int borderWidthDp() { return clamp(sp.getInt("border_width_dp", 1), 0, 8); }
    void setBorderWidthDp(int v) { sp.edit().putInt("border_width_dp", clamp(v, 0, 8)).apply(); }

    boolean hideSystemBars() { return sp.getBoolean("hide_system_bars", true); }
    void setHideSystemBars(boolean v) { sp.edit().putBoolean("hide_system_bars", v).apply(); }

    int defaultWindowWidth() { return sp.getInt("win_w", 0); }
    int defaultWindowHeight() { return sp.getInt("win_h", 0); }
    void setDefaultWindowSize(int w, int h) {
        sp.edit().putInt("win_w", w).putInt("win_h", h).apply();
    }

    int lastWindowX(long id) { return sp.getInt("win_x_" + id, Integer.MIN_VALUE); }
    int lastWindowY(long id) { return sp.getInt("win_y_" + id, Integer.MIN_VALUE); }
    int lastWindowW(long id) { return sp.getInt("win_w_" + id, 0); }
    int lastWindowH(long id) { return sp.getInt("win_h_" + id, 0); }
    void saveWindowBounds(long id, int x, int y, int w, int h) {
        sp.edit().putInt("win_x_" + id, x).putInt("win_y_" + id, y)
                .putInt("win_w_" + id, w).putInt("win_h_" + id, h).apply();
    }

    /** daemon auto_attach value before the taskbar took it over; -1 = unchanged */
    int savedAutoAttach() { return sp.getInt("saved_auto_attach", -1); }
    void setSavedAutoAttach(int v) { sp.edit().putInt("saved_auto_attach", v).apply(); }

    static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }
}
