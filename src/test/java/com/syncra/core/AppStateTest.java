package com.syncra.core;

import com.syncra.core.model.ChatMessage;
import com.syncra.core.model.Direction;
import com.syncra.core.model.FileTransferSession;
import com.syncra.core.model.Peer;
import com.syncra.core.model.SyncraEvent;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AppStateTest {

    @Test
    void upsertPeerEmitsDiscoveredUpdatedAndRediscoveredEvents() {
        EventBus bus = new EventBus();
        AppState state = new AppState(bus);
        List<SyncraEvent> events = new ArrayList<>();
        bus.subscribe(SyncraEvent.class, events::add);

        UUID id = UUID.randomUUID();
        Instant t1 = Instant.parse("2026-12-15T10:00:00Z");
        Peer p1 = new Peer(id, "Alice", "192.168.1.20", 45455, t1, Peer.Status.ONLINE);

        state.upsertPeer(p1);
        state.upsertPeer(p1.withLastSeen(t1.plusSeconds(3)));
        state.markPeerOffline(id);
        state.upsertPeer(p1.withLastSeen(t1.plusSeconds(15)));

        assertEquals(4, events.size());
        assertInstanceOf(SyncraEvent.PeerDiscovered.class, events.get(0));
        assertInstanceOf(SyncraEvent.PeerUpdated.class, events.get(1));
        assertInstanceOf(SyncraEvent.PeerOffline.class, events.get(2));
        assertInstanceOf(SyncraEvent.PeerDiscovered.class, events.get(3));
    }

    @Test
    void connectedStatusIsPreservedAcrossDiscoveryHeartbeats() {
        EventBus bus = new EventBus();
        AppState state = new AppState(bus);
        UUID id = UUID.randomUUID();
        Instant t1 = Instant.now();

        state.upsertPeer(new Peer(id, "Bob", "192.168.1.30", 45455, t1, Peer.Status.ONLINE));
        state.recordSessionEstablished(id, "482910");

        assertEquals(Peer.Status.CONNECTED, state.getPeer(id).orElseThrow().status());
        assertEquals("482910", state.getSas(id).orElseThrow());

        // Subsequent UDP heartbeat says ONLINE, but CONNECTED must remain
        state.upsertPeer(new Peer(id, "Bob", "192.168.1.30", 45455, t1.plusSeconds(3), Peer.Status.ONLINE));
        assertEquals(Peer.Status.CONNECTED, state.getPeer(id).orElseThrow().status());

        state.recordSessionClosed(id, "Peer disconnected");
        assertEquals(Peer.Status.ONLINE, state.getPeer(id).orElseThrow().status());
        assertTrue(state.getSas(id).isEmpty());
    }

    @Test
    void evictStalePeersMarksTimedOutPeersOffline() {
        EventBus bus = new EventBus();
        AppState state = new AppState(bus);
        Instant base = Instant.parse("2026-12-15T10:00:00Z");

        UUID staleId = UUID.randomUUID();
        UUID freshId = UUID.randomUUID();

        state.upsertPeer(new Peer(staleId, "Stale", "192.168.1.40", 45455, base, Peer.Status.ONLINE));
        state.upsertPeer(new Peer(freshId, "Fresh", "192.168.1.41", 45455, base.plusSeconds(8), Peer.Status.ONLINE));

        List<UUID> evicted = state.evictStalePeers(base.plusSeconds(11), 10_000L);

        assertEquals(List.of(staleId), evicted);
        assertEquals(Peer.Status.OFFLINE, state.getPeer(staleId).orElseThrow().status());
        assertEquals(Peer.Status.ONLINE, state.getPeer(freshId).orElseThrow().status());
        assertEquals(1, state.getOnlinePeers().size());
    }

    @Test
    void messagesAreStoredPerPeerAndReturnUnmodifiableSnapshot() {
        EventBus bus = new EventBus();
        AppState state = new AppState(bus);
        List<SyncraEvent.MessageReceived> received = new ArrayList<>();
        bus.subscribe(SyncraEvent.MessageReceived.class, received::add);

        UUID peerId = UUID.randomUUID();
        ChatMessage out = new ChatMessage(UUID.randomUUID(), peerId, Direction.OUTGOING,
                "Hello", Instant.now(), ChatMessage.DeliveryStatus.SENT);
        ChatMessage in = new ChatMessage(UUID.randomUUID(), peerId, Direction.INCOMING,
                "Hi back", Instant.now(), ChatMessage.DeliveryStatus.DELIVERED);

        state.addMessage(out);
        state.addMessage(in);

        List<ChatMessage> history = state.getMessages(peerId);
        assertEquals(2, history.size());
        assertEquals("Hello", history.get(0).text());
        assertEquals("Hi back", history.get(1).text());
        assertEquals(1, received.size());
        assertThrows(UnsupportedOperationException.class, () -> history.add(out));
    }

    @Test
    void transferEventsAndProgressFractionHandleEdgeCases() {
        EventBus bus = new EventBus();
        AppState state = new AppState(bus);
        List<SyncraEvent> events = new ArrayList<>();
        bus.subscribe(SyncraEvent.class, events::add);

        UUID transferId = UUID.randomUUID();
        UUID peerId = UUID.randomUUID();

        FileTransferSession offer = new FileTransferSession(
                transferId, peerId, Direction.INCOMING, "notes.pdf",
                1000L, 0L, 65536, 1, FileTransferSession.Status.OFFERED, null, null);
        state.upsertTransfer(offer);

        FileTransferSession verified = new FileTransferSession(
                transferId, peerId, Direction.INCOMING, "notes.pdf",
                1000L, 1000L, 65536, 1, FileTransferSession.Status.VERIFIED, "abc123", Path.of("notes.pdf"));
        state.upsertTransfer(verified);

        assertEquals(2, events.size());
        assertInstanceOf(SyncraEvent.FileOfferReceived.class, events.get(0));
        assertInstanceOf(SyncraEvent.FileTransferUpdated.class, events.get(1));
        assertEquals(0.0, offer.progressFraction(), 1e-6);
        assertEquals(1.0, verified.progressFraction(), 1e-6);

        // Zero-byte file edge case
        FileTransferSession emptyOffered = new FileTransferSession(
                UUID.randomUUID(), peerId, Direction.OUTGOING, "empty.txt",
                0L, 0L, 65536, 0, FileTransferSession.Status.OFFERED, null, null);
        FileTransferSession emptyVerified = new FileTransferSession(
                UUID.randomUUID(), peerId, Direction.OUTGOING, "empty.txt",
                0L, 0L, 65536, 0, FileTransferSession.Status.VERIFIED, "e3b0c442", null);
        assertEquals(0.0, emptyOffered.progressFraction(), 1e-6);
        assertEquals(1.0, emptyVerified.progressFraction(), 1e-6);
    }
}
