package com.anlandnext.terminal;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.LruCache;

import java.io.File;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Container app icon loader following the anland-shell IconLoader logic. */
public final class AppIconLoader {
    public interface Listener {
        void onIcon(String key, Bitmap bitmap);
    }

    private static final int TILE = 96;
    private static final Pattern SIZE = Pattern.compile("(\\d+)x\\d+");
    private static final int[] COLORS = {
            0xff5c6bc0, 0xff00897b, 0xffd81b60, 0xfff4511e,
            0xff3949ab, 0xff7cb342, 0xff6d4c41, 0xff00acc1
    };

    private final File dir;
    private final LruCache<String, Bitmap> mem = new LruCache<String, Bitmap>(4 * 1024) {
        @Override protected int sizeOf(String key, Bitmap v) {
            return Math.max(1, v.getByteCount() / 1024);
        }
    };
    private final ExecutorService pool = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "app-icon");
        t.setDaemon(true);
        return t;
    });
    private final Handler main = new Handler(Looper.getMainLooper());

    public AppIconLoader(Context c) {
        dir = new File(c.getFilesDir(), "app-icons");
    }

    public void load(final DesktopApp app, final String root, final Listener cb) {
        final String key = app.iconKey();
        if (!app.icon.isEmpty()) {
            Bitmap hit = mem.get(key);
            if (hit != null) {
                cb.onIcon(key, hit);
                return;
            }
        }
        pool.execute(() -> {
            Bitmap bmp = null;
            boolean real = false;
            if (!app.icon.isEmpty()) {
                bmp = decodeDisk(key);
                real = bmp != null;
                if (bmp == null && root != null) {
                    bmp = fetch(app, key, root);
                    real = bmp != null;
                }
            }
            // No icon in the container (or no readable rootfs): first letter.
            if (bmp == null) bmp = letter(app.name);
            if (real) mem.put(key, bmp);
            final Bitmap b = bmp;
            main.post(() -> cb.onIcon(key, b));
        });
    }

    private Bitmap fetch(DesktopApp app, String key, String root) {
        String base = root.endsWith("/") ? root.substring(0, root.length() - 1) : root;
        List<String> candidates = new ArrayList<>();
        if (app.icon.startsWith("/")) {
            candidates.add(base + app.icon);
        } else {
            StringBuilder find = new StringBuilder("find ");
            for (String dir : new String[]{"/usr/share/icons", "/usr/share/pixmaps",
                    "/usr/local/share/icons", "/root/.local/share/icons", "/home"}) {
                find.append(RootShell.quote(base + dir)).append(' ');
            }
            String expr = app.icon.contains(".") ? app.icon : app.icon + ".*";
            find.append("-name ").append(RootShell.quote(expr))
                    .append(" 2>/dev/null | head -30");
            RootShell.Result r = RootShell.run(find.toString(), 20000);
            if (r.out != null) {
                for (String line : r.out.split("\n")) {
                    line = line.trim();
                    if (!line.isEmpty()) candidates.add(line);
                }
            }
        }
        String best = pick(candidates);
        while (best != null) {
            Bitmap b = fetchDecode(best, app, base);
            if (b != null) {
                saveDisk(key, b);
                return b;
            }
            candidates.remove(best);
            best = pick(candidates);
        }
        return null;
    }

    private static String pick(List<String> paths) {
        String best = null;
        int bestScore = -1, bestSize = -1;
        for (String p : paths) {
            int dot = p.lastIndexOf('.');
            String ext = dot < 0 ? "" : p.substring(dot + 1).toLowerCase(Locale.ROOT);
            int score;
            if ("png".equals(ext)) score = 3;
            else if ("webp".equals(ext)) score = 2;
            else if ("jpg".equals(ext) || "jpeg".equals(ext)
                    || "bmp".equals(ext) || "gif".equals(ext)) score = 1;
            else continue;
            int size = 0;
            Matcher m = SIZE.matcher(p);
            if (m.find()) {
                try { size = Integer.parseInt(m.group(1)); } catch (Exception ignored) { }
            }
            if (score > bestScore || (score == bestScore && size > bestSize)) {
                best = p;
                bestScore = score;
                bestSize = size;
            }
        }
        return best;
    }

    private static Bitmap fetchDecode(String path, DesktopApp app, String root) {
        String text = base64("base64 " + RootShell.quote(path));
        if (text == null && root != null && path.startsWith(root + "/")) {
            // A rootfs symlink with an absolute container target only resolves
            // inside the container; ask the container itself.
            String inside = path.substring(root.length());
            text = base64(Droidspaces.BIN + " -n " + RootShell.quote(app.container)
                    + " run base64 " + RootShell.quote(inside));
        }
        if (text == null) return null;
        try {
            byte[] raw = Base64.decode(text, Base64.DEFAULT);
            return BitmapFactory.decodeByteArray(raw, 0, raw.length);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String base64(String command) {
        RootShell.Result r = RootShell.run(command, 20000);
        if (r.out == null) return null;
        String s = r.out.replaceAll("\\s+", "");
        return s.isEmpty() ? null : s;
    }

    private Bitmap decodeDisk(String key) {
        File f = new File(dir, hash(key));
        if (!f.isFile()) return null;
        Bitmap b = BitmapFactory.decodeFile(f.getPath());
        if (b == null) f.delete();
        return b;
    }

    private void saveDisk(String key, Bitmap b) {
        try {
            dir.mkdirs();
            try (FileOutputStream out = new FileOutputStream(new File(dir, hash(key)))) {
                b.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
        } catch (Exception ignored) { }
    }

    private static String hash(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte x : d) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    public static Bitmap letter(String name) {
        Bitmap b = Bitmap.createBitmap(TILE, TILE, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        int color = COLORS[Math.abs(name.isEmpty() ? 0 : name.charAt(0)) % COLORS.length];
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        c.drawCircle(TILE / 2f, TILE / 2f, TILE / 2f, p);
        p.setColor(Color.WHITE);
        p.setTextSize(TILE * 0.45f);
        p.setTextAlign(Paint.Align.CENTER);
        String ch = name.isEmpty() ? "?" : name.substring(0, 1).toUpperCase(Locale.ROOT);
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(ch, TILE / 2f, TILE / 2f - (fm.ascent + fm.descent) / 2f, p);
        return b;
    }
}
