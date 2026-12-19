package com.anlandnext.terminal;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Droidspaces discovery and command construction.
 *
 * <p>Containers are enumerated from the config files (the authoritative
 * on-disk list), not from the running table, so stopped containers are
 * listed too.  Running state comes from {@code droidspaces show --json}.</p>
 */
public final class Droidspaces {
    public static final String BIN = "/data/local/Droidspaces/bin/droidspaces";
    public static final String CONTAINERS_DIR = "/data/local/Droidspaces/Containers";

    private static final ExecutorService IO = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "droidspaces-io");
        t.setDaemon(true);
        return t;
    });

    public interface Callback {
        void onResult(List<ContainerInfo> containers, String error);
    }

    private Droidspaces() { }

    public static void loadAsync(Callback cb) {
        IO.execute(() -> {
            try {
                List<ContainerInfo> list = load();
                cb.onResult(list, null);
            } catch (Throwable t) {
                cb.onResult(Collections.emptyList(), t.getMessage() == null
                        ? t.toString() : t.getMessage());
            }
        });
    }

    /** Synchronous discovery; call off the UI thread. */
    public static List<ContainerInfo> load() {
        String listCmd =
                "for f in " + CONTAINERS_DIR + "/*/container.config; do " +
                "[ -f \"$f\" ] || continue; " +
                "n=$(sed -n 's/^[[:space:]]*name[[:space:]]*=[[:space:]]*//p' \"$f\" | head -n 1); " +
                "[ -n \"$n\" ] && printf '%s\\t%s\\n' \"$n\" \"$f\"; " +
                "done";
        RootShell.Result listed = RootShell.run(listCmd, 15000);
        if (!listed.ok() && (listed.out == null || listed.out.trim().isEmpty())) {
            throw new IllegalStateException(listed.timedOut
                    ? "读取容器配置超时（su 未响应）" : "su 不可用或拒绝授权");
        }
        List<ContainerInfo> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String line : listed.out.split("\\r?\\n")) {
            int tab = line.indexOf('\t');
            if (tab <= 0) continue;
            String name = clean(line.substring(0, tab));
            String path = line.substring(tab + 1).trim();
            if (name.isEmpty() || path.isEmpty() || !seen.add(name.toLowerCase(Locale.ROOT)))
                continue;
            out.add(new ContainerInfo(name, path, false));
        }

        if (out.isEmpty() && !listed.ok()) {
            throw new IllegalStateException(listed.out == null || listed.out.trim().isEmpty()
                    ? "无法读取 " + CONTAINERS_DIR : listed.out.trim());
        }
        Set<String> running = runningNames();
        if (!running.isEmpty()) {
            for (int i = 0; i < out.size(); i++) {
                ContainerInfo c = out.get(i);
                out.set(i, new ContainerInfo(c.name, c.configPath,
                        running.contains(c.name.toLowerCase(Locale.ROOT))));
            }
        }

        Collections.sort(out, (a, b) -> {
            if (a.running != b.running) return a.running ? -1 : 1;
            int c = String.CASE_INSENSITIVE_ORDER.compare(a.name, b.name);
            return c != 0 ? c : a.name.compareTo(b.name);
        });
        return out;
    }

    /**
     * Host-visible rootfs of a container, or {@code null} when its rootfs is
     * an image that is not mounted (container stopped).  App-installed
     * containers keep a directory rootfs next to {@code container.config};
     * image rootfs are mounted at {@code /mnt/Droidspaces/<name>} while the
     * container runs.
     */
    public static String containerRoot(ContainerInfo c) {
        if (c == null) return null;
        String cfgDir = parentOf(c.configPath);
        String configured = configValue(c.configPath, "rootfs_path");
        if (configured != null) {
            if (!configured.startsWith("/")) configured = cfgDir + "/" + configured;
            java.io.File f = new java.io.File(configured);
            if (f.isDirectory()) return f.getPath();
        }
        java.io.File mounted = new java.io.File("/mnt/Droidspaces/" + c.name);
        if (mounted.isDirectory()) return mounted.getPath();
        java.io.File conventional = new java.io.File(cfgDir, "rootfs");
        if (conventional.isDirectory()) return conventional.getPath();
        return null;
    }

    private static String parentOf(String path) {
        int slash = path == null ? -1 : path.lastIndexOf('/');
        return slash > 0 ? path.substring(0, slash) : "/";
    }

    /** First value of a {@code key=value} config entry (quotes and inline
     *  comments removed). */
    private static String configValue(String configPath, String key) {
        RootShell.Result r = RootShell.run(
                "sed -n 's/^[[:space:]]*" + key + "[[:space:]]*=[[:space:]]*//p' "
                        + RootShell.quote(configPath) + " | head -n 1", 8000);
        if (r.out == null) return null;
        String v = clean(r.out.trim());
        return v.isEmpty() ? null : v;
    }

    private static String clean(String raw) {
        String s = raw == null ? "" : raw.trim();
        int comment = s.indexOf(" #");
        if (comment > 0) s = s.substring(0, comment).trim();
        if (s.length() >= 2) {
            char a = s.charAt(0), b = s.charAt(s.length() - 1);
            if ((a == '"' && b == '"') || (a == '\'' && b == '\''))
                s = s.substring(1, s.length() - 1);
        }
        return s.trim();
    }

    /** Parse {@code show --json}; fall back to the table output. */
    public static Set<String> runningNames() {
        Set<String> out = new HashSet<>();
        RootShell.Result r = RootShell.run(BIN + " show --json", 12000);
        String s = r.out == null ? "" : r.out;
        int open = s.indexOf('{'), close = s.lastIndexOf('}');
        if (open >= 0 && close > open) {
            try {
                JSONObject root = new JSONObject(s.substring(open, close + 1));
                JSONArray arr = root.optJSONArray("running");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null) continue;
                        String n = o.optString("name", "");
                        if (!n.isEmpty()) out.add(n.toLowerCase(Locale.ROOT));
                    }
                    return out;
                }
            } catch (Exception ignored) { }
        }
        // Table fallback: │ Name │ PID │
        for (String line : s.split("\\r?\\n")) {
            if (!line.startsWith("│")) continue;
            String[] parts = line.split("│");
            if (parts.length < 3) continue;
            String name = parts[1].trim();
            String pid = parts[2].trim();
            if (name.isEmpty() || name.equalsIgnoreCase("NAME") || !pid.matches("\\d+"))
                continue;
            out.add(name.toLowerCase(Locale.ROOT));
        }
        return out;
    }

    /** Launch a .desktop app inside a container (best effort, no UI block). */
    public static void launchAppAsync(ContainerInfo c, DesktopApp app) {
        launchAppAsync(c, app, "root");
    }

    public static void launchAppAsync(ContainerInfo c, DesktopApp app, String user) {
        if (c == null || app == null) return;
        IO.execute(() -> {
            if (!c.running) {
                RootShell.run(startCommand(c.configPath), 180000);
            }
            if (!isRoot(user)) {
                // su - (inside droidspaces -u) clears the -E environment.
                // Refresh the container's own profile.d source so the
                // non-root launch command can re-export it after su.
                RootShell.run(syncEnvCommand(c), 15000);
            }
            RootShell.run(launchCommand(c, app, user), 30000);
        });
    }

    /** Command executed inside the container for a .desktop app.  Root gets
     *  the environment directly from droidspaces -E; a non-root launch first
     *  sources the refreshed /run/droidspaces.env because its login su
     *  cleared -E.  No variable assignments are prepended to the command. */
    static String launchScript(DesktopApp app, boolean sourceEnv) {
        if (!sourceEnv) {
            return "nohup sh -lc " + RootShell.quote(app.exec) + " >/dev/null 2>&1 &";
        }
        // dash treats "." as a special builtin: a failed source aborts the
        // whole non-interactive shell, so guard it instead of using "|| true".
        String inner = "if [ -r /run/droidspaces.env ]; then "
                + ". /run/droidspaces.env; fi; exec sh -lc "
                + RootShell.quote(app.exec);
        return "nohup sh -c " + RootShell.quote(inner) + " >/dev/null 2>&1 &";
    }

    /**
     * Full host command that starts a .desktop app.  Droidspaces parses its
     * own options only before the {@code run} subcommand, so {@code -u} and
     * {@code -E} must precede it.
     */
    static String launchCommand(ContainerInfo c, DesktopApp app, String user) {
        String b64 = java.util.Base64.getEncoder().encodeToString(
                launchScript(app, !isRoot(user))
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return BIN + " -n " + RootShell.quote(c.name)
                + userOption(user)
                + " -E " + RootShell.quote(EnvConfig.path())
                + " run -- \"$(echo " + b64 + " | base64 -d)\"";
    }

    /**
     * Rewrite the container's own profile.d environment file from the shared
     * env.conf.  Runs as root (no -u), so it is not affected by the su -
     * environment reset that a non-root launch performs.
     */
    static String syncEnvCommand(ContainerInfo c) {
        String b64 = java.util.Base64.getEncoder().encodeToString(
                EnvConfig.shellExport().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String write = "printf %s " + b64
                + " | base64 -d > /run/droidspaces.env"
                + " && chmod 0755 /run/droidspaces.env";
        return BIN + " -n " + RootShell.quote(c.name)
                + " run -- " + RootShell.quote(write);
    }

    private static boolean isRoot(String user) {
        String target = user == null ? "" : user.trim();
        return target.isEmpty() || "root".equalsIgnoreCase(target);
    }

    /**
     * {@code -u} is only emitted for a non-root user.  Droidspaces implements
     * it with {@code su - <user> -c}, and a login {@code su -} clears the
     * environment parsed from {@code -E}; omitting it for root (the default)
     * keeps the env file effective immediately.
     */
    private static String userOption(String user) {
        return isRoot(user) ? "" : " -u " + RootShell.quote(user.trim());
    }

    /** Interactive container access as the default (root) user. */
    public static String runCommand(String name) {
        return runCommand(name, "root");
    }

    /**
     * Interactive container access.  The environment is loaded by
     * droidspaces' own {@code -E} option from {@link EnvConfig#path()};
     * nothing is appended after {@code run}.
     */
    public static String runCommand(String name, String user) {
        return BIN + " --name=" + RootShell.quote(name)
                + userOption(user)
                + " -E " + RootShell.quote(EnvConfig.path())
                + " run -- bash -lc " + RootShell.quote("exec bash");
    }

    /** A stopped container is started with the same -E env file, so login
     *  shells (including non-root users) get it through profile.d too. */
    public static String startCommand(String configPath) {
        return BIN + " -C " + RootShell.quote(configPath)
                + " -E " + RootShell.quote(EnvConfig.path()) + " start";
    }

    /** The requested stop form: {@code droidspaces --name=<name> stop}. */
    public static String stopCommand(String name) {
        return BIN + " --name=" + RootShell.quote(name) + " stop";
    }

    /**
     * Start a stopped container and wait for it to come up.  Synchronous:
     * call off the UI thread.  {@code start} can return non-zero for an
     * already-running container, so a failed start is confirmed against the
     * daemon's running table before reporting failure.
     */
    public static boolean startContainer(ContainerInfo c) {
        if (c == null) return false;
        RootShell.Result r = RootShell.run(startCommand(c.configPath), 180000);
        if (r.ok()) return true;
        String name = c.name == null ? "" : c.name.toLowerCase(Locale.ROOT);
        return !name.isEmpty() && runningNames().contains(name);
    }

    /** Stop a container.  Synchronous: call off the UI thread. */
    public static boolean stopContainer(ContainerInfo c) {
        if (c == null) return false;
        return RootShell.run(stopCommand(c.name), 60000).ok();
    }

    /**
     * Command line fed to the root shell.  A stopped container is started
     * with its own config first, then the requested run command executes.
     * The run line matches the documented one (after the binary path, which
     * is the absolute path requested for the terminal).
     */
    public static String terminalCommand(ContainerInfo c) {
        return terminalCommand(c, "root");
    }

    public static String terminalCommand(ContainerInfo c, String user) {
        StringBuilder sb = new StringBuilder();
        if (!c.running) {
            sb.append("echo ").append(RootShell.quote(
                    "[anland] 正在启动容器 " + c.name + " ...")).append('\n');
            sb.append(startCommand(c.configPath)).append('\n');
        }
        sb.append("exec ").append(runCommand(c.name, user));
        return sb.toString();
    }
}
