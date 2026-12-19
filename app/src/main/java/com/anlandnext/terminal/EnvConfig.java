package com.anlandnext.terminal;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * The droidspaces {@code -E} environment file shared by terminal sessions and
 * GUI app launches.  The file is plain text: one {@code KEY=VALUE} pair per
 * line; blank lines and {@code #} comments are ignored by droidspaces.
 */
public final class EnvConfig {
    private static final String FILE = "env.conf";

    /** Canonical path for the primary Android user; used before init(). */
    public static final String DEFAULT_PATH =
            "/data/user/0/com.anlandnext/files/env.conf";

    /** Default {@code -E} content: one assignment per line. */
    public static final String DEFAULT_CONTENT =
            "XDG_RUNTIME_DIR=/run/anland\n" +
            "WAYLAND_DISPLAY=wayland-0\n" +
            "XDG_SESSION_TYPE=wayland\n" +
            "MESA_LOADER_DRIVER_OVERRIDE=kgsl\n" +
            "GALLIUM_DRIVER=kgsl\n" +
            "FD_FORCE_KGSL=1\n";

    private static Context app;

    private EnvConfig() { }

    public static void init(Context c) {
        if (c != null) app = c.getApplicationContext();
        ensure();
    }

    /** Host path handed to {@code droidspaces -E}. */
    public static String path() {
        File f = file();
        return f == null ? DEFAULT_PATH : f.getAbsolutePath();
    }

    private static File file() {
        return app == null ? null : new File(app.getFilesDir(), FILE);
    }

    private static void ensure() {
        File f = file();
        if (f == null) return;
        if (!f.isFile()) {
            write(f, DEFAULT_CONTENT);
            return;
        }
        migrateLegacyLine(f);
    }

    /**
     * Old builds stored all assignments on one space-separated line, which
     * {@code -E} would read as a single value.  Split once before every
     * following {@code KEY=} token so an existing profile keeps working.
     */
    private static void migrateLegacyLine(File f) {
        String trimmed = read(f).trim();
        if (trimmed.indexOf('\n') >= 0 || trimmed.indexOf('\r') >= 0) return;
        String migrated = trimmed.replaceAll(
                "\\s+(?=[A-Za-z_][A-Za-z0-9_]*=)", "\n");
        if (migrated.isEmpty() || migrated.equals(trimmed)) return;
        write(f, migrated + "\n");
    }

    private static String read(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    /** Exact file content shown by the editor; newlines are preserved. */
    public static String raw() {
        File f = file();
        if (f == null || !f.isFile()) return DEFAULT_CONTENT;
        return read(f);
    }

    /**
     * Shell-sourceable form of the same profile.  Droidspaces implements
     * {@code -u} with {@code su - <user> -c}, and a login {@code su -}
     * clears the environment loaded by {@code -E}; a non-root launch can
     * source this file (written to the container's /run/droidspaces.env)
     * after the user switch instead.
     */
    public static String shellExport() {
        return shellExport(raw());
    }

    static String shellExport(String text) {
        StringBuilder out = new StringBuilder();
        for (String line : text.split("\\r?\\n")) {
            String l = line.trim();
            if (l.isEmpty() || l.startsWith("#")) continue;
            if (l.startsWith("export ")) l = l.substring(7).trim();
            int eq = l.indexOf('=');
            if (eq <= 0) continue;
            String key = l.substring(0, eq).trim();
            if (!key.matches("[A-Za-z_][A-Za-z0-9_]*")) continue;
            String val = l.substring(eq + 1).trim();
            if (val.length() >= 2) {
                char a = val.charAt(0), b = val.charAt(val.length() - 1);
                if ((a == '\'' && b == '\'') || (a == '"' && b == '"'))
                    val = val.substring(1, val.length() - 1);
            }
            out.append("export ").append(key).append("='")
                    .append(val.replace("'", "'\\''")).append("'\n");
        }
        return out.toString();
    }

    public static boolean save(String text) {
        File f = file();
        if (f == null) return false;
        return write(f, text == null ? "" : text);
    }

    private static boolean write(File f, String text) {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
