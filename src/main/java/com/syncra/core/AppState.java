package com.syncra.core;

import com.syncra.core.model.ChatMessage;
import com.syncra.core.model.Direction;
import com.syncra.core.model.FileTransferSession;
import com.syncra.core.model.Peer;
import com.syncra.core.model.SyncraEvent;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe central state store for peers, active chat history, file transfers,
 * and session SAS fingerprints. Emits domain events via {@link EventBus}.
 */
public final class AppState {

    private final EventBus eventBus;
    private final ConcurrentHashMap<UUID, Peer> peers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<ChatMessage>> messagesByPeer =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, FileTransferSession> transfers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, String> sasByPeer = new ConcurrentHashMap<>();

    public AppState(EventBus eventBus) {
        this.eventBus = Objects.requireNonNull(eventBus, "eventBus must not be null");
    }

    public EventBus eventBus() {
        return eventBus;
    }

    /**
     * Inserts or updates a peer. Preserves {@link Peer.Status#CONNECTED} when
     * an incoming discovery heartbeat reports {@link Peer.Status#ONLINE}.
     */
    public void upsertPeer(Peer incoming) {
        Objects.requireNonNull(incoming, "incoming peer must not be null");
        AtomicBoolean isDiscovered = new AtomicBoolean(false);
        AtomicReference<Peer> storedRef = new AtomicReference<>();

        peers.compute(incoming.peerId(), (id, existing) -> {
            if (existing == null || existing.status() == Peer.Status.OFFLINE) {
                isDiscovered.set(true);
            }
            Peer.Status effectiveStatus =
                    (existing != null
                            && existing.status() == Peer.Status.CONNECTED
                            && incoming.status() == Peer.Status.ONLINE)
                    ? Peer.Status.CONNECTED
                    : incoming.status();

            Peer next = new Peer(
                    incoming.peerId(),
                    incoming.displayName(),
                    incoming.hostAddress(),
                    incoming.tcpPort(),
                    incoming.lastSeen(),
                    effectiveStatus
            );
            storedRef.set(next);
            return next;
        });

        Peer stored = storedRef.get();
        if (isDiscovered.get()) {
            eventBus.publish(new SyncraEvent.PeerDiscovered(stored));
        } else {
            eventBus.publish(new SyncraEvent.PeerUpdated(stored));
        }
    }

    /**
     * Marks a peer offline and clears its SAS fingerprint if it was not already offline.
     */
    public void markPeerOffline(UUID peerId) {
        Objects.requireNonNull(peerId, "peerId must not be null");
        AtomicBoolean transitioned = new AtomicBoolean(false);

        peers.computeIfPresent(peerId, (id, existing) -> {
            if (existing.status() == Peer.Status.OFFLINE) {
                return existing;
            }
            transitioned.set(true);
            return existing.withStatus(Peer.Status.OFFLINE);
        });

        if (transitioned.get()) {
            sasByPeer.remove(peerId);
            eventBus.publish(new SyncraEvent.PeerOffline(peerId));
        }
    }

    /**
     * Marks all non-offline peers whose {@code lastSeen} is older than {@code timeoutMs}
     * relative to {@code now} as offline, returning their IDs.
     */
    public List<UUID> evictStalePeers(Instant now, long timeoutMs) {
        Objects.requireNonNull(now, "now must not be null");
        if (timeoutMs < 0) {
            throw new IllegalArgumentException("timeoutMs must be >= 0");
        }
        List<UUID> evicted = new ArrayList<>();
        for (Peer peer : peers.values()) {
            if (peer.status() != Peer.Status.OFFLINE) {
                long ageMs = Duration.between(peer.lastSeen(), now).toMillis();
                if (ageMs > timeoutMs) {
                    markPeerOffline(peer.peerId());
                    evicted.add(peer.peerId());
                }
            }
        }
        return List.copyOf(evicted);
    }

    /**
     * Records an authenticated encrypted session for a peer and stores its 6-digit SAS.
     */
    public void recordSessionEstablished(UUID peerId, String sasFingerprint) {
        Objects.requireNonNull(peerId, "peerId must not be null");
        Objects.requireNonNull(sasFingerprint, "sasFingerprint must not be null");

        sasByPeer.put(peerId, sasFingerprint);
        peers.computeIfPresent(peerId, (id, existing) -> existing.withStatus(Peer.Status.CONNECTED));
        eventBus.publish(new SyncraEvent.SessionEstablished(peerId, sasFingerprint));
    }

    /**
     * Clears the active session for a peer and downgrades {@code CONNECTED} back to {@code ONLINE}.
     */
    public void recordSessionClosed(UUID peerId, String reason) {
        Objects.requireNonNull(peerId, "peerId must not be null");
        Objects.requireNonNull(reason, "reason must not be null");

        sasByPeer.remove(peerId);
        peers.computeIfPresent(peerId, (id, existing) ->
                existing.status() == Peer.Status.CONNECTED
                        ? existing.withStatus(Peer.Status.ONLINE)
                        : existing);
        eventBus.publish(new SyncraEvent.SessionClosed(peerId, reason));
    }

    /**
     * Appends a chat message to the peer's history and publishes {@link SyncraEvent.MessageReceived}
     * for incoming messages.
     */
    public void addMessage(ChatMessage message) {
        Objects.requireNonNull(message, "message must not be null");
        messagesByPeer
                .computeIfAbsent(message.peerId(), k -> new CopyOnWriteArrayList<>())
                .add(message);
        if (message.direction() == Direction.INCOMING) {
            eventBus.publish(new SyncraEvent.MessageReceived(message));
        }
    }

    /**
     * Inserts or updates a file transfer session and publishes the appropriate transfer event.
     */
    public void upsertTransfer(FileTransferSession session) {
        Objects.requireNonNull(session, "session must not be null");
        FileTransferSession previous = transfers.put(session.transferId(), session);
        if (previous == null
                && session.direction() == Direction.INCOMING
                && session.status() == FileTransferSession.Status.OFFERED) {
            eventBus.publish(new SyncraEvent.FileOfferReceived(session));
        } else {
            eventBus.publish(new SyncraEvent.FileTransferUpdated(session));
        }
    }

    public Optional<Peer> getPeer(UUID peerId) {
        Objects.requireNonNull(peerId, "peerId must not be null");
        return Optional.ofNullable(peers.get(peerId));
    }

    public List<Peer> getOnlinePeers() {
        return peers.values().stream()
                .filter(p -> p.status() != Peer.Status.OFFLINE)
                .toList();
    }

    public Collection<Peer> getAllPeers() {
        return List.copyOf(peers.values());
    }

    public List<ChatMessage> getMessages(UUID peerId) {
        Objects.requireNonNull(peerId, "peerId must not be null");
        CopyOnWriteArrayList<ChatMessage> list = messagesByPeer.get(peerId);
        return list == null ? List.of() : List.copyOf(list);
    }

    public Optional<FileTransferSession> getTransfer(UUID transferId) {
        Objects.requireNonNull(transferId, "transferId must not be null");
        return Optional.ofNullable(transfers.get(transferId));
    }

    public List<FileTransferSession> getTransfersForPeer(UUID peerId) {
        Objects.requireNonNull(peerId, "peerId must not be null");
        return transfers.values().stream()
                .filter(t -> t.peerId().equals(peerId))
                .toList();
    }

    public Optional<String> getSas(UUID peerId) {
        Objects.requireNonNull(peerId, "peerId must not be null");
        return Optional.ofNullable(sasByPeer.get(peerId));
    }
}
