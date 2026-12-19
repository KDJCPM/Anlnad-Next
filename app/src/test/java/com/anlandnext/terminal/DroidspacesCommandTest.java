package com.anlandnext.terminal;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DroidspacesCommandTest {
    private static final String ENV =
            "-E '/data/user/0/com.anlandnext/files/env.conf'";

    @Test public void runCommandUsesEnvFileAndLoginShell() {
        String cmd = Droidspaces.runCommand("Debian");
        assertEquals("/data/local/Droidspaces/bin/droidspaces --name='Debian' "
                + ENV + " run -- bash -lc 'exec bash'", cmd);
        assertFalse(cmd.contains("XDG_RUNTIME_DIR"));
        assertFalse(cmd.contains(" -u "));
    }

    @Test public void runCommandUsesSelectedUserBeforeRun() {
        String cmd = Droidspaces.runCommand("Debian", "alice");
        assertTrue(cmd.startsWith(
                "/data/local/Droidspaces/bin/droidspaces --name='Debian' -u 'alice' "
                        + ENV + " run -- bash -lc "));
        assertTrue(cmd.indexOf(" -u ") < cmd.indexOf(" run "));
        assertTrue(cmd.indexOf(" -E ") < cmd.indexOf(" run "));
    }

    @Test public void stoppedContainerStartsWithEnvFile() {
        ContainerInfo c = new ContainerInfo("Debian",
                "/data/local/Droidspaces/Containers/Debian/container.config", false);
        String cmd = Droidspaces.terminalCommand(c);
        assertTrue(cmd.contains(
                "-C '/data/local/Droidspaces/Containers/Debian/container.config' "
                        + ENV + " start"));
        assertTrue(cmd.contains("--name='Debian' " + ENV + " run -- bash -lc"));
    }

    @Test public void runningContainerSkipsStart() {
        ContainerInfo c = new ContainerInfo("Ubuntu",
                "/data/local/Droidspaces/Containers/Ubuntu/container.config", true);
        String cmd = Droidspaces.terminalCommand(c);
        assertTrue(cmd.startsWith("exec "));
        assertEquals(false, cmd.contains(" start"));
    }

    @Test public void launchCommandUsesEnvFileAndNoInlineVariables() {
        ContainerInfo c = new ContainerInfo("Debian",
                "/data/local/Droidspaces/Containers/Debian/container.config", true);
        DesktopApp app = new DesktopApp("Debian", "firefox", "Firefox",
                "/usr/bin/firefox %u", "", "/x/firefox.desktop");
        String cmd = Droidspaces.launchCommand(c, app, "alice");
        assertTrue(cmd.startsWith(
                "/data/local/Droidspaces/bin/droidspaces -n 'Debian' -u 'alice' "
                        + ENV + " run -- \"$(echo "));
        String b64 = cmd.substring(cmd.indexOf("$(echo ") + 7,
                cmd.indexOf(" | base64 -d)"));
        String script = new String(Base64.getDecoder().decode(b64),
                StandardCharsets.UTF_8);
        String expected = "nohup sh -c " + RootShell.quote(
                "if [ -r /run/droidspaces.env ]; then . /run/droidspaces.env; fi; "
                        + "exec sh -lc " + RootShell.quote(app.exec))
                + " >/dev/null 2>&1 &";
        assertEquals(expected, script);
        assertTrue(script.contains("/run/droidspaces.env"));
        assertFalse(script.contains("nohup env"));
        assertFalse(script.contains("su "));
    }

    @Test public void syncEnvCommandRefreshesContainerProfile() {
        ContainerInfo c = new ContainerInfo("Debian",
                "/data/local/Droidspaces/Containers/Debian/container.config", true);
        String cmd = Droidspaces.syncEnvCommand(c);
        assertTrue(cmd.startsWith(
                "/data/local/Droidspaces/bin/droidspaces -n 'Debian' run -- "));
        assertFalse(cmd.contains(" -u "));
        String b64 = cmd.substring(cmd.indexOf("printf %s ") + 10,
                cmd.indexOf(" | base64 -d"));
        String script = new String(Base64.getDecoder().decode(b64),
                StandardCharsets.UTF_8);
        assertTrue(script.contains("export XDG_RUNTIME_DIR='/run/anland'\n"));
        assertTrue(script.contains("export WAYLAND_DISPLAY='wayland-0'\n"));
    }

    @Test public void rootLaunchOmitsUserOption() {
        ContainerInfo c = new ContainerInfo("Debian",
                "/data/local/Droidspaces/Containers/Debian/container.config", true);
        DesktopApp app = new DesktopApp("Debian", "x", "X",
                "xterm", "", "/x/x.desktop");
        String cmd = Droidspaces.launchCommand(c, app, "root");
        assertTrue(cmd.contains("-n 'Debian' " + ENV + " run --"));
        assertFalse(cmd.contains(" -u "));
    }

    @Test public void stopCommandUsesNameOption() {
        assertEquals("/data/local/Droidspaces/bin/droidspaces --name='Debian' stop",
                Droidspaces.stopCommand("Debian"));
    }

    @Test public void shellQuoteEscapesSingleQuotes() {
        assertEquals("'a'\\''b'", RootShell.quote("a'b"));
    }
}
