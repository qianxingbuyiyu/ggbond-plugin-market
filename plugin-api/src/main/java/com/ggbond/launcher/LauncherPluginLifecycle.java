package com.ggbond.launcher;

/** Optional lifecycle hooks, separated so basic plugins stay small and Java 8 API 23 compatible. */
public interface LauncherPluginLifecycle {
    void onLoad(PluginContext context);

    void onUnload(PluginContext context);
}
