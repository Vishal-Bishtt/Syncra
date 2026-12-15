package com.syncra.network.transport;

import com.syncra.protocol.Frame;

/**
 * Pluggable callback for handling decrypted application-layer frames (such as Phase 5 file transfers).
 */
@FunctionalInterface
public interface FrameHandler {
    void handle(PeerConnection connection, Frame frame, byte[] plaintext);
}
