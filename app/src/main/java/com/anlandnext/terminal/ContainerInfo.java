package com.anlandnext.terminal;

import java.util.Locale;

/** A Droidspaces container discovered from
 *  {@code /data/local/Droidspaces/Containers/<dir>/container.config}. */
public final class ContainerInfo {
    public final String name;
    public final String configPath;
    public final boolean running;

    public ContainerInfo(String name, String configPath, boolean running) {
        this.name = name;
        this.configPath = configPath;
        this.running = running;
    }

    public String statusLabel() {
        return running ? "已启动" : "未启动";
    }

    public String key() {
        return name == null ? "" : name.toLowerCase(Locale.ROOT);
    }

    @Override public String toString() {
        return "ContainerInfo{" + name + ", running=" + running + "}";
    }
}
