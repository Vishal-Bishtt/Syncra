package com.syncra.network.discovery;

import com.syncra.config.NetworkConfig;
import com.syncra.core.AppState;
import com.syncra.core.EventBus;
import com.syncra.core.model.Peer;
import com.syncra.core.model.SyncraEvent;
import org.junit.jupiter.api.Test;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class UdpDiscoveryServiceTest {

    private static int findFreeUdpPort() throws Exception {
        try (DatagramSocket ds = new DatagramSocket(0)) {
            return ds.getLocalPort();
        }
    }

    @Test
    void discoversPeerViaHelloAndMarksOfflineOnBye() throws Exception {
        int portA = findFreeUdpPort();
        int portB = findFreeUdpPort();
        InetAddress loopback = InetAddress.getLoopbackAddress();

        UUID idA = UUID.randomUUID();
        UUID idB = UUID.randomUUID();

        NetworkConfig cfgA = new NetworkConfig(idA, "Alice", portA, 45455, Path.of("."));
        NetworkConfig cfgB = new NetworkConfig(idB, "Bob", portB, 45456, Path.of("."));

        AppState stateA = new AppState(new EventBus());
        AppState stateB = new AppState(new EventBus());

        CountDownLatch discoveredB = new CountDownLatch(1);
        CountDownLatch offlineB = new CountDownLatch(1);

        stateA.eventBus().subscribe(SyncraEvent.PeerDiscovered.class, e -> {
            if (e.peer().peerId().equals(idB)) {
                discoveredB.countDown();
            }
        });
        stateA.eventBus().subscribe(SyncraEvent.PeerOffline.class, e -> {
            if (e.peerId().equals(idB)) {
                offlineB.countDown();
            }
        });

        try (UdpDiscoveryService svcA = new UdpDiscoveryService(
                cfgA, stateA, List.of(loopback), portB, 100L, 1_500L);
             UdpDiscoveryService svcB = new UdpDiscoveryService(
                     cfgB, stateB, List.of(loopback), portA, 100L, 1_500L)) {

            svcA.start();
            svcB.start();

            assertTrue(discoveredB.await(3, TimeUnit.SECONDS), "Node A should discover Node B");
            Peer peerB = stateA.getPeer(idB).orElseThrow();
            assertEquals("Bob", peerB.displayName());
            assertEquals(45456, peerB.tcpPort());
            assertEquals(Peer.Status.ONLINE, peerB.status());

            // Closing B sends BYE beacon
            svcB.close();
            assertTrue(offlineB.await(3, TimeUnit.SECONDS), "Node A should mark Node B offline on BYE");
            assertEquals(Peer.Status.OFFLINE, stateA.getPeer(idB).orElseThrow().status());
        }
    }

    @Test
    void evictsSilentPeerAfterTimeoutWithoutBye() throws Exception {
        int portA = findFreeUdpPort();
        int portB = findFreeUdpPort();
        InetAddress loopback = InetAddress.getLoopbackAddress();

        UUID idA = UUID.randomUUID();
        UUID idB = UUID.randomUUID();

        NetworkConfig cfgA = new NetworkConfig(idA, "Alice", portA, 45455, Path.of("."));
        NetworkConfig cfgB = new NetworkConfig(idB, "Bob", portB, 45456, Path.of("."));

        AppState stateA = new AppState(new EventBus());
        AppState stateB = new AppState(new EventBus());

        CountDownLatch discoveredB = new CountDownLatch(1);
        CountDownLatch offlineB = new CountDownLatch(1);

        stateA.eventBus().subscribe(SyncraEvent.PeerDiscovered.class, e -> {
            if (e.peer().peerId().equals(idB)) {
                discoveredB.countDown();
            }
        });
        stateA.eventBus().subscribe(SyncraEvent.PeerOffline.class, e -> {
            if (e.peerId().equals(idB)) {
                offlineB.countDown();
            }
        });

        try (UdpDiscoveryService svcA = new UdpDiscoveryService(
                cfgA, stateA, List.of(loopback), portB, 100L, 400L)) {
            svcA.start();

            // Send a single HELLO from a raw socket without ever sending BYE
            try (DatagramSocket oneShot = new DatagramSocket(portB)) {
                byte[] hello = com.syncra.protocol.DiscoveryBeacon
                        .hello(cfgB.tcpPort(), cfgB.localPeerId(), cfgB.displayName())
                        .encode();
                oneShot.send(new java.net.DatagramPacket(hello, hello.length, loopback, portA));
            }

            assertTrue(discoveredB.await(2, TimeUnit.SECONDS), "Node A should discover one-shot peer");
            assertTrue(offlineB.await(3, TimeUnit.SECONDS), "Node A should evict silent peer after timeout");
            assertEquals(Peer.Status.OFFLINE, stateA.getPeer(idB).orElseThrow().status());
        }
    }
}
