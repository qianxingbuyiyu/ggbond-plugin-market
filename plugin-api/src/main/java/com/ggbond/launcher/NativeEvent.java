package com.ggbond.launcher;

/** Immutable event envelope crossing the JNI boundary. */
public final class NativeEvent {
    private final String name;
    private final String payloadJson;
    private final long createdAtMillis;

    public NativeEvent(String name, String payloadJson) {
        this(name, payloadJson, System.currentTimeMillis());
    }

    NativeEvent(String name, String payloadJson, long createdAtMillis) {
        this.name = name == null ? "" : name;
        this.payloadJson = payloadJson == null ? "{}" : payloadJson;
        this.createdAtMillis = createdAtMillis;
    }

    public String name() {
        return name;
    }

    /** JSON text is kept intact so large payloads are not parsed unless a plugin needs it. */
    public String payloadJson() {
        return payloadJson;
    }

    public long createdAtMillis() {
        return createdAtMillis;
    }
}
