package com.syncra.network.transport;

import com.syncra.config.NetworkConfig;
import com.syncra.core.AppState;
import com.syncra.core.EventBus;
import com.syncra.core.model.ChatMessage;
import com.syncra.core.model.Peer;
import com.syncra.core.model.SyncraEvent;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class EncryptedTransportIntegrationTest {

    @Test
    void fullX25519HandshakeMatchingSasAndEncryptedChatOverLoopback() throws Exception {
        UUID idA = UUID.randomUUID();
        UUID idB = UUID.randomUUID();

        NetworkConfig cfgA = new NetworkConfig(idA, "Alice", 45454, 45455, Path.of("."));
        NetworkConfig cfgB = new NetworkConfig(idB, "Bob", 45454, 45456, Path.of("."));

        AppState stateA = new AppState(new EventBus());
        AppState stateB = new AppState(new EventBus());

        CountDownLatch sessionOnB = new CountDownLatch(1);
        CountDownLatch msgOnB = new CountDownLatch(1);
        CountDownLatch msgOnA = new CountDownLatch(1);
        CountDownLatch closedOnA = new CountDownLatch(1);

        List<SyncraEvent.PacketTraced> tracesOnA = new CopyOnWriteArrayList<>();
        stateA.eventBus().subscribe(SyncraEvent.PacketTraced.class, tracesOnA::add);

        stateB.eventBus().subscribe(SyncraEvent.SessionEstablished.class, e -> sessionOnB.countDown());
        stateB.eventBus().subscribe(SyncraEvent.MessageReceived.class, e -> msgOnB.countDown());
        stateA.eventBus().subscribe(SyncraEvent.MessageReceived.class, e -> msgOnA.countDown());
        stateA.eventBus().subscribe(SyncraEvent.SessionClosed.class, e -> closedOnA.countDown());

        try (ConnectionManager mgrA = new ConnectionManager(cfgA, stateA, 0);
             ConnectionManager mgrB = new ConnectionManager(cfgB, stateB, 0)) {

            mgrA.start();
            mgrB.start();

            PeerConnection connA = mgrA.connectToPeer("127.0.0.1", mgrB.getListeningPort())
                    .get(5, TimeUnit.SECONDS);
            assertTrue(sessionOnB.await(5, TimeUnit.SECONDS));

            String sasA = stateA.getSas(idB).orElseThrow();
            String sasB = stateB.getSas(idA).orElseThrow();
            assertEquals(sasA, sasB);
            assertTrue(sasA.matches("\\d{6}"));
            assertEquals(Peer.Status.CONNECTED, stateA.getPeer(idB).orElseThrow().status());

            mgrA.sendChatMessage(idB, "Hello Bob, encrypted!");
            assertTrue(msgOnB.await(5, TimeUnit.SECONDS));
            List<ChatMessage> bobMsgs = stateB.getMessages(idA);
            assertEquals(1, bobMsgs.size());
            assertEquals("Hello Bob, encrypted!", bobMsgs.get(0).text());

            mgrB.sendChatMessage(idA, "Hi Alice, verified!");
            assertTrue(msgOnA.await(5, TimeUnit.SECONDS));
            List<ChatMessage> aliceMsgs = stateA.getMessages(idB);
            assertEquals(2, aliceMsgs.size());
            assertEquals("Hi Alice, verified!", aliceMsgs.get(1).text());

            assertTrue(tracesOnA.stream().anyMatch(t -> t.trace().packetType().equals("HANDSHAKE_INIT") && !t.trace().encrypted()));
            assertTrue(tracesOnA.stream().anyMatch(t -> t.trace().packetType().equals("CHAT_TEXT") && t.trace().encrypted()));

            // Clean disconnect
            mgrB.close();
            assertTrue(closedOnA.await(5, TimeUnit.SECONDS));
            assertTrue(stateA.getSas(idB).isEmpty());
            assertTrue(connA.isClosed());
        }
    }

    @Test
    void simultaneousConnectGlareResolvesDeterministicallyToSingleSession() throws Exception {
        UUID idA = UUID.randomUUID();
        UUID idB = UUID.randomUUID();

        NetworkConfig cfgA = new NetworkConfig(idA, "Alice", 45454, 45455, Path.of("."));
        NetworkConfig cfgB = new NetworkConfig(idB, "Bob", 45454, 45456, Path.of("."));

        AppState stateA = new AppState(new EventBus());
        AppState stateB = new AppState(new EventBus());

        CountDownLatch msgOnB = new CountDownLatch(1);
        CountDownLatch msgOnA = new CountDownLatch(1);
        stateB.eventBus().subscribe(SyncraEvent.MessageReceived.class, e -> msgOnB.countDown());
        stateA.eventBus().subscribe(SyncraEvent.MessageReceived.class, e -> msgOnA.countDown());

        try (ConnectionManager mgrA = new ConnectionManager(cfgA, stateA, 0);
             ConnectionManager mgrB = new ConnectionManager(cfgB, stateB, 0)) {

            mgrA.start();
            mgrB.start();

            CompletableFuture<PeerConnection> fA = mgrA.connectToPeer("127.0.0.1", mgrB.getListeningPort());
            CompletableFuture<PeerConnection> fB = mgrB.connectToPeer("127.0.0.1", mgrA.getListeningPort());

            CompletableFuture.allOf(fA, fB).get(5, TimeUnit.SECONDS);

            // Allow glare tie-breaker cleanup to settle
            Thread.sleep(100);

            assertEquals(stateA.getSas(idB).orElseThrow(), stateB.getSas(idA).orElseThrow());

            mgrA.sendChatMessage(idB, "Glare-safe A->B");
            mgrB.sendChatMessage(idA, "Glare-safe B->A");

            assertTrue(msgOnB.await(5, TimeUnit.SECONDS));
            assertTrue(msgOnA.await(5, TimeUnit.SECONDS));
            assertTrue(stateB.getMessages(idA).stream()
                    .anyMatch(m -> m.direction() == com.syncra.core.model.Direction.INCOMING
                            && m.text().equals("Glare-safe A->B")));
            assertTrue(stateA.getMessages(idB).stream()
                    .anyMatch(m -> m.direction() == com.syncra.core.model.Direction.INCOMING
                            && m.text().equals("Glare-safe B->A")));
        }
    }
}
