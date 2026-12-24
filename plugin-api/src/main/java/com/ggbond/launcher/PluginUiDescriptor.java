package com.ggbond.launcher;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Immutable, host-renderable plugin panel description. */
public final class PluginUiDescriptor {
    public final String title;
    public final String summary;
    public final List<PluginUiAction> actions;

    public PluginUiDescriptor(String title, String summary, List<PluginUiAction> actions) {
        this.title = clean(title);
        this.summary = clean(summary);
        this.actions = Collections.unmodifiableList(new ArrayList<>(
                actions == null ? Collections.emptyList() : actions));
    }

    private static String clean(String value) { return value == null ? "" : value.trim(); }
}
