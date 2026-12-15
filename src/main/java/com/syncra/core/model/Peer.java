package com.syncra.core.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable representation of a discovered or connected LAN peer.
 */
public record Peer(
        UUID peerId,
        String displayName,
        String hostAddress,
        int tcpPort,
        Instant lastSeen,
        Status status
) {
    public enum Status {
        ONLINE,
        CONNECTED,
        OFFLINE
    }

    public Peer {
        Objects.requireNonNull(peerId, "peerId must not be null");
        Objects.requireNonNull(displayName, "displayName must not be null");
        Objects.requireNonNull(hostAddress, "hostAddress must not be null");
        Objects.requireNonNull(lastSeen, "lastSeen must not be null");
        Objects.requireNonNull(status, "status must not be null");
    }

    public Peer withStatus(Status newStatus) {
        return new Peer(peerId, displayName, hostAddress, tcpPort, lastSeen, newStatus);
    }

    public Peer withLastSeen(Instant newLastSeen) {
        return new Peer(peerId, displayName, hostAddress, tcpPort, newLastSeen, status);
    }
}
