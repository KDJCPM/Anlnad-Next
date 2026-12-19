package com.anlandnext;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

/**
 * Per-window persisted state, one file per Linux GUI window:
 * {@code /data/user/<android-user>/com.anlandnext/files/windowc/<id>.window}
 * (the directory below {@link Context#getFilesDir()} so it follows the
 * current Android user).
 *
 * <pre>
 * #window
 * OPACITY=0.900
 * WINDOWG=1.000
 * TITLE_BAR=38
 * BORDER=1
 * FSCREEN=0
 * WIDTH=640
 * HEIGHT=480
 * </pre>
 *
 * <ul>
 *   <li>{@code OPACITY} — 0.3 … 1.0</li>
 *   <li>{@code WINDOWG} — 0.5 … 1.5</li>
 *   <li>{@code TITLE_BAR} — 32 … 64 (dp)</li>
 *   <li>{@code BORDER} — 0 … 8 (dp)</li>
 *   <li>{@code FSCREEN} — 0 floating window / 1 fullscreen</li>
 *   <li>{@code WIDTH}/{@code HEIGHT} — dp, at least 220/160</li>
 * </ul>
 *
 * <p>The file is read when the window is created or restored from the
 * taskbar/Recents, written whenever geometry or decoration changes, and
 * deleted when the Linux GUI process (the daemon window) goes away.  On
 * start-up every file whose id is absent from the daemon's window snapshot
 * is removed.</p>
 */
final class WindowStore {
    private static final String TAG = "anland-windowstore";
    private static final String DIR = "windowc";
    private static final String SUFFIX = ".window";
    private static final String HEADER = "#window";

    static final int MIN_WIDTH_DP = 220;
    static final int MIN_HEIGHT_DP = 160;

    static final class State {
        float opacity = 0.9f;
        float windowScale = 1f;
        int titleBarDp = 38;
        int borderDp = 1;
        boolean fullscreen;
        /** 0 = not specified (use the previous/default bounds). */
        int widthDp;
        int heightDp;
    }

    private WindowStore() { }

    static File dir(Context c) {
        return new File(c.getFilesDir(), DIR);
    }

    static File file(Context c, long id) {
        return new File(dir(c), id + SUFFIX);
    }

    /** Read one window file; {@code null} when it does not exist/is invalid. */
    static State read(Context c, long id) {
        return readFile(file(c, id));
    }

    static State readFile(File f) {
        if (f == null || !f.isFile()) return null;
        State s = new State();
        boolean header = false;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                if (line.equals(HEADER)) { header = true; continue; }
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String key = line.substring(0, eq).trim();
                String value = line.substring(eq + 1).trim();
                switch (key) {
                    case "OPACITY":
                        s.opacity = clamp(parseFloat(value, s.opacity), 0.3f, 1f);
                        break;
                    case "WINDOWG":
                        s.windowScale = clamp(parseFloat(value, s.windowScale), 0.5f, 1.5f);
                        break;
                    case "TITLE_BAR":
                        s.titleBarDp = clamp(parseInt(value, s.titleBarDp), 32, 64);
                        break;
                    case "BORDER":
                        s.borderDp = clamp(parseInt(value, s.borderDp), 0, 8);
                        break;
                    case "FSCREEN":
                        s.fullscreen = "1".equals(value);
                        break;
                    case "WIDTH":
                        s.widthDp = normalizeWidth(parseInt(value, 0));
                        break;
                    case "HEIGHT":
                        s.heightDp = normalizeHeight(parseInt(value, 0));
                        break;
                    default:
                        break;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "read failed: " + f, t);
            return null;
        }
        return header ? s : null;
    }

    static boolean write(Context c, long id, State s) {
        if (s == null) return false;
        return writeFile(dir(c), id, s);
    }

    static boolean writeFile(File d, long id, State s) {
        if (s == null) return false;
        try {
            if (d == null) return false;
            if (!d.isDirectory() && !d.mkdirs()) return false;
            File dst = new File(d, id + SUFFIX);
            File tmp = new File(d, id + SUFFIX + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(encode(s).getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            // POSIX rename(2) replaces dst atomically; keep the old file if
            // the rename fails for an unexpected reason.
            if (!tmp.renameTo(dst)) {
                if (dst.exists() && !dst.delete()) {
                    tmp.delete();
                    return false;
                }
                if (!tmp.renameTo(dst)) {
                    tmp.delete();
                    return false;
                }
            }
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "write failed for " + id, t);
            try { new File(d, id + SUFFIX + ".tmp").delete(); } catch (Throwable ignored) { }
            return false;
        }
    }

    /** Exact on-disk representation (values are clamped to the supported range). */
    static String encode(State s) {
        return HEADER + "\n"
                + String.format(Locale.US, "OPACITY=%.3f\n", clamp(s.opacity, 0.3f, 1f))
                + String.format(Locale.US, "WINDOWG=%.3f\n", clamp(s.windowScale, 0.5f, 1.5f))
                + "TITLE_BAR=" + clamp(s.titleBarDp, 32, 64) + "\n"
                + "BORDER=" + clamp(s.borderDp, 0, 8) + "\n"
                + "FSCREEN=" + (s.fullscreen ? 1 : 0) + "\n"
                + "WIDTH=" + normalizeWidth(s.widthDp) + "\n"
                + "HEIGHT=" + normalizeHeight(s.heightDp) + "\n";
    }

    static void delete(Context c, long id) {
        try { file(c, id).delete(); } catch (Throwable ignored) { }
        try { new File(dir(c), id + SUFFIX + ".tmp").delete(); } catch (Throwable ignored) { }
    }

    /** Remove files whose window id is no longer reported by the daemon. */
    static void prune(Context c, Set<Long> alive) {
        pruneDir(dir(c), alive);
    }

    static void pruneDir(File d, Set<Long> alive) {
        File[] files = d == null ? null : d.listFiles();
        if (files == null) return;
        for (File f : files) {
            String name = f.getName();
            if (name.endsWith(SUFFIX + ".tmp")) {
                f.delete();
                continue;
            }
            if (!name.endsWith(SUFFIX)) continue;
            String base = name.substring(0, name.length() - SUFFIX.length());
            try {
                long id = Long.parseLong(base);
                if (alive == null || !alive.contains(id)) f.delete();
            } catch (NumberFormatException ignored) {
                f.delete();
            }
        }
    }

    private static float parseFloat(String value, float def) {
        try {
            float v = Float.parseFloat(value);
            return Float.isNaN(v) || Float.isInfinite(v) ? def : v;
        } catch (NumberFormatException ignored) {
            return def;
        }
    }

    private static int parseInt(String value, int def) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ignored) {
            return def;
        }
    }

    private static int normalizeWidth(int dp) {
        return dp <= 0 ? 0 : Math.max(MIN_WIDTH_DP, dp);
    }

    private static int normalizeHeight(int dp) {
        return dp <= 0 ? 0 : Math.max(MIN_HEIGHT_DP, dp);
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
