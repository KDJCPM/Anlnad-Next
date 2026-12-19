package com.anlandnext.terminal;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Reads and parses .desktop files from a container, following the
 *  anland-shell app discovery logic. */
public final class DesktopApps {
    private DesktopApps() { }

    /** Launchable users: the container's users(1) answer when it is running,
     *  plus the accounts declared in its /etc/passwd (UID 0 and UID >= 1000
     *  with a real login shell). */
    public static List<String> users(ContainerInfo c) {
        if (c == null) return new ArrayList<>();
        String root = Droidspaces.containerRoot(c);
        List<String> passwd = passwdUsers(root);
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        if (c.running) {
            RootShell.Result r = RootShell.run(
                    Droidspaces.BIN + " -n " + RootShell.quote(c.name) + " run users",
                    20000);
            if (r.ok() && r.out != null) {
                for (String s : r.out.trim().split("\\s+")) {
                    s = s.trim();
                    if (!validUser(s)) continue;
                    // Ignore error text ("Error: ...") unless it is an account.
                    if (!passwd.isEmpty() && !passwd.contains(s)) continue;
                    out.add(s);
                }
            }
        }
        out.addAll(passwd);
        if (out.isEmpty()) out.add("root");
        List<String> list = new ArrayList<>(out);
        list.sort((a, b) -> {
            if (a.equals("root") || b.equals("root")) {
                return a.equals("root") ? (b.equals("root") ? 0 : -1) : 1;
            }
            return a.compareToIgnoreCase(b);
        });
        return list;
    }

    /** Read .desktop files from the container rootfs for {@code user}. */
    public static List<DesktopApp> load(ContainerInfo c, String user, String root) {
        if (c == null || root == null) return new ArrayList<>();
        String home = passwdHome(root, user);
        String r = root.endsWith("/") ? root.substring(0, root.length() - 1) : root;
        // System entries first, the user's own entries last: a same-named
        // user file then overrides the system one in parse()'s id map.
        String cmd = "for f in " + RootShell.quote(r + "/usr/share/applications") + "/*.desktop "
                + RootShell.quote(r + "/usr/local/share/applications") + "/*.desktop "
                + RootShell.quote(r + home + "/.local/share/applications") + "/*.desktop; do "
                + "[ -f \"$f\" ] || continue; echo \"=== $f\"; cat \"$f\"; echo; done";
        RootShell.Result res = RootShell.run(cmd, 90000);
        if (res.out == null) return new ArrayList<>();
        return parse(c.name, res.out);
    }

    /** Accounts from the rootfs' /etc/passwd that can start a session. */
    private static List<String> passwdUsers(String root) {
        List<String> out = new ArrayList<>();
        if (root == null) return out;
        RootShell.Result r = RootShell.run(
                "cat " + RootShell.quote(root + "/etc/passwd"), 15000);
        if (r.out == null) return out;
        for (String line : r.out.split("\\r?\\n")) {
            String[] p = line.split(":", -1);
            if (p.length < 7 || !validUser(p[0])) continue;
            int uid;
            try { uid = Integer.parseInt(p[2].trim()); } catch (Exception e) { continue; }
            if (uid != 0 && uid < 1000) continue;
            String shell = p[6].trim();
            if (shell.endsWith("nologin") || shell.endsWith("/false")) continue;
            if (!out.contains(p[0])) out.add(p[0]);
        }
        return out;
    }

    private static String passwdHome(String root, String user) {
        String u = user == null ? "" : user.trim();
        if (u.isEmpty() || "root".equalsIgnoreCase(u)) return "/root";
        if (root != null) {
            RootShell.Result r = RootShell.run(
                    "awk -F: -v u=" + RootShell.quote(u) + " '$1==u{print $6; exit}' "
                            + RootShell.quote(root + "/etc/passwd"), 8000);
            if (r.out != null) {
                String line = r.out.trim().split("\\r?\\n")[0].trim();
                if (!line.isEmpty()) return line;
            }
        }
        return "/home/" + u;
    }

    private static boolean validUser(String s) {
        return s != null && s.matches("[A-Za-z_][A-Za-z0-9_.-]{0,31}\\$?");
    }

    static List<DesktopApp> parse(String container, String dump) {
        LinkedHashMap<String, DesktopApp> byId = new LinkedHashMap<>();
        String path = null;
        Map<String, String> kv = null;
        boolean main = false;
        for (String line : dump.split("\n", -1)) {
            if (line.startsWith("=== ") && line.length() > 4) {
                if (path != null) add(container, path, kv, byId);
                path = line.substring(4).trim();
                kv = new HashMap<>();
                main = false;
                continue;
            }
            if (path == null) continue;
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("#")) continue;
            if (t.startsWith("[")) {
                main = "[Desktop Entry]".equals(t);
                continue;
            }
            if (!main) continue;
            int eq = t.indexOf('=');
            if (eq > 0) kv.put(t.substring(0, eq).trim(), t.substring(eq + 1).trim());
        }
        if (path != null) add(container, path, kv, byId);
        List<DesktopApp> out = new ArrayList<>(byId.values());
        out.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }

    private static void add(String container, String path, Map<String, String> kv,
                            Map<String, DesktopApp> byId) {
        if (kv == null || kv.isEmpty()) return;
        if (!"Application".equals(kv.get("Type"))) return;
        if (trueValue(kv.get("NoDisplay")) || trueValue(kv.get("Hidden"))) return;
        String name = localized(kv, "Name");
        String exec = cleanExec(kv.get("Exec"));
        if (name == null || name.isEmpty() || exec == null || exec.isEmpty()) return;
        String id = path;
        int slash = id.lastIndexOf('/');
        if (slash >= 0) id = id.substring(slash + 1);
        if (id.endsWith(".desktop")) id = id.substring(0, id.length() - 8);
        byId.put(id, new DesktopApp(container, id, name, exec,
                kv.get("Icon"), path));
    }

    /** Drop .desktop field codes (%U, %f, %i, ...) from an Exec line. */
    private static String cleanExec(String exec) {
        if (exec == null) return null;
        return exec.replaceAll("%[fFuUdDnNickvm]", "")
                .replaceAll("\\s+", " ").trim();
    }

    private static boolean trueValue(String v) {
        return v != null && "true".equalsIgnoreCase(v.trim());
    }

    private static String localized(Map<String, String> kv, String key) {
        Locale loc = Locale.getDefault();
        String country = loc.getCountry();
        if (country != null && !country.isEmpty()) {
            String v = kv.get(key + "[" + loc.getLanguage() + "_" + country + "]");
            if (v != null) return v;
        }
        String v = kv.get(key + "[" + loc.getLanguage() + "]");
        if (v != null) return v;
        return kv.get(key);
    }
}
