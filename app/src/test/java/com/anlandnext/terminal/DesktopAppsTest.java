package com.anlandnext.terminal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class DesktopAppsTest {
    @Test public void parsesDesktopEntriesAndUserOverride() {
        String dump =
                "=== /usr/share/applications/foo.desktop\n"
                + "[Desktop Entry]\n"
                + "Type=Application\n"
                + "Name=Foo\n"
                + "Name[zh]=Foo 中文\n"
                + "Exec=foo %U\n"
                + "Icon=foo\n"
                + "\n"
                + "=== /usr/share/applications/hidden.desktop\n"
                + "[Desktop Entry]\n"
                + "Type=Application\n"
                + "Name=Hidden\n"
                + "Exec=hidden\n"
                + "NoDisplay=true\n"
                + "\n"
                + "=== /root/.local/share/applications/foo.desktop\n"
                + "[Desktop Entry]\n"
                + "Type=Application\n"
                + "Name=Foo Override\n"
                + "Exec=foo --new %f\n"
                + "Icon=foo-user\n";
        List<DesktopApp> apps = DesktopApps.parse("Debian", dump);
        assertEquals(1, apps.size());
        DesktopApp app = apps.get(0);
        assertEquals("Foo Override", app.name);
        assertEquals("foo --new", app.exec);
        assertEquals("foo-user", app.icon);
        assertEquals("Debian", app.container);
        assertTrue(app.desktopPath.endsWith("/root/.local/share/applications/foo.desktop"));
    }
}
