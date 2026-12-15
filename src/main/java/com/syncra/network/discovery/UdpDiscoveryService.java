package com.syncra.network.discovery;

import com.syncra.config.NetworkConfig;
import com.syncra.core.AppState;
import com.syncra.core.model.Direction;
import com.syncra.core.model.PacketTraceEvent;
import com.syncra.core.model.Peer;
import com.syncra.core.model.SyncraEvent;
import com.syncra.crypto.IntegrityUtil;
import com.syncra.protocol.DiscoveryBeacon;
import com.syncra.protocol.ProtocolException;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Zero-config LAN peer discovery using periodic UDP broadcast beacons ({@code HELLO} / {@code BYE})
 * and a background timeout sweep to mark silent peers offline.
 */
public final class UdpDiscoveryService implements AutoCloseable {

    private static final int RECEIVE_BUFFER_BYTES = 512;

    private final NetworkConfig config;
    private final AppState appState;
    private final List<InetAddress> broadcastTargets;
    private final int targetSendPort;
    private final long heartbeatIntervalMs;
    private final long peerTimeoutMs;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private volatile DatagramSocket socket;
    private ScheduledExecutorService scheduler;
    private Thread listenerThread;

    public UdpDiscoveryService(NetworkConfig config, AppState appState) {
        this(
                config,
                appState,
                NetworkInterfaceResolver.resolveBroadcastAddresses(),
                config.discoveryPort(),
                NetworkConfig.HEARTBEAT_INTERVAL_MS,
                NetworkConfig.PEER_TIMEOUT_MS
        );
    }

    UdpDiscoveryService(
            NetworkConfig config,
            AppState appState,
            List<InetAddress> broadcastTargets,
            int targetSendPort,
            long heartbeatIntervalMs,
            long peerTimeoutMs
    ) {
        this.config = Objects.requireNonNull(config, "config must not be null");
        this.appState = Objects.requireNonNull(appState, "appState must not be null");
        this.broadcastTargets = List.copyOf(Objects.requireNonNull(broadcastTargets, "broadcastTargets"));
        this.targetSendPort = targetSendPort;
        this.heartbeatIntervalMs = heartbeatIntervalMs;
        this.peerTimeoutMs = peerTimeoutMs;
    }

    /**
     * Binds the UDP discovery socket and starts the listener, heartbeat, and eviction tasks.
     */
    public void start() throws SocketException {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        DatagramSocket ds = new DatagramSocket(null);
        ds.setReuseAddress(true);
        ds.setBroadcast(true);
        ds.bind(new InetSocketAddress(config.discoveryPort()));
        this.socket = ds;

        this.listenerThread = new Thread(this::listenLoop, "syncra-udp-listener");
        this.listenerThread.setDaemon(true);
        this.listenerThread.start();

        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "syncra-udp-scheduler");
            t.setDaemon(true);
            return t;
        });

        this.scheduler.scheduleAtFixedRate(
                this::sendHelloSafe, 0L, heartbeatIntervalMs, TimeUnit.MILLISECONDS);

        long sweepMs = Math.max(100L, Math.min(1_000L, peerTimeoutMs / 2));
        this.scheduler.scheduleAtFixedRate(
                () -> appState.evictStalePeers(Instant.now(), peerTimeoutMs),
                sweepMs, sweepMs, TimeUnit.MILLISECONDS);
    }

    public int getBoundPort() {
        DatagramSocket ds = this.socket;
        return ds == null ? -1 : ds.getLocalPort();
    }

    /**
     * Broadcasts a graceful {@code BYE} beacon to all targets.
     */
    public void sendBye() {
        sendBeacon(DiscoveryBeacon.bye(config.tcpPort(), config.localPeerId(), config.displayName()));
    }

    private void sendHelloSafe() {
        if (running.get() && !closed.get()) {
            sendBeacon(DiscoveryBeacon.hello(config.tcpPort(), config.localPeerId(), config.displayName()));
        }
    }

    private void sendBeacon(DiscoveryBeacon beacon) {
        DatagramSocket ds = this.socket;
        if (ds == null || ds.isClosed()) {
            return;
        }
        byte[] payload = beacon.encode();
        for (InetAddress target : broadcastTargets) {
            try {
                DatagramPacket packet = new DatagramPacket(payload, payload.length, target, targetSendPort);
                ds.send(packet);
                appState.eventBus().publish(new SyncraEvent.PacketTraced(new PacketTraceEvent(
                        Instant.now(),
                        Direction.OUTGOING,
                        "UDP",
                        target.getHostAddress() + ":" + targetSendPort,
                        "BEACON_" + beacon.beaconType().name(),
                        payload.length,
                        false,
                        IntegrityUtil.toHexPreview(payload, 16)
                )));
            } catch (IOException ignored) {
                // Best-effort UDP broadcast; transient interface failures should not crash scheduler
            }
        }
    }

    private void listenLoop() {
        byte[] buffer = new byte[RECEIVE_BUFFER_BYTES];
        while (running.get() && !closed.get()) {
            DatagramSocket ds = this.socket;
            if (ds == null || ds.isClosed()) {
                break;
            }
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                ds.receive(packet);
                handlePacket(packet);
            } catch (SocketException ex) {
                // Expected when close() closes the socket
                if (closed.get() || !running.get()) {
                    break;
                }
            } catch (IOException ex) {
                if (closed.get() || !running.get()) {
                    break;
                }
            }
        }
    }

    private void handlePacket(DatagramPacket packet) {
        DiscoveryBeacon beacon;
        try {
            beacon = DiscoveryBeacon.decode(packet.getData(), packet.getOffset(), packet.getLength());
        } catch (ProtocolException ignored) {
            // Drop non-Syncra or malformed UDP traffic silently
            return;
        }

        if (beacon.peerId().equals(config.localPeerId())) {
            return; // Ignore our own broadcast echoes
        }

        String hostAddress = packet.getAddress().getHostAddress();
        appState.eventBus().publish(new SyncraEvent.PacketTraced(new PacketTraceEvent(
                Instant.now(),
                Direction.INCOMING,
                "UDP",
                hostAddress + ":" + packet.getPort(),
                "BEACON_" + beacon.beaconType().name(),
                packet.getLength(),
                false,
                IntegrityUtil.toHexPreview(
                        java.util.Arrays.copyOfRange(
                                packet.getData(), packet.getOffset(), packet.getOffset() + packet.getLength()),
                        16)
        )));

        if (beacon.beaconType() == DiscoveryBeacon.BeaconType.HELLO) {
            appState.upsertPeer(new Peer(
                    beacon.peerId(),
                    beacon.displayName(),
                    hostAddress,
                    beacon.tcpPort(),
                    Instant.now(),
                    Peer.Status.ONLINE
            ));
        } else if (beacon.beaconType() == DiscoveryBeacon.BeaconType.BYE) {
            appState.markPeerOffline(beacon.peerId());
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        running.set(false);
        sendBye();

        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        DatagramSocket ds = this.socket;
        if (ds != null && !ds.isClosed()) {
            ds.close();
        }
        if (listenerThread != null) {
            listenerThread.interrupt();
        }
    }
}
