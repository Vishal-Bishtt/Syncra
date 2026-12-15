package com.syncra.core.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable chat message exchanged with a peer.
 */
public record ChatMessage(
        UUID messageId,
        UUID peerId,
        Direction direction,
        String text,
        Instant timestamp,
        DeliveryStatus status
) {
    public enum DeliveryStatus {
        PENDING,
        SENT,
        DELIVERED,
        FAILED
    }

    public ChatMessage {
        Objects.requireNonNull(messageId, "messageId must not be null");
        Objects.requireNonNull(peerId, "peerId must not be null");
        Objects.requireNonNull(direction, "direction must not be null");
        Objects.requireNonNull(text, "text must not be null");
        Objects.requireNonNull(timestamp, "timestamp must not be null");
        Objects.requireNonNull(status, "status must not be null");
    }
}
