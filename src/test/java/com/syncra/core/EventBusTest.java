package com.syncra.core;

import com.syncra.core.model.Peer;
import com.syncra.core.model.SyncraEvent;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class EventBusTest {

    @Test
    void deliversTypedEventsAndSupportsCatchAllSyncraEventSubscription() {
        EventBus bus = new EventBus();
        List<UUID> offlineIds = new ArrayList<>();
        List<SyncraEvent> allSyncraEvents = new ArrayList<>();

        bus.subscribe(SyncraEvent.PeerOffline.class, e -> offlineIds.add(e.peerId()));
        bus.subscribe(SyncraEvent.class, allSyncraEvents::add);

        UUID id = UUID.randomUUID();
        Peer peer = new Peer(id, "Bob", "192.168.1.10", 45455, Instant.now(), Peer.Status.ONLINE);

        bus.publish(new SyncraEvent.PeerDiscovered(peer));
        bus.publish(new SyncraEvent.PeerOffline(id));

        assertEquals(List.of(id), offlineIds);
        assertEquals(2, allSyncraEvents.size());
        assertInstanceOf(SyncraEvent.PeerDiscovered.class, allSyncraEvents.get(0));
        assertInstanceOf(SyncraEvent.PeerOffline.class, allSyncraEvents.get(1));
    }

    @Test
    void unsubscribeStopsDelivery() {
        EventBus bus = new EventBus();
        AtomicInteger count = new AtomicInteger();

        EventBus.Subscription sub = bus.subscribe(SyncraEvent.PeerOffline.class, e -> count.incrementAndGet());
        bus.publish(new SyncraEvent.PeerOffline(UUID.randomUUID()));
        sub.unsubscribe();
        bus.publish(new SyncraEvent.PeerOffline(UUID.randomUUID()));

        assertEquals(1, count.get());
    }

    @Test
    void failingListenerDoesNotBlockSubsequentListeners() {
        List<Throwable> errors = new ArrayList<>();
        EventBus bus = new EventBus(errors::add);
        AtomicInteger secondCount = new AtomicInteger();

        bus.subscribe(SyncraEvent.PeerOffline.class, e -> {
            throw new IllegalStateException("boom");
        });
        bus.subscribe(SyncraEvent.PeerOffline.class, e -> secondCount.incrementAndGet());

        bus.publish(new SyncraEvent.PeerOffline(UUID.randomUUID()));

        assertEquals(1, errors.size());
        assertEquals(1, secondCount.get());
    }

    @Test
    void handlesConcurrentMultiThreadedPublishSafely() throws InterruptedException {
        EventBus bus = new EventBus();
        int threads = 4;
        int eventsPerThread = 250;
        AtomicInteger received = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(threads);

        bus.subscribe(SyncraEvent.PeerOffline.class, e -> received.incrementAndGet());

        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int t = 0; t < threads; t++) {
                pool.submit(() -> {
                    try {
                        for (int i = 0; i < eventsPerThread; i++) {
                            bus.publish(new SyncraEvent.PeerOffline(UUID.randomUUID()));
                        }
                    } finally {
                        done.countDown();
                    }
                });
            }
            assertTrue(done.await(5, TimeUnit.SECONDS));
        }

        assertEquals(threads * eventsPerThread, received.get());
    }
}
