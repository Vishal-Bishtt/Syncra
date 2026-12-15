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
import javafx.scene.shape.Rectangle;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Swiss-grid left sidebar showing local node metadata, manual IP connection,
 * and the hairline-divided list of discovered LAN peers.
 */
public final class PeerListPane extends VBox {

    private final ObservableList<Peer> peerItems = FXCollections.observableArrayList();
    private final ListView<Peer> peerListView = new ListView<>(peerItems);
    private final Label peersKicker = new Label("02 / LAN PEERS (0)");
    private final Label discoveryStatusLabel = new Label("UDP :45454 ACTIVE");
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
        setSpacing(0);
        setPrefWidth(300);
        setMinWidth(260);

        VBox localNodeSection = buildLocalNodeSection(config, listeningTcpPort);

        HBox listHeader = new HBox(8);
        listHeader.getStyleClass().add("sidebar-list-header");
        listHeader.setAlignment(Pos.CENTER_LEFT);
        peersKicker.getStyleClass().add("section-kicker");
        HBox.setHgrow(peersKicker, Priority.ALWAYS);

        Button connectByIpBtn = new Button("+ IP");
        connectByIpBtn.getStyleClass().add("swiss-btn");
        connectByIpBtn.setOnAction(e -> showConnectByIpDialog());
        listHeader.getChildren().addAll(peersKicker, connectByIpBtn);

        peerListView.getStyleClass().add("peer-list");
        Label placeholder = new Label("Listening for LAN peers...");
        placeholder.getStyleClass().add("muted-label");
        peerListView.setPlaceholder(placeholder);
        peerListView.setCellFactory(lv -> new PeerCell());
        peerListView.getSelectionModel().selectedItemProperty().addListener((obs, oldVal, selected) -> {
            if (selected != null) {
                this.onPeerSelected.accept(selected);
            }
        });
        VBox.setVgrow(peerListView, Priority.ALWAYS);

        getChildren().addAll(localNodeSection, listHeader, peerListView);
    }

    private VBox buildLocalNodeSection(NetworkConfig config, int listeningTcpPort) {
        VBox section = new VBox(6);
        section.getStyleClass().add("sidebar-section");

        Label kicker = new Label("01 / LOCAL NODE");
        kicker.getStyleClass().add("section-kicker");

        Label nameLabel = new Label(config.displayName());
        nameLabel.setStyle("-fx-font-weight: bold; -fx-font-size: 19px;");

        List<String> ips = NetworkInterfaceResolver.resolveLocalIpv4Addresses();
        String ipText = ips.isEmpty() ? "127.0.0.1" : String.join(", ", ips);
        Label ipLabel = new Label(ipText + " · :" + listeningTcpPort);
        ipLabel.getStyleClass().addAll("muted-label", "mono");
        ipLabel.setWrapText(true);

        discoveryStatusLabel.setText("UDP :" + config.discoveryPort() + " ACTIVE");
        discoveryStatusLabel.getStyleClass().add("section-kicker");

        section.getChildren().addAll(kicker, nameLabel, ipLabel, discoveryStatusLabel);
        return section;
    }

    public void setDiscoveryStatusText(String text) {
        discoveryStatusLabel.setText(text.toUpperCase());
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

        long onlineCount = sorted.stream().filter(p -> p.status() != Peer.Status.OFFLINE).count();
        peersKicker.setText("02 / LAN PEERS (" + onlineCount + ")");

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
        dialog.setHeaderText("Enter peer IPv4 address and TCP port");

        ButtonType connectBtnType = new ButtonType("Connect", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(connectBtnType, ButtonType.CANCEL);

        GridPane grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(12);
        grid.setPadding(new Insets(16));

        TextField hostField = new TextField("127.0.0.1");
        hostField.getStyleClass().add("swiss-field");
        hostField.setPromptText("e.g. 192.168.43.12");

        TextField portField = new TextField(String.valueOf(NetworkConfig.DEFAULT_TCP_PORT));
        portField.getStyleClass().add("swiss-field");
        portField.setPromptText("45455");

        grid.add(new Label("HOST / IP"), 0, 0);
        grid.add(hostField, 1, 0);
        grid.add(new Label("TCP PORT"), 0, 1);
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
            Rectangle marker = new Rectangle(6, 6);
            String dotClass = switch (peer.status()) {
                case CONNECTED -> "status-dot-connected";
                case ONLINE -> "status-dot-online";
                case OFFLINE -> "status-dot-offline";
            };
            marker.getStyleClass().add(dotClass);

            Label name = new Label(peer.displayName());
            name.setStyle("-fx-font-weight: bold; -fx-font-size: 15px;");

            Label meta = new Label(peer.hostAddress() + ":" + peer.tcpPort() + " · " + peer.status());
            meta.getStyleClass().addAll("muted-label", "mono");
            meta.setStyle("-fx-font-size: 13px;");

            VBox textBox = new VBox(3, name, meta);
            HBox row = new HBox(10, marker, textBox);
            row.setAlignment(Pos.CENTER_LEFT);
            setGraphic(row);
        }
    }
}
