package com.anlandnext.terminal;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** Minimal root-shell runner.  Droidspaces lives under /data/local and needs
 *  root, so every administrative call goes through {@code su -c}. */
final class RootShell {
    static final class Result {
        final int code;
        final String out;
        final boolean timedOut;
        Result(int code, String out, boolean timedOut) {
            this.code = code; this.out = out; this.timedOut = timedOut;
        }
        boolean ok() { return code == 0 && !timedOut; }
    }

    private RootShell() { }

    private static String suBinary() {
        String[] paths = {"/debug_ramdisk/su", "/system/bin/su", "/system/xbin/su"};
        for (String path : paths) {
            java.io.File f = new java.io.File(path);
            if (f.isFile() && f.canExecute()) return path;
        }
        return "su";
    }

    static Result run(String command, long timeoutMs) {
        Process p = null;
        try {
            p = new ProcessBuilder(suBinary(), "-c", command)
                    .redirectErrorStream(true).start();
            final Process proc = p;
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            Thread reader = new Thread(() -> {
                byte[] b = new byte[4096];
                try (InputStream in = proc.getInputStream()) {
                    int n;
                    while ((n = in.read(b)) > 0) {
                        synchronized (buf) { buf.write(b, 0, n); }
                    }
                } catch (Exception ignored) { }
            }, "root-shell-reader");
            reader.setDaemon(true);
            reader.start();
            boolean done = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!done) {
                p.destroy();
                reader.join(300);
                synchronized (buf) {
                    return new Result(-1, buf.toString(StandardCharsets.UTF_8.name()), true);
                }
            }
            reader.join(1500);
            synchronized (buf) {
                return new Result(p.exitValue(), buf.toString(StandardCharsets.UTF_8.name()), false);
            }
        } catch (Exception e) {
            return new Result(-1, "su 不可用：" + e.getMessage(), false);
        } finally {
            if (p != null && p.isAlive()) p.destroy();
        }
    }

    /** Run a command and stream each output line to a listener (used by the
     *  terminal's start phase, which may take a while). */
    static int runStreaming(String command, LineSink sink) {
        Process p = null;
        try {
            p = new ProcessBuilder(suBinary(), "-c", command)
                    .redirectErrorStream(true).start();
            try (InputStream in = p.getInputStream()) {
                byte[] b = new byte[2048];
                StringBuilder line = new StringBuilder();
                int n;
                while ((n = in.read(b)) > 0) {
                    String s = new String(b, 0, n, StandardCharsets.UTF_8);
                    for (int i = 0; i < s.length(); i++) {
                        char c = s.charAt(i);
                        if (c == '\n') { sink.line(line.toString()); line.setLength(0); }
                        else if (c != '\r') line.append(c);
                    }
                }
                if (line.length() > 0) sink.line(line.toString());
            }
            return p.waitFor();
        } catch (Exception e) {
            sink.line("su 不可用：" + e.getMessage());
            return -1;
        } finally {
            if (p != null && p.isAlive()) p.destroy();
        }
    }

    interface LineSink { void line(String s); }

    static String quote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }

    static void write(OutputStream out, String s) {
        try {
            out.write(s.getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (Exception ignored) { }
    }
}
