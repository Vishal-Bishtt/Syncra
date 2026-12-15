package com.syncra.network.transfer;

import com.syncra.config.NetworkConfig;
import com.syncra.core.AppState;
import com.syncra.core.EventBus;
import com.syncra.core.model.FileTransferSession;
import com.syncra.core.model.SyncraEvent;
import com.syncra.crypto.IntegrityUtil;
import com.syncra.network.transport.ConnectionManager;
import com.syncra.network.transport.PeerConnection;
import com.syncra.protocol.PacketType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class FileTransferIntegrationTest {

    @Test
    void transfersMultiMegabyteFileWithExactSha256Match(@TempDir Path tempDir) throws Exception {
        Path sourceDir = tempDir.resolve("src");
        Path downloadDir = tempDir.resolve("downloads");
        Files.createDirectories(sourceDir);

        byte[] data = new byte[3 * 1024 * 1024 + 12345]; // ~3.01 MB (49 chunks)
        new Random(42L).nextBytes(data);
        Path sourceFile = sourceDir.resolve("big_dataset.bin");
        Files.write(sourceFile, data);
        String expectedSha = IntegrityUtil.toHex(IntegrityUtil.sha256(sourceFile));

        UUID idA = UUID.randomUUID();
        UUID idB = UUID.randomUUID();
        NetworkConfig cfgA = new NetworkConfig(idA, "Alice", 45454, 45455, tempDir.resolve("dlA"));
        NetworkConfig cfgB = new NetworkConfig(idB, "Bob", 45454, 45456, downloadDir);

        AppState stateA = new AppState(new EventBus());
        AppState stateB = new AppState(new EventBus());

        CountDownLatch offerOnB = new CountDownLatch(1);
        CountDownLatch verifiedOnA = new CountDownLatch(1);
        CountDownLatch verifiedOnB = new CountDownLatch(1);
        AtomicReference<UUID> offerIdRef = new AtomicReference<>();

        stateB.eventBus().subscribe(SyncraEvent.FileOfferReceived.class, e -> {
            offerIdRef.set(e.session().transferId());
            offerOnB.countDown();
        });
        stateA.eventBus().subscribe(SyncraEvent.FileTransferUpdated.class, e -> {
            if (e.session().status() == FileTransferSession.Status.VERIFIED) {
                verifiedOnA.countDown();
            }
        });
        stateB.eventBus().subscribe(SyncraEvent.FileTransferUpdated.class, e -> {
            if (e.session().status() == FileTransferSession.Status.VERIFIED) {
                verifiedOnB.countDown();
            }
        });

        try (ConnectionManager mgrA = new ConnectionManager(cfgA, stateA, 0);
             ConnectionManager mgrB = new ConnectionManager(cfgB, stateB, 0);
             FileTransferManager ftmA = new FileTransferManager(cfgA, stateA, mgrA);
             FileTransferManager ftmB = new FileTransferManager(cfgB, stateB, mgrB)) {

            mgrA.start();
            mgrB.start();
            mgrA.connectToPeer("127.0.0.1", mgrB.getListeningPort()).get(5, TimeUnit.SECONDS);

            FileTransferSession offered = ftmA.offerFile(idB, sourceFile);
            assertTrue(offerOnB.await(5, TimeUnit.SECONDS));
            assertEquals(offered.transferId(), offerIdRef.get());

            ftmB.acceptTransfer(offered.transferId());

            assertTrue(verifiedOnB.await(15, TimeUnit.SECONDS), "Receiver should verify file");
            assertTrue(verifiedOnA.await(15, TimeUnit.SECONDS), "Sender should receive VERIFIED ack");

            FileTransferSession rxSession = stateB.getTransfer(offered.transferId()).orElseThrow();
            assertEquals(expectedSha, rxSession.sha256Hex());
            assertNotNull(rxSession.localPath());
            assertTrue(Files.exists(rxSession.localPath()));
            assertArrayEquals(data, Files.readAllBytes(rxSession.localPath()));

            try (var files = Files.list(downloadDir)) {
                assertFalse(files.anyMatch(p -> p.getFileName().toString().endsWith(".syncra.part")));
            }
        }
    }

    @Test
    void transfersEmptyZeroByteFileCleanly(@TempDir Path tempDir) throws Exception {
        Path sourceFile = tempDir.resolve("empty.txt");
        Files.write(sourceFile, new byte[0]);
        Path downloadDir = tempDir.resolve("downloads");

        UUID idA = UUID.randomUUID();
        UUID idB = UUID.randomUUID();
        NetworkConfig cfgA = new NetworkConfig(idA, "Alice", 45454, 45455, tempDir.resolve("dlA"));
        NetworkConfig cfgB = new NetworkConfig(idB, "Bob", 45454, 45456, downloadDir);

        AppState stateA = new AppState(new EventBus());
        AppState stateB = new AppState(new EventBus());

        CountDownLatch offerOnB = new CountDownLatch(1);
        CountDownLatch verifiedOnA = new CountDownLatch(1);
        CountDownLatch verifiedOnB = new CountDownLatch(1);

        stateB.eventBus().subscribe(SyncraEvent.FileOfferReceived.class, e -> offerOnB.countDown());
        stateA.eventBus().subscribe(SyncraEvent.FileTransferUpdated.class, e -> {
            if (e.session().status() == FileTransferSession.Status.VERIFIED) verifiedOnA.countDown();
        });
        stateB.eventBus().subscribe(SyncraEvent.FileTransferUpdated.class, e -> {
            if (e.session().status() == FileTransferSession.Status.VERIFIED) verifiedOnB.countDown();
        });

        try (ConnectionManager mgrA = new ConnectionManager(cfgA, stateA, 0);
             ConnectionManager mgrB = new ConnectionManager(cfgB, stateB, 0);
             FileTransferManager ftmA = new FileTransferManager(cfgA, stateA, mgrA);
             FileTransferManager ftmB = new FileTransferManager(cfgB, stateB, mgrB)) {

            mgrA.start();
            mgrB.start();
            mgrA.connectToPeer("127.0.0.1", mgrB.getListeningPort()).get(5, TimeUnit.SECONDS);

            FileTransferSession offered = ftmA.offerFile(idB, sourceFile);
            assertTrue(offerOnB.await(5, TimeUnit.SECONDS));
            ftmB.acceptTransfer(offered.transferId());

            assertTrue(verifiedOnB.await(5, TimeUnit.SECONDS));
            assertTrue(verifiedOnA.await(5, TimeUnit.SECONDS));

            FileTransferSession rx = stateB.getTransfer(offered.transferId()).orElseThrow();
            assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", rx.sha256Hex());
            assertEquals(0L, Files.size(rx.localPath()));
        }
    }

    @Test
    void rejectedTransferCleansUpWithoutPartFiles(@TempDir Path tempDir) throws Exception {
        Path sourceFile = tempDir.resolve("secret.pdf");
        Files.writeString(sourceFile, "PDF-content");
        Path downloadDir = tempDir.resolve("downloads");

        UUID idA = UUID.randomUUID();
        UUID idB = UUID.randomUUID();
        NetworkConfig cfgA = new NetworkConfig(idA, "Alice", 45454, 45455, tempDir.resolve("dlA"));
        NetworkConfig cfgB = new NetworkConfig(idB, "Bob", 45454, 45456, downloadDir);

        AppState stateA = new AppState(new EventBus());
        AppState stateB = new AppState(new EventBus());

        CountDownLatch offerOnB = new CountDownLatch(1);
        CountDownLatch rejectedOnA = new CountDownLatch(1);
        stateB.eventBus().subscribe(SyncraEvent.FileOfferReceived.class, e -> offerOnB.countDown());
        stateA.eventBus().subscribe(SyncraEvent.FileTransferUpdated.class, e -> {
            if (e.session().status() == FileTransferSession.Status.REJECTED) rejectedOnA.countDown();
        });

        try (ConnectionManager mgrA = new ConnectionManager(cfgA, stateA, 0);
             ConnectionManager mgrB = new ConnectionManager(cfgB, stateB, 0);
             FileTransferManager ftmA = new FileTransferManager(cfgA, stateA, mgrA);
             FileTransferManager ftmB = new FileTransferManager(cfgB, stateB, mgrB)) {

            mgrA.start();
            mgrB.start();
            mgrA.connectToPeer("127.0.0.1", mgrB.getListeningPort()).get(5, TimeUnit.SECONDS);

            FileTransferSession offered = ftmA.offerFile(idB, sourceFile);
            assertTrue(offerOnB.await(5, TimeUnit.SECONDS));

            ftmB.rejectTransfer(offered.transferId());
            assertTrue(rejectedOnA.await(5, TimeUnit.SECONDS));
            assertEquals(FileTransferSession.Status.REJECTED,
                    stateB.getTransfer(offered.transferId()).orElseThrow().status());
            assertFalse(Files.exists(downloadDir));
        }
    }

    @Test
    void corruptedChecksumDetectedAndPartFileDeleted(@TempDir Path tempDir) throws Exception {
        Path downloadDir = tempDir.resolve("downloads");

        UUID idA = UUID.randomUUID();
        UUID idB = UUID.randomUUID();
        NetworkConfig cfgA = new NetworkConfig(idA, "Alice", 45454, 45455, tempDir.resolve("dlA"));
        NetworkConfig cfgB = new NetworkConfig(idB, "Bob", 45454, 45456, downloadDir);

        AppState stateA = new AppState(new EventBus());
        AppState stateB = new AppState(new EventBus());

        CountDownLatch offerOnB = new CountDownLatch(1);
        CountDownLatch acceptOnA = new CountDownLatch(1);
        CountDownLatch corruptedOnB = new CountDownLatch(1);

        stateB.eventBus().subscribe(SyncraEvent.FileOfferReceived.class, e -> offerOnB.countDown());
        stateB.eventBus().subscribe(SyncraEvent.FileTransferUpdated.class, e -> {
            if (e.session().status() == FileTransferSession.Status.CORRUPTED) corruptedOnB.countDown();
        });

        try (ConnectionManager mgrA = new ConnectionManager(cfgA, stateA, 0);
             ConnectionManager mgrB = new ConnectionManager(cfgB, stateB, 0);
             FileTransferManager ftmB = new FileTransferManager(cfgB, stateB, mgrB)) {

            mgrA.setFileFrameHandler((conn, frame, plaintext) -> {
                if (frame.type() == PacketType.FILE_ACCEPT) acceptOnA.countDown();
            });

            mgrA.start();
            mgrB.start();
            PeerConnection connA = mgrA.connectToPeer("127.0.0.1", mgrB.getListeningPort())
                    .get(5, TimeUnit.SECONDS);

            UUID transferId = UUID.randomUUID();
            byte[] payload = "Valid chunk data".getBytes();
            connA.sendEncrypted(PacketType.FILE_OFFER, FileProtocolCodec.encodeOffer(
                    new FileProtocolCodec.FileOffer(transferId, payload.length, 65536, 1, "tampered.bin")));

            assertTrue(offerOnB.await(5, TimeUnit.SECONDS));
            ftmB.acceptTransfer(transferId);
            assertTrue(acceptOnA.await(5, TimeUnit.SECONDS));

            connA.sendEncrypted(PacketType.FILE_CHUNK,
                    FileProtocolCodec.encodeChunk(transferId, 0, payload, payload.length));
            // Send wrong SHA-256 digest
            byte[] wrongDigest = new byte[32];
            wrongDigest[0] = (byte) 0xFF;
            connA.sendEncrypted(PacketType.FILE_COMPLETE,
                    FileProtocolCodec.encodeComplete(transferId, wrongDigest));

            assertTrue(corruptedOnB.await(5, TimeUnit.SECONDS));
            FileTransferSession rx = stateB.getTransfer(transferId).orElseThrow();
            assertEquals(FileTransferSession.Status.CORRUPTED, rx.status());
            assertNull(rx.localPath());
            assertFalse(Files.exists(downloadDir.resolve("tampered.bin")));
            try (var files = Files.list(downloadDir)) {
                assertEquals(0, files.count());
            }
        }
    }

    @Test
    void chatMessagesDeliverSmoothlyDuringActiveFileTransfer(@TempDir Path tempDir) throws Exception {
        byte[] data = new byte[4 * 1024 * 1024]; // 4 MB
        new Random(99L).nextBytes(data);
        Path sourceFile = tempDir.resolve("concurrent.bin");
        Files.write(sourceFile, data);

        UUID idA = UUID.randomUUID();
        UUID idB = UUID.randomUUID();
        NetworkConfig cfgA = new NetworkConfig(idA, "Alice", 45454, 45455, tempDir.resolve("dlA"));
        NetworkConfig cfgB = new NetworkConfig(idB, "Bob", 45454, 45456, tempDir.resolve("dlB"));

        AppState stateA = new AppState(new EventBus());
        AppState stateB = new AppState(new EventBus());

        CountDownLatch offerOnB = new CountDownLatch(1);
        CountDownLatch verifiedOnB = new CountDownLatch(1);
        CountDownLatch chatOnB = new CountDownLatch(3);

        stateB.eventBus().subscribe(SyncraEvent.FileOfferReceived.class, e -> offerOnB.countDown());
        stateB.eventBus().subscribe(SyncraEvent.FileTransferUpdated.class, e -> {
            if (e.session().status() == FileTransferSession.Status.VERIFIED) verifiedOnB.countDown();
        });
        stateB.eventBus().subscribe(SyncraEvent.MessageReceived.class, e -> chatOnB.countDown());

        try (ConnectionManager mgrA = new ConnectionManager(cfgA, stateA, 0);
             ConnectionManager mgrB = new ConnectionManager(cfgB, stateB, 0);
             FileTransferManager ftmA = new FileTransferManager(cfgA, stateA, mgrA);
             FileTransferManager ftmB = new FileTransferManager(cfgB, stateB, mgrB)) {

            mgrA.start();
            mgrB.start();
            mgrA.connectToPeer("127.0.0.1", mgrB.getListeningPort()).get(5, TimeUnit.SECONDS);

            FileTransferSession offered = ftmA.offerFile(idB, sourceFile);
            assertTrue(offerOnB.await(5, TimeUnit.SECONDS));
            ftmB.acceptTransfer(offered.transferId());

            mgrA.sendChatMessage(idB, "Chat 1 during transfer");
            mgrA.sendChatMessage(idB, "Chat 2 during transfer");
            mgrA.sendChatMessage(idB, "Chat 3 during transfer");

            assertTrue(chatOnB.await(5, TimeUnit.SECONDS));
            assertTrue(verifiedOnB.await(15, TimeUnit.SECONDS));
            assertEquals(3, stateB.getMessages(idA).size());
        }
    }
}
