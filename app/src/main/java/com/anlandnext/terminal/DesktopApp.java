package com.anlandnext.terminal;

/** One .desktop application inside a Droidspaces container. */
public final class DesktopApp {
    public final String container;
    public final String id;
    public final String name;
    public final String exec;
    public final String icon;
    public final String desktopPath;

    public DesktopApp(String container, String id, String name, String exec,
                      String icon, String desktopPath) {
        this.container = container;
        this.id = id;
        this.name = name;
        this.exec = exec;
        this.icon = icon == null ? "" : icon;
        this.desktopPath = desktopPath;
    }

    public String iconKey() {
        return container + "|" + icon;
    }
}
