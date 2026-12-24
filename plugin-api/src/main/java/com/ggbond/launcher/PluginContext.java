package com.ggbond.launcher;

import java.io.File;

/** Actions available to a Java plugin. Heavy data work is delegated to the native engine. */
public final class PluginContext {
    private final PluginHostApi host;

    PluginContext(PluginHostApi host) {
        if (host == null) throw new IllegalArgumentException("host is required");
        this.host = host;
    }

    /** App-private directory intended for plugin data and native file actions. */
    public File filesDirectory() {
        return host.filesDirectory();
    }

    public boolean sendCommand(String command) {
        return command != null && host.sendCommand(command);
    }

    /** Sends one packet body; native code adds the Bedrock packet ID varint. */
    public boolean sendPacket(int packetId, byte[] payload) {
        return payload != null && host.sendPacket(packetId, payload);
    }

    /** Publishes a JSON event to other Java plugins. */
    public boolean emitEvent(String name, String payloadJson) {
        return name != null && payloadJson != null && host.emitEvent(name, payloadJson);
    }

    public int engineState() {
        return host.engineState();
    }

    /**
     * Starts a native, bounded-memory file transfer from a detached file descriptor.
     * Ownership of fileDescriptor is transferred even when the request is rejected.
     */
    public long sendFileDescriptor(int fileDescriptor, long fileSize, int packetId) {
        return host.sendFileDescriptor(fileDescriptor, fileSize, packetId);
    }

    public boolean cancelFileTransfer(long transferId) {
        return transferId > 0 && host.cancelFileTransfer(transferId);
    }

    /**
     * Calls a built-in NetEase API synchronously. Returns JSON: {"ok":true,"data":...} or
     * {"ok":false,"error":"..."}. Runs on the plugin's serial executor, so call sparingly.
     * Built-in methods: friends.list/multi/search/recommend/requests/add/reply, rental.my/search/
     * rank/update/control/world, mods.search/detail/keywords, lobby.rooms/invite, profile.bag, raw.
     */
    public String apiCall(String method, String argumentsJson) {
        return host.apiCall(method, argumentsJson);
    }
}
