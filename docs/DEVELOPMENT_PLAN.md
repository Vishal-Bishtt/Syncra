# Syncra — Phase-by-Phase Development Plan

This plan breaks the implementation of **Syncra** into **6 incremental, testable phases**. Each phase ends with automated unit/integration tests passing 100%, a technical report, an in-depth Computer Networks concept breakdown, and an update to `docs/PRESENTATION_CONTEXT.md`.

---

## Per-Phase Workflow Gate

Every phase follows this strict 5-step loop:
1. **Implement** the phase's classes cleanly with strict layer boundaries.
2. **Test** thoroughly using JUnit 5 (`mvn test`) until **100% of tests pass**.
3. **Report & Explain:** Deliver a **Phase Completion Report** + an **In-Depth Concept Explanation** tying the code to Computer Networks & Security theory.
4. **Update Context:** Update [`PRESENTATION_CONTEXT.md`](file:///d:/Syncra/docs/PRESENTATION_CONTEXT.md) with completed modules, test counts, architecture notes, and viva talking points.
5. **Approval Gate:** Pause for user confirmation before starting the next phase.

---

## Phase 1: Project Scaffold, Configuration & Core Event Bus
**Goal:** Establish a clean Maven + Java 21 + JavaFX 21 + AtlantaFX + JUnit 5 project skeleton and the decoupled `core` & `config` layers.

- **Deliverables:**
  - `pom.xml` (Java 21, JavaFX 21, AtlantaFX 2.0.1, JUnit 5, `javafx-maven-plugin`).
  - `com.syncra.config.NetworkConfig` (ports `45454`/`45455`, 64 KB chunk size, 128 KB max frame payload, 3 s heartbeat, 10 s timeout, `--port` / `--name` overrides).
  - `com.syncra.core.EventBus` (thread-safe pub/sub supporting typed listeners).
  - `com.syncra.core.AppState` (thread-safe peer registry, active chat history, active file transfers).
  - `com.syncra.core.model.*` (`Peer`, `ChatMessage`, `FileTransferSession`, `PacketTraceEvent`, core event records).
- **Unit Tests:**
  - `EventBusTest` (publish/subscribe, multiple listeners, exception isolation, unsubscribe).
  - `AppStateTest` (concurrent peer add/update/timeout eviction, message storage).
  - `NetworkConfigTest` (default values and CLI override parsing).

---

## Phase 2: Custom Application-Layer Binary Protocol & Framing
**Goal:** Build the pure wire-format codec for both UDP discovery beacons and length-prefixed TCP frames.

- **Deliverables:**
  - `com.syncra.protocol.PacketType` (enum of opcodes `0x01`–`0x31` + reserved Phase 2 opcodes).
  - `com.syncra.protocol.Frame` (immutable record: magic, version, type, flags, sequenceNo, payload, plus raw 16-byte header builder for AAD).
  - `com.syncra.protocol.FrameCodec` (binary `encode()` / `decode()` over `DataOutputStream` / `DataInputStream`).
  - `com.syncra.protocol.DiscoveryBeacon` (`HELLO` / `BYE` binary serializer and parser).
- **Unit Tests:**
  - `FrameCodecTest`: round-trip encode/decode, **TCP stream fragmentation** (1-byte-at-a-time `InputStream`), **TCP stream coalescing** (multiple frames back-to-back), invalid magic rejection, oversized payload (>128 KB) rejection, empty payload handling.
  - `DiscoveryBeaconTest`: `HELLO` & `BYE` round-trip, UTF-8 multi-byte display names, max name length enforcement, invalid magic rejection.

---

## Phase 3: End-to-End Cryptography & Integrity Layer
**Goal:** Implement ephemeral X25519 ECDH key exchange, HKDF-SHA256 key derivation, AES-256-GCM authenticated encryption, and streaming SHA-256 verification.

- **Deliverables:**
  - `com.syncra.crypto.KeyExchangeManager` (X25519 key pair generation, `XDH` shared secret, HKDF-SHA256 deriving directional `key_A2B`, `key_B2A`, and 6-digit SAS).
  - `com.syncra.crypto.SessionCipher` (AES-256-GCM encrypt/decrypt with 12-byte counter-based IV and 16-byte frame header as AAD).
  - `com.syncra.crypto.IntegrityUtil` (streaming `SHA-256` file/byte hashing and constant-time digest comparison).
- **Unit Tests:**
  - `KeyExchangeManagerTest`: two peers derive identical `key_A2B`, `key_B2A`, and 6-digit SAS; two separate handshakes produce completely different keys (forward secrecy).
  - `SessionCipherTest`: encrypt/decrypt round-trip, **ciphertext tamper detection**, **AAD header tamper detection** (modifying `Type` or `Sequence No` throws `AEADBadTagException`), directional key isolation, monotonic counter progression.
  - `IntegrityUtilTest`: known SHA-256 test vectors, streaming multi-chunk digest equivalence.

---

## Phase 4: UDP Auto-Discovery & Encrypted TCP Transport
**Goal:** Wire raw `DatagramSocket`, `ServerSocket`, and `Socket` together with the handshake, threaded reader/writer queues, and connection glare tie-breaker.

- **Deliverables:**
  - `com.syncra.network.discovery.NetworkInterfaceResolver` (enumerates active IPv4 NICs and directed broadcast addresses).
  - `com.syncra.network.discovery.UdpDiscoveryService` (3 s `HELLO` broadcast, `BYE` on shutdown, 10 s timeout eviction).
  - `com.syncra.network.transport.TcpServer` (`ServerSocket` accept loop).
  - `com.syncra.network.transport.PeerConnection` (X25519 handshake state machine, reader thread, bounded `BlockingQueue<Frame>` writer thread, encrypted chat send/receive, `PacketTraceEvent` emission).
  - `com.syncra.network.transport.ConnectionManager` (session registry, manual Connect-by-IP, UUID-based simultaneous-connect tie-breaker).
- **Integration Tests (Loopback):**
  - `UdpDiscoveryServiceTest`: two discovery instances on localhost discover each other, emit `PeerDiscoveredEvent`, and emit `PeerOfflineEvent` on `BYE` or timeout.
  - `EncryptedTransportIntegrationTest`: two `ConnectionManager` instances connect over `127.0.0.1`, complete X25519 handshake + `HANDSHAKE_VERIFY`, verify matching 6-digit SAS, exchange encrypted chat messages, and test simultaneous-connect glare resolution.

---

## Phase 5: Chunked File Transfer & SHA-256 Verification
**Goal:** Implement low-memory 64 KB chunked file streaming with accept/reject flow, throttled progress events, `.syncra.part` staging, and end-to-end SHA-256 integrity verification.

- **Deliverables:**
  - `com.syncra.network.transfer.FileSender` (streams 64 KB chunks from disk into bounded outbound queue + incremental SHA-256).
  - `com.syncra.network.transfer.FileReceiver` (accept/reject handling, writes `.syncra.part`, verifies final SHA-256, atomically renames on success or deletes `.part` on mismatch/cancel).
  - Integration with `PeerConnection` for `FILE_OFFER`, `FILE_ACCEPT`, `FILE_REJECT`, `FILE_CHUNK`, `FILE_COMPLETE`, `FILE_VERIFY_RESULT`.
- **Integration Tests (Loopback):**
  - `FileTransferIntegrationTest`:
    - Multi-MB (e.g., 5 MB) binary file transfer over encrypted loopback socket → byte-for-byte equality + `Verified` result.
    - Transfer rejection (`FILE_REJECT`) cleans up cleanly with no `.part` file left behind.
    - Corrupted chunk / tampered hash triggers `CHECKSUM_MISMATCH` and deletes `.part` file.
    - Concurrent chat messages delivered smoothly while a file transfer is in progress.

---

## Phase 6: JavaFX + AtlantaFX Desktop UI & Packaging
**Goal:** Build the polished desktop UI, wire it to `EventBus` / `AppState`, support `--port`/`--name` dual-instance testing, and verify standalone `jpackage` packaging.

- **Deliverables:**
  - `com.syncra.Launcher` & `com.syncra.SyncraApp`
  - `com.syncra.ui.MainController`
  - `com.syncra.ui.components.*`:
    - `PeerListPane` (discovered online peers, manual "Connect by IP" dialog, local identity & port display)
    - `ChatPane` (chat header with 6-digit SAS security badge, encrypted message bubbles, timestamps)
    - `FileTransferCard` (Accept/Reject prompt, throttled progress bar, transfer speed, `Verified ✓` / `Corrupted ✗` badge)
    - `ThemeToggle` (AtlantaFX Primer Light / Primer Dark switch)
  - End-to-end verification: `mvn test`, `mvn javafx:run` dual-instance test, and `jpackage` / `jlink` build verification.
