package com.ggbond.launcher;

import java.util.Map;

/** Optional UI contract for plugins. The host renders declared fields and dispatches actions. */
public interface LauncherPluginUi {
    PluginUiDescriptor uiDescriptor();

    /** Called on the plugin serial executor. Return a short user-facing result. */
    String performUiAction(String actionId, Map<String, String> values, PluginContext context);

    /** Current asynchronous task/status text; return empty when no status is useful. */
    String uiStatus();
}
