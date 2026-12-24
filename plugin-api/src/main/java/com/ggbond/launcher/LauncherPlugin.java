package com.ggbond.launcher;

/** Public Java-only plugin contract. Plugin code runs in the launcher process. */
public interface LauncherPlugin {
    int API_VERSION = 1;

    /** Stable identifier, limited to letters, digits, dot, underscore and dash. */
    String id();

    /** Exact event names to receive; use "*" only when every event is needed. */
    String[] subscriptions();

    /** Invoked on the serial plugin executor, never on the JNI caller thread. */
    void onEvent(NativeEvent event, PluginContext context);
}
