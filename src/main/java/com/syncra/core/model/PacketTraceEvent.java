package com.syncra.core.model;

import java.time.Instant;
import java.util.Objects;

/**
 * Read-only trace record emitted for future Network Inspector visualization.
 */
public record PacketTraceEvent(
        Instant timestamp,
        Direction direction,
        String protocol,
        String peerAddress,
        String packetType,
        int payloadBytes,
        boolean encrypted,
        String hexPreview
) {
    public PacketTraceEvent {
        Objects.requireNonNull(timestamp, "timestamp must not be null");
        Objects.requireNonNull(direction, "direction must not be null");
        Objects.requireNonNull(protocol, "protocol must not be null");
        Objects.requireNonNull(peerAddress, "peerAddress must not be null");
        Objects.requireNonNull(packetType, "packetType must not be null");
    }
}
