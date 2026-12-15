package com.syncra.ui;

import com.syncra.config.NetworkConfig;
import com.syncra.core.AppState;
import com.syncra.core.EventBus;
import com.syncra.core.model.ChatMessage;
import com.syncra.core.model.FileTransferSession;
import com.syncra.core.model.Peer;
import com.syncra.core.model.SyncraEvent;
import com.syncra.network.transfer.FileTransferManager;
import com.syncra.network.transport.ConnectionManager;
import com.syncra.ui.components.ChatPane;
import com.syncra.ui.components.PeerListPane;
import com.syncra.ui.components.ThemeToggle;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.control.Label;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.shape.Rectangle;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Coordinates the Swiss Minimalist JavaFX UI with {@link AppState}, {@link ConnectionManager},
 * and {@link FileTransferManager}, marshalling all background events via {@link Platform#runLater(Runnable)}.
 */
public final class MainController {

    private final AppState appState;
    private final ConnectionManager connectionManager;
    private final FileTransferManager fileTransferManager;

    private final BorderPane root = new BorderPane();
    private final Label statusLabel = new Label("OFFLINE LAN · READY");
    private final PeerListPane peerListPane;
    private final ChatPane chatPane;
    private final EventBus.Subscription subscription;

    private final ExecutorService uiActionPool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "syncra-ui-action");
        t.setDaemon(true);
        return t;
    });

    private UUID selectedPeerId;

    public MainController(
            NetworkConfig config,
            AppState appState,
            ConnectionManager connectionManager,
            FileTransferManager fileTransferManager
    ) {
        this.appState = Objects.requireNonNull(appState, "appState");
        this.connectionManager = Objects.requireNonNull(connectionManager, "connectionManager");
        this.fileTransferManager = Objects.requireNonNull(fileTransferManager, "fileTransferManager");

        // Top bar (56px Swiss grid header)
        HBox topBar = new HBox(12);
        topBar.getStyleClass().add("top-bar");
        topBar.setAlignment(Pos.CENTER_LEFT);

        Rectangle brandMark = new Rectangle(8, 8);
        brandMark.getStyleClass().add("brand-mark");

        Label titleLabel = new Label("SYNCRA");
        titleLabel.getStyleClass().add("brand-title");

        Label subtitle = new Label("P2P ENCRYPTED LAN");
        subtitle.getStyleClass().add("section-kicker");

        statusLabel.getStyleClass().add("section-kicker");
        HBox spacer = new HBox();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        ThemeToggle themeToggle = new ThemeToggle(root);
        topBar.getChildren().addAll(brandMark, titleLabel, subtitle, spacer, statusLabel, themeToggle);

        this.peerListPane = new PeerListPane(
                config,
                connectionManager.getListeningPort(),
                this::onPeerSelected,
                this::connectToAddress
        );

        this.chatPane = new ChatPane(
                peer -> connectToAddress(peer.hostAddress(), peer.tcpPort()),
                this::sendMessage,
                this::sendFile,
                this::acceptTransfer,
                this::rejectTransfer
        );

        root.setTop(topBar);
        root.setLeft(peerListPane);
        root.setCenter(chatPane);

        this.subscription = appState.eventBus().subscribe(SyncraEvent.class, this::onEvent);
        refreshAll();
    }

    public Parent getRoot() {
        return root;
    }

    public void setDiscoveryStatus(String text) {
        Platform.runLater(() -> peerListPane.setDiscoveryStatusText(text));
    }

    private void onPeerSelected(Peer peer) {
        this.selectedPeerId = peer.peerId();
        refreshChatPane();
    }

    private void onEvent(SyncraEvent event) {
        if (event instanceof SyncraEvent.PacketTraced) {
            return;
        }
        Platform.runLater(() -> {
            switch (event) {
                case SyncraEvent.PeerDiscovered e -> {
                    if (selectedPeerId == null) {
                        selectedPeerId = e.peer().peerId();
                    }
                    refreshAll();
                }
                case SyncraEvent.PeerUpdated e -> refreshAll();
                case SyncraEvent.PeerOffline e -> refreshAll();
                case SyncraEvent.SessionEstablished e -> {
                    if (selectedPeerId == null) {
                        selectedPeerId = e.peerId();
                    }
                    statusLabel.setText("SESSION ACTIVE · SAS " + e.sasFingerprint());
                    refreshAll();
                }
                case SyncraEvent.SessionClosed e -> {
                    statusLabel.setText("SESSION CLOSED · " + e.reason().toUpperCase());
                    refreshAll();
                }
                case SyncraEvent.MessageReceived e -> {
                    if (e.message().peerId().equals(selectedPeerId)) {
                        refreshChatPane();
                    }
                }
                case SyncraEvent.FileOfferReceived e -> {
                    if (selectedPeerId == null) {
                        selectedPeerId = e.session().peerId();
                    }
                    statusLabel.setText("INCOMING OFFER · " + e.session().fileName());
                    refreshAll();
                }
                case SyncraEvent.FileTransferUpdated e -> {
                    if (e.session().peerId().equals(selectedPeerId)) {
                        refreshChatPane();
                    }
                }
                case SyncraEvent.PacketTraced ignored -> {
                }
            }
        });
    }

    private void refreshAll() {
        peerListPane.refreshPeers(appState.getAllPeers(), selectedPeerId);
        refreshChatPane();
    }

    private void refreshChatPane() {
        if (selectedPeerId == null) {
            chatPane.render(null, null, List.of(), List.of());
            return;
        }
        Peer peer = appState.getPeer(selectedPeerId).orElse(null);
        if (peer == null) {
            chatPane.render(null, null, List.of(), List.of());
            return;
        }
        String sas = appState.getSas(selectedPeerId).orElse(null);
        List<ChatMessage> messages = appState.getMessages(selectedPeerId);
        List<FileTransferSession> transfers = appState.getTransfersForPeer(selectedPeerId);
        chatPane.render(peer, sas, messages, transfers);
    }

    private void connectToAddress(String host, int port) {
        statusLabel.setText("CONNECTING · " + host + ":" + port);
        connectionManager.connectToPeer(host, port)
                .whenComplete((conn, err) -> Platform.runLater(() -> {
                    if (err != null) {
                        Throwable cause = err.getCause() != null ? err.getCause() : err;
                        statusLabel.setText("CONNECT FAILED · " + cause.getMessage());
                    } else {
                        selectedPeerId = conn.getRemotePeerId();
                        refreshAll();
                    }
                }));
    }

    private void sendMessage(Peer peer, String text) {
        uiActionPool.submit(() -> {
            try {
                connectionManager.sendChatMessage(peer.peerId(), text);
                Platform.runLater(this::refreshChatPane);
            } catch (Exception ex) {
                Platform.runLater(() -> statusLabel.setText("SEND FAILED · " + ex.getMessage()));
            }
        });
    }

    private void sendFile(Peer peer, Path file) {
        uiActionPool.submit(() -> {
            try {
                fileTransferManager.offerFile(peer.peerId(), file);
                Platform.runLater(this::refreshChatPane);
            } catch (Exception ex) {
                Platform.runLater(() -> statusLabel.setText("FILE OFFER FAILED · " + ex.getMessage()));
            }
        });
    }

    private void acceptTransfer(UUID transferId) {
        uiActionPool.submit(() -> {
            try {
                fileTransferManager.acceptTransfer(transferId);
            } catch (Exception ex) {
                Platform.runLater(() -> statusLabel.setText("ACCEPT FAILED · " + ex.getMessage()));
            }
        });
    }

    private void rejectTransfer(UUID transferId) {
        uiActionPool.submit(() -> {
            try {
                fileTransferManager.rejectTransfer(transferId);
            } catch (Exception ex) {
                Platform.runLater(() -> statusLabel.setText("REJECT FAILED · " + ex.getMessage()));
            }
        });
    }

    public void shutdown() {
        subscription.unsubscribe();
        uiActionPool.shutdownNow();
    }
}
