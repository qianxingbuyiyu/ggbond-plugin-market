package com.ggbond.launcher;

import java.io.File;

/** Narrow action bridge implemented by the launcher and executed by its native engine. */
public interface PluginHostApi {
    File filesDirectory();

    boolean sendCommand(String command);

    boolean sendPacket(int packetId, byte[] payload);

    boolean emitEvent(String name, String payloadJson);

    int engineState();

    /** Transfers ownership of a detached OS file descriptor to the native file worker. */
    long sendFileDescriptor(int fileDescriptor, long fileSize, int packetId);

    boolean cancelFileTransfer(long transferId);

    /** Built-in authenticated NetEase API bridge; returns a JSON result string. */
    String apiCall(String method, String argumentsJson);
}
