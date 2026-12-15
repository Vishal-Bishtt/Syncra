package com.syncra.ui.components;

import com.syncra.config.NetworkConfig;
import com.syncra.core.model.Peer;
import com.syncra.network.discovery.NetworkInterfaceResolver;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Left sidebar showing local peer identity, manual "Connect by IP" fallback,
 * and the live list of discovered LAN peers.
 */
public final class PeerListPane extends VBox {

    private final ObservableList<Peer> peerItems = FXCollections.observableArrayList();
    private final ListView<Peer> peerListView = new ListView<>(peerItems);
    private final Label discoveryStatusLabel = new Label("UDP Discovery Active");
    private final BiConsumer<String, Integer> onManualConnect;
    private final Consumer<Peer> onPeerSelected;

    public PeerListPane(
            NetworkConfig config,
            int listeningTcpPort,
            Consumer<Peer> onPeerSelected,
            BiConsumer<String, Integer> onManualConnect
    ) {
        this.onPeerSelected = Objects.requireNonNull(onPeerSelected, "onPeerSelected");
        this.onManualConnect = Objects.requireNonNull(onManualConnect, "onManualConnect");

        getStyleClass().add("sidebar");
        setSpacing(12);
        setPrefWidth(290);
        setMinWidth(250);

        VBox identityCard = buildIdentityCard(config, listeningTcpPort);

        HBox headerRow = new HBox(8);
        headerRow.setAlignment(Pos.CENTER_LEFT);
        Label peersHeading = new Label("LAN Peers");
        peersHeading.setStyle("-fx-font-weight: bold; -fx-font-size: 14px;");
        HBox.setHgrow(peersHeading, Priority.ALWAYS);

        Button connectByIpBtn = new Button("Connect by IP...");
        connectByIpBtn.setOnAction(e -> showConnectByIpDialog());
        headerRow.getChildren().addAll(peersHeading, connectByIpBtn);

        peerListView.setPlaceholder(new Label("Listening for peers on LAN..."));
        peerListView.setCellFactory(lv -> new PeerCell());
        peerListView.getSelectionModel().selectedItemProperty().addListener((obs, oldVal, selected) -> {
            if (selected != null) {
                this.onPeerSelected.accept(selected);
            }
        });
        VBox.setVgrow(peerListView, Priority.ALWAYS);

        getChildren().addAll(identityCard, headerRow, peerListView);
    }

    private VBox buildIdentityCard(NetworkConfig config, int listeningTcpPort) {
        VBox card = new VBox(4);
        card.getStyleClass().add("identity-card");

        Label nameLabel = new Label(config.displayName());
        nameLabel.setStyle("-fx-font-weight: bold; -fx-font-size: 15px;");

        List<String> ips = NetworkInterfaceResolver.resolveLocalIpv4Addresses();
        String ipText = ips.isEmpty() ? "127.0.0.1" : String.join(", ", ips);
        Label ipLabel = new Label("IP: " + ipText + "  |  TCP :" + listeningTcpPort);
        ipLabel.getStyleClass().add("muted-label");
        ipLabel.setWrapText(true);

        discoveryStatusLabel.getStyleClass().add("muted-label");
        card.getChildren().addAll(nameLabel, ipLabel, discoveryStatusLabel);
        return card;
    }

    public void setDiscoveryStatusText(String text) {
        discoveryStatusLabel.setText(text);
    }

    /**
     * Replaces the visible peer list sorted by status (Connected -> Online -> Offline)
     * while preserving the currently selected peer.
     */
    public void refreshPeers(Collection<Peer> peers, UUID selectedPeerId) {
        List<Peer> sorted = peers.stream()
                .sorted(Comparator
                        .comparingInt((Peer p) -> statusRank(p.status()))
                        .thenComparing(Peer::displayName, String.CASE_INSENSITIVE_ORDER))
                .toList();

        peerItems.setAll(sorted);
        if (selectedPeerId != null) {
            for (Peer p : sorted) {
                if (p.peerId().equals(selectedPeerId)) {
                    peerListView.getSelectionModel().select(p);
                    break;
                }
            }
        }
    }

    private static int statusRank(Peer.Status status) {
        return switch (status) {
            case CONNECTED -> 0;
            case ONLINE -> 1;
            case OFFLINE -> 2;
        };
    }

    private void showConnectByIpDialog() {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("Connect by IP");
        dialog.setHeaderText("Enter peer IP address and TCP port");

        ButtonType connectBtnType = new ButtonType("Connect", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(connectBtnType, ButtonType.CANCEL);

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setPadding(new Insets(16));

        TextField hostField = new TextField("127.0.0.1");
        hostField.setPromptText("e.g. 192.168.43.12");
        TextField portField = new TextField(String.valueOf(NetworkConfig.DEFAULT_TCP_PORT));
        portField.setPromptText("45455");

        grid.add(new Label("Host / IP:"), 0, 0);
        grid.add(hostField, 1, 0);
        grid.add(new Label("TCP Port:"), 0, 1);
        grid.add(portField, 1, 1);
        dialog.getDialogPane().setContent(grid);

        dialog.showAndWait().ifPresent(result -> {
            if (result == connectBtnType) {
                String host = hostField.getText().trim();
                try {
                    int port = Integer.parseInt(portField.getText().trim());
                    if (!host.isEmpty() && port >= 1 && port <= 65_535) {
                        onManualConnect.accept(host, port);
                    }
                } catch (NumberFormatException ignored) {
                    // Ignore invalid port input
                }
            }
        });
    }

    private static final class PeerCell extends ListCell<Peer> {
        @Override
        protected void updateItem(Peer peer, boolean empty) {
            super.updateItem(peer, empty);
            if (empty || peer == null) {
                setText(null);
                setGraphic(null);
                return;
            }
            Circle dot = new Circle(5);
            String dotClass = switch (peer.status()) {
                case CONNECTED -> "status-dot-connected";
                case ONLINE -> "status-dot-online";
                case OFFLINE -> "status-dot-offline";
            };
            dot.getStyleClass().add(dotClass);

            Label name = new Label(peer.displayName());
            name.setStyle("-fx-font-weight: bold;");

            Label meta = new Label(peer.hostAddress() + ":" + peer.tcpPort() + " • " + peer.status());
            meta.getStyleClass().add("muted-label");

            VBox textBox = new VBox(2, name, meta);
            HBox row = new HBox(10, dot, textBox);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setPadding(new Insets(4, 2, 4, 2));
            setGraphic(row);
        }
    }
}
