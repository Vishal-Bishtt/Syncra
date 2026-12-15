package com.syncra.core.model;

import java.util.UUID;

/**
 * Sealed hierarchy of application events published through {@link com.syncra.core.EventBus}.
 */
public sealed interface SyncraEvent permits
        SyncraEvent.PeerDiscovered,
        SyncraEvent.PeerUpdated,
        SyncraEvent.PeerOffline,
        SyncraEvent.SessionEstablished,
        SyncraEvent.SessionClosed,
        SyncraEvent.MessageReceived,
        SyncraEvent.FileOfferReceived,
        SyncraEvent.FileTransferUpdated,
        SyncraEvent.PacketTraced {

    record PeerDiscovered(Peer peer) implements SyncraEvent {}

    record PeerUpdated(Peer peer) implements SyncraEvent {}

    record PeerOffline(UUID peerId) implements SyncraEvent {}

    record SessionEstablished(UUID peerId, String sasFingerprint) implements SyncraEvent {}

    record SessionClosed(UUID peerId, String reason) implements SyncraEvent {}

    record MessageReceived(ChatMessage message) implements SyncraEvent {}

    record FileOfferReceived(FileTransferSession session) implements SyncraEvent {}

    record FileTransferUpdated(FileTransferSession session) implements SyncraEvent {}

    record PacketTraced(PacketTraceEvent trace) implements SyncraEvent {}
}
