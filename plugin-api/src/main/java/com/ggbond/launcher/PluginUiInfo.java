package com.ggbond.launcher;

/** Snapshot consumed by the generic launcher plugin center. */
public final class PluginUiInfo {
    public final String id;
    public final String title;
    public final String summary;
    public final PluginUiDescriptor ui;
    public final boolean uninstallable;

    public PluginUiInfo(String id, String title, String summary, PluginUiDescriptor ui,
                        boolean uninstallable) {
        this.id = id == null ? "" : id;
        this.title = title == null || title.trim().isEmpty() ? this.id : title.trim();
        this.summary = summary == null ? "" : summary.trim();
        this.ui = ui;
        this.uninstallable = uninstallable;
    }
}
