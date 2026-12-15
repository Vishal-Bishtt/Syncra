# Syncra — System Architecture Specification

> **Status:** Locked-In Design Specification (v1.0)
> **Project:** Peer-to-Peer (P2P) Encrypted LAN Chat & File Transfer System
> **Target Environment:** 100% Offline Local Area Network (Wi-Fi / Mobile Hotspot), Zero Central Server, Zero Cost

---

## 1. Technology Stack & Tooling

| Component | Choice | Rationale |
| :--- | :--- | :--- |
| **Language** | **Java 21 (LTS)** | `record` types for immutable frames/events, pattern matching `switch` for packet dispatch, `X25519` built-in JCA support, `jpackage`/`jlink` for standalone distribution. |
| **Build Tool** | **Maven 3.9+** | Deterministic handling of JavaFX OS-specific native classifiers (`win`/`mac`/`linux`) via `javafx-maven-plugin` without daemon/cache quirks during live demos. |
| **Networking** | **Raw Java Sockets** (`DatagramSocket`, `ServerSocket`, `Socket`) | Demonstrates Computer Networks fundamentals directly (UDP broadcast, TCP byte-stream framing, socket timeouts, backpressure) with zero high-level networking abstractions. |
| **Cryptography** | **Java Cryptography Architecture (JCA)** (`javax.crypto`, `java.security`) | Built-in `X25519` (`XDH`), `AES/GCM/NoPadding` (256-bit), `HmacSHA256` (for HKDF), and `SHA-256`. Zero external crypto dependencies. |
| **Frontend UI** | **JavaFX 21 + AtlantaFX 2.0.1** | Modern desktop UI with built-in Primer Light / Primer Dark themes. |
| **Testing** | **JUnit 5** | Unit and loopback integration testing for protocol framing, cryptography, discovery, transport, and chunked file transfers. |

---

## 2. Modular Package Structure & Dependency Rules

Strict one-way dependency flow:

```text
ui  ──▶  core  ◀──  network  ──▶  protocol
                        │
                        └──────▶  crypto
```

- **`protocol` & `crypto`**: Pure Java libraries. Zero imports from `java.net.*` or `javafx.*`.
- **`network`**: Uses `protocol`, `crypto`, and `core` (`EventBus`, `AppState`). Zero imports from `javafx.*`.
- **`core`**: Holds `EventBus`, `AppState`, and immutable domain/event models. Zero imports from `javafx.*`.
- **`ui`**: Observes `EventBus` / `AppState` and marshals UI updates onto the JavaFX Application Thread via `Platform.runLater()`.

```text
syncra/
├── pom.xml
├── docs/
│   ├── ARCHITECTURE.md
│   ├── DEVELOPMENT_PLAN.md
│   └── PRESENTATION_CONTEXT.md
└── src/
    ├── main/java/com/syncra/
    │   ├── Launcher.java                  # Plain main() entry point (avoids JavaFX fat-JAR boot error)
    │   ├── SyncraApp.java                 # JavaFX Application, wires services, loads AtlantaFX theme
    │   │
    │   ├── config/
    │   │   └── NetworkConfig.java         # Ports, chunk size (64 KB), timeouts, protocol constants
    │   │
    │   ├── protocol/                      # Pure wire format — zero sockets, zero UI
    │   │   ├── PacketType.java            # 1-byte opcodes (HANDSHAKE, CHAT, FILE_*, PING, etc.)
    │   │   ├── Frame.java                 # Immutable record (header fields + payload bytes)
    │   │   ├── FrameCodec.java            # Binary encode()/decode() over DataOutputStream/DataInputStream
    │   │   └── DiscoveryBeacon.java       # UDP beacon serializer/parser
    │   │
    │   ├── crypto/                        # Pure JCA — zero sockets, zero UI
    │   │   ├── KeyExchangeManager.java    # Ephemeral X25519 ECDH + HKDF-SHA256 key derivation
    │   │   ├── SessionCipher.java         # AES-256-GCM encrypt/decrypt with AAD & directional counters
    │   │   └── IntegrityUtil.java         # Streaming SHA-256 helper & 6-digit SAS fingerprint generator
    │   │
    │   ├── network/                       # Raw DatagramSocket, ServerSocket, Socket
    │   │   ├── discovery/
    │   │   │   ├── NetworkInterfaceResolver.java  # Finds active IPv4 NICs & directed broadcast IPs
    │   │   │   └── UdpDiscoveryService.java       # Periodic HELLO beacons, listener, peer timeout sweep
    │   │   ├── transport/
    │   │   │   ├── TcpServer.java                 # ServerSocket accept loop
    │   │   │   ├── PeerConnection.java            # Single peer TCP lifecycle, handshake, reader/writer
    │   │   │   └── ConnectionManager.java         # Active sessions map + simultaneous-connect tie-breaker
    │   │   └── transfer/
    │   │       ├── FileSender.java                # Streams 64 KB chunks from disk + running SHA-256
    │   │       └── FileReceiver.java              # Writes chunks to .part file + verifies SHA-256
    │   │
    │   ├── core/                          # Application state & decoupled event bus
    │   │   ├── EventBus.java              # Lightweight pub/sub decoupling network from JavaFX
    │   │   ├── AppState.java              # Thread-safe peer registry, message history, transfer states
    │   │   └── model/                     # Peer, ChatMessage, FileTransferSession, PacketTraceEvent
    │   │
    │   └── ui/                            # JavaFX + AtlantaFX views & controllers only
    │       ├── MainController.java
    │       ├── components/                # PeerListPane, ChatPane, FileTransferCard, ThemeToggle
    │       └── inspector/                 # [Future Phase 2] Subscribes to PacketTraceEvent
    │
    └── test/java/com/syncra/              # Mirror package hierarchy for JUnit 5 unit & integration tests
```

---

## 3. Binary Wire Protocol Specification

### 3.1 UDP Discovery Beacon (`UDP Port 45454`)
Filterable in Wireshark with `udp.port == 45454`.

| Offset | Field | Size | Description |
| :--- | :--- | :--- | :--- |
| `0` | `Magic` | 4 B | `0x53 0x59 0x4E 0x43` (`"SYNC"` in ASCII) — drops unrelated LAN traffic |
| `4` | `Version` | 1 B | Protocol version (`0x01`) |
| `5` | `BeaconType` | 1 B | `0x01` = `HELLO`, `0x02` = `BYE` (graceful shutdown) |
| `6` | `TcpPort` | 2 B | Peer's listening TCP port (`uint16`, default `45455`) |
| `8` | `PeerId` | 16 B | Random 128-bit UUID generated per app session |
| `24` | `NameLen` | 1 B | Byte length of UTF-8 display name (`1..64`) |
| `25` | `DisplayName` | `N` B | UTF-8 encoded username |

- **Heartbeat Interval:** Broadcast every **3 seconds**.
- **Peer Timeout:** Marked offline after **10 seconds** without a `HELLO` beacon, or immediately upon receiving `BYE`.

---

### 3.2 TCP Application-Layer Frame (`TCP Port 45455`)
Filterable in Wireshark with `tcp.port == 45455`.
Because TCP is an unframed byte stream, every message is wrapped in a **fixed 16-byte big-endian header**, read deterministically via `DataInputStream.readFully()`.

```text
 0                   1                   2                   3
 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|       Magic (2B: 0x5359)      |  Version (1B) |   Type (1B)   |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|   Flags (1B)  |                 Reserved (3B)                 |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                       Sequence No (4B)                        |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                     Payload Length (4B)                       |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                  Payload (0 .. 131,072 bytes)                 |
|  [Encrypted: 12B Nonce/IV || Ciphertext || 16B GCM Auth Tag]  |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
```

- **`Magic` (`0x5359`):** `"SY"` — immediate stream-sync check.
- **`Version` (`0x01`):** Wire protocol version.
- **`Type` (1 B):** Opcode identifying the message payload.
- **`Flags` (1 B):** Bit `0` (`0x01`) = `ENCRYPTED` (`0` for `HANDSHAKE_INIT` and `HANDSHAKE_ACK`; `1` for `HANDSHAKE_VERIFY` and all post-handshake frames).
- **`Sequence No` (4 B):** Monotonic `uint32` counter per direction.
- **`Payload Length` (4 B):** Hard-capped at **131,072 bytes (128 KB)** to prevent memory exhaustion (`OutOfMemoryError`) from malformed or malicious length prefixes.
- **Header Integrity:** For all encrypted frames, the entire **16-byte header** is passed into AES-GCM as **Associated Authenticated Data (AAD)**. Modifying `Type`, `Flags`, `Sequence No`, or `Payload Length` in transit immediately fails GCM tag verification.

#### Opcode Table (`PacketType`)

| Opcode | Name | Encrypted? | Payload Purpose |
| :--- | :--- | :--- | :--- |
| `0x01` | `HANDSHAKE_INIT` | No | Initiator `PeerId` (16B) + ephemeral X25519 public key |
| `0x02` | `HANDSHAKE_ACK` | No | Responder `PeerId` (16B) + ephemeral X25519 public key |
| `0x03` | `HANDSHAKE_VERIFY` | Yes | Encrypted transcript proof to confirm both peers derived identical keys |
| `0x10` | `CHAT_TEXT` | Yes | UTF-8 chat message (`timestamp` + `messageId` + text) |
| `0x20` | `FILE_OFFER` | Yes | `transferId` (16B), `fileSize` (8B), `chunkSize` (4B), `totalChunks` (4B), `fileName` |
| `0x21` | `FILE_ACCEPT` | Yes | `transferId` (16B) (+ reserved `startChunkIndex` for future resume) |
| `0x22` | `FILE_REJECT` | Yes | `transferId` (16B) |
| `0x23` | `FILE_CHUNK` | Yes | `transferId` (16B) + `chunkIndex` (4B) + up to 65,536 bytes of file data |
| `0x24` | `FILE_COMPLETE` | Yes | `transferId` (16B) + 32-byte SHA-256 digest of complete file |
| `0x25` | `FILE_VERIFY_RESULT` | Yes | `transferId` (16B) + 1-byte status (`0x00` = OK, `0x01` = CHECKSUM_MISMATCH) |
| `0x30` | `PING` | Yes | Keepalive probe |
| `0x31` | `PONG` | Yes | Keepalive response |
| `0x26` | *(Reserved)* | — | Future Phase 2: `FILE_CHUNK_ACK` (resumable transfers) |
| `0x40` | *(Reserved)* | — | Future Phase 2: `GROUP_MSG` (multi-peer chat) |

---

## 4. Cryptography & Handshake Sequence

### 4.1 Ephemeral X25519 ECDH + HKDF-SHA256
1. **Initiator (Peer A)** generates an ephemeral X25519 key pair `(privA, pubA)` and sends `HANDSHAKE_INIT(peerIdA, pubA)`.
2. **Responder (Peer B)** generates an ephemeral X25519 key pair `(privB, pubB)` and replies with `HANDSHAKE_ACK(peerIdB, pubB)`.
3. Both sides compute `sharedSecret = XDH(priv, peerPub)`.
4. Both sides derive session material using **HKDF-SHA256** (`Extract` + `Expand` using `HmacSHA256`):
   - `salt = SHA256(pubA || pubB)` (binds keys to the exact handshake transcript).
   - Output 1: **`key_A2B`** (256-bit AES key, info = `"syncra-a2b"`).
   - Output 2: **`key_B2A`** (256-bit AES key, info = `"syncra-b2a"`).
   - Output 3: **6-digit SAS** (Short Authentication String, info = `"syncra-sas"`), displayed in the UI so users can visually verify no LAN MITM occurred.
5. Both sides exchange `HANDSHAKE_VERIFY` encrypted under their respective directional keys.

### 4.2 AES-256-GCM Session Encryption
- **Cipher:** `AES/GCM/NoPadding`, 256-bit key, 128-bit authentication tag.
- **Directional Keys:** `key_A2B` encrypts A→B traffic; `key_B2A` encrypts B→A traffic. Eliminates cross-direction nonce collisions.
- **Nonce / IV (12 bytes):** `4-byte random session prefix || 8-byte monotonic frame counter`. Guaranteed unique per frame under a session key.
- **AAD:** Raw 16-byte TCP frame header.

### 4.3 File Integrity
- `FileSender` streams the file in 64 KB blocks, updating `MessageDigest.getInstance("SHA-256")` incrementally, and sends the final 32-byte digest in `FILE_COMPLETE`.
- `FileReceiver` writes incoming chunks to `<filename>.syncra.part` while updating its own `SHA-256` digest. Upon `FILE_COMPLETE`, it compares digests with `MessageDigest.isEqual()`:
  - Match → atomically renames `.syncra.part` to `<filename>` and sends `FILE_VERIFY_RESULT(OK)`.
  - Mismatch → deletes `.syncra.part` and sends `FILE_VERIFY_RESULT(CHECKSUM_MISMATCH)`.

---

## 5. Threading, Concurrency & Backpressure

| Thread / Pool | Responsibility | Safety & Backpressure |
| :--- | :--- | :--- |
| **JavaFX Application Thread** | UI rendering & user actions only | Never touches sockets, disk, or crypto. Receives throttled updates via `Platform.runLater()`. |
| **UDP Beacon Scheduler** (`ScheduledExecutorService`, 1 daemon thread) | Broadcasts `HELLO` every 3 s; evicts peers silent >10 s | Thread-safe `ConcurrentHashMap` in `AppState`. |
| **UDP Listener Thread** (1 daemon thread) | Blocks on `DatagramSocket.receive()` | Parses beacon and posts `PeerDiscoveredEvent` / `PeerOfflineEvent`. |
| **TCP Accept Thread** (1 daemon thread) | Blocks on `ServerSocket.accept()` | Hands accepted `Socket` to `ConnectionManager`. |
| **Per-Peer Reader Thread** (1 per active peer) | Blocks on `DataInputStream.readFully()` | Decrypts frame, validates sequence & AAD, dispatches to `EventBus` or `FileReceiver`. |
| **Per-Peer Writer Thread** (1 per active peer) | Drains a bounded `BlockingQueue<Frame>` (**capacity: 64**) | Prevents chat messages from blocking behind file transfers; enforces backpressure. |
| **File Transfer Pool** (`ExecutorService`, 2–4 threads) | Reads 64 KB chunks from disk into outbound queue | `queue.put()` blocks naturally if network is slower than disk → flat ~4 MB RAM usage per transfer. |

**UI Throttling:** Progress events emitted by `FileSender` / `FileReceiver` are throttled to **at most once every 75 ms** (or on completion) so fast LAN transfers (~1,600 chunks/sec at 100 MB/s) never flood `Platform.runLater()`.

---

## 6. Edge Cases & Mitigations

1. **Multi-NIC Windows Broadcast Failure:** Virtual adapters (WSL, Docker, VirtualBox, VPNs) often capture `255.255.255.255`. `NetworkInterfaceResolver` enumerates all active, non-loopback IPv4 interfaces and sends UDP beacons to each interface's **directed broadcast address** (`InterfaceAddress.getBroadcast()`). A manual **"Connect by IP"** dialog is also provided for Wi-Fi networks with AP/Client Isolation.
2. **Simultaneous TCP Connect Race (Glare):** If Peer A and Peer B connect to each other simultaneously, `ConnectionManager` compares `PeerId` UUIDs deterministically: the lexicographically higher `PeerId` keeps its outbound connection, and the duplicate socket is closed cleanly.
3. **JavaFX Fat-JAR Boot Error:** A `Main-Class` extending `javafx.application.Application` fails on launch from shaded JARs. `Launcher.java` (plain `main`) delegates to `SyncraApp.main(args)`.
4. **Single-Machine Dual-Instance Testing:** CLI flags `--port <tcpPort>` and `--name <displayName>` allow running two independent Syncra instances on one laptop during development and pre-viva testing.

---

## 7. Extensibility Hooks (Phase 2 Ready)

- **Network Inspector Tab:** `PeerConnection` and `UdpDiscoveryService` emit read-only `PacketTraceEvent` records (timestamp, direction, opcode, byte count, IV/ciphertext hex preview) to `EventBus`. Adding an inspector tab later only requires a new `ui.inspector` subscriber.
- **Resumable File Transfers:** `FILE_ACCEPT` reserves a `startChunkIndex` slot, and `PacketType` reserves `0x26` (`FILE_CHUNK_ACK`).
- **Group Chat:** `ConnectionManager` can fan out `0x40` (`GROUP_MSG`) across multiple active `PeerConnection` instances without changing framing or crypto.
