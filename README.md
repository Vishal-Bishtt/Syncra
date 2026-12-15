# Syncra

**Peer-to-Peer (P2P) Encrypted LAN Chat & File Transfer System** built in Java 21 with raw sockets (`DatagramSocket`, `ServerSocket`, `Socket`), Java Cryptography Architecture (JCA), and JavaFX 21 + AtlantaFX.

Syncra runs **100% offline** over local Wi-Fi or a mobile hotspot with **zero central server** and **zero cost**. Every core protocol and cryptographic mechanism is designed to be cleanly inspectable in Wireshark.

---

## Key Features

- **Zero-Config LAN Peer Discovery (`UDP 45454`):** Periodic `"SYNC"` `HELLO` beacons (3 s interval, 10 s timeout, graceful `BYE` on exit) sent to directed IPv4 subnet broadcast addresses, plus a **Connect by IP...** fallback for restricted networks.
- **Custom Application-Layer TCP Framing (`TCP 45455`):** Fixed 16-byte big-endian header (`Magic`, `Version`, `Type`, `Flags`, `Sequence No`, `Payload Length` capped at 128 KB) to eliminate TCP fragmentation and coalescing ambiguity.
- **End-to-End Encryption & Forward Secrecy:** Ephemeral **X25519 ECDH** handshake + **RFC 5869 HKDF-SHA256** deriving directional 256-bit **AES-256-GCM** keys (`key_A2B`, `key_B2A`) and a **6-digit SAS** fingerprint for visual MITM verification. The 16-byte frame header is bound as AES-GCM Associated Authenticated Data (AAD).
- **Chunked File Transfer & SHA-256 Integrity:** Streams files in 64 KB chunks with bounded `ArrayBlockingQueue(64)` backpressure, `.syncra.part` staging, atomic commit on SHA-256 match, and automatic `.part` cleanup on corruption or rejection.
- **Modern Desktop UI:** JavaFX 21 + AtlantaFX **Primer Dark / Primer Light** theme toggle, live peer sidebar, encrypted chat bubbles, and interactive file transfer cards.

---

## Architecture

```mermaid
flowchart TB
    subgraph UI["UI Layer (JavaFX 21 + AtlantaFX)"]
        PL["PeerListPane & Connect-by-IP"]
        CP["ChatPane + 6-Digit SAS Badge"]
        FT["FileTransferCard (Progress & SHA-256 Badge)"]
    end

    subgraph Core["Core Layer (Decoupled State & Events)"]
        EB["EventBus (Pub/Sub)"]
        AS["AppState (Peers, Messages, Transfers)"]
    end

    subgraph Network["Network Layer (Raw Java Sockets)"]
        UDP["UdpDiscoveryService (DatagramSocket :45454)"]
        TCP["TcpServer & PeerConnection (Socket :45455)"]
        FTR["FileSender / FileReceiver (64 KB Chunks)"]
    end

    subgraph WireCrypto["Protocol & Crypto Layers (Pure Java)"]
        PC["FrameCodec & DiscoveryBeacon"]
        KEX["KeyExchangeManager (X25519 + HKDF-SHA256)"]
        AES["SessionCipher (AES-256-GCM + AAD)"]
        SHA["IntegrityUtil (Streaming SHA-256)"]
    end

    UI <-->|"Platform.runLater() / Actions"| Core
    Core <-->|"Events & State"| Network
    Network --> PC
    Network --> KEX
    Network --> AES
    Network --> SHA
```

### Package Structure

```text
src/main/java/com/syncra/
├── Launcher.java                  # Plain main() wrapper for standalone/JAR launches
├── SyncraApp.java                 # JavaFX Application entry point
├── config/                        # NetworkConfig & CLI flag parsing
├── core/                          # EventBus, AppState & immutable domain/event models
├── protocol/                      # Frame, FrameCodec, PacketType, DiscoveryBeacon
├── crypto/                        # KeyExchangeManager, SessionCipher, IntegrityUtil
├── network/
│   ├── discovery/                 # NetworkInterfaceResolver, UdpDiscoveryService
│   ├── transport/                 # TcpServer, PeerConnection, ConnectionManager
│   └── transfer/                  # FileProtocolCodec, FileSender, FileReceiver, FileTransferManager
└── ui/                            # MainController & AtlantaFX components
```

---

## Quick Start

### Prerequisites
- **JDK 21** (LTS)
- **Maven 3.9+**

### Run All Unit & Integration Tests
```powershell
mvn test
```
Runs 42 JUnit 5 unit and loopback integration tests covering framing, X25519/HKDF/AES-GCM cryptography, UDP discovery, glare tie-breaking, and multi-MB chunked file transfers.

### Run in Development Mode
```powershell
mvn javafx:run
```

### Dual-Instance Local Testing (Same PC)
Use the included batch launchers or pass `--port` / `--name`:
- Double-click `Syncra.bat` (TCP `45455`)
- Double-click `Syncra-Peer2.bat` (TCP `45456`, `--name Peer2`)
- In **Peer2**, click **Connect by IP...** → `127.0.0.1` : `45455`.

### Build Standalone Portable Windows App (`Syncra.exe`)
```powershell
powershell -ExecutionPolicy Bypass -File build-launcher.ps1
```
Outputs a self-contained app-image at `dist\Syncra\Syncra.exe` that can be copied to any Windows PC via USB with no JDK or Maven installation required.

---

## Wireshark Verification Guide

| Traffic Type | Wireshark Filter | What to Inspect |
| :--- | :--- | :--- |
| **Peer Discovery** | `udp.port == 45454` | `53 59 4E 43` (`"SYNC"`) magic bytes, `HELLO`/`BYE` beacon type, TCP port, UUID, display name |
| **ECDH Handshake** | `tcp.port == 45455` | `Type=0x01` (`HANDSHAKE_INIT`) & `0x02` (`HANDSHAKE_ACK`) carrying ephemeral X25519 public keys |
| **Encrypted Chat & Files** | `tcp.port == 45455` | 16-byte header (`0x53 0x59 ...`) followed by unreadable AES-256-GCM ciphertext + 16-byte auth tag |

---

## Documentation
- [System Architecture Specification](docs/ARCHITECTURE.md)
- [Phase-by-Phase Development Plan](docs/DEVELOPMENT_PLAN.md)
