package com.syncra.ui.components;

import com.syncra.core.model.ChatMessage;
import com.syncra.core.model.Direction;
import com.syncra.core.model.FileTransferSession;
import com.syncra.core.model.Peer;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

import java.io.File;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Center chat and file-transfer workspace for the currently selected peer.
 */
public final class ChatPane extends BorderPane {

    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

    private final Label peerTitleLabel = new Label("No peer selected");
    private final Label peerSubLabel = new Label("Select a peer on the left or use Connect by IP");
    private final Label sasBadge = new Label();
    private final Button connectBtn = new Button("Connect");

    private final VBox feedBox = new VBox(10);
    private final ScrollPane scrollPane = new ScrollPane(feedBox);

    private final Button sendFileBtn = new Button("Send File");
    private final TextField messageInput = new TextField();
    private final Button sendBtn = new Button("Send");

    private Peer currentPeer;

    public ChatPane(
            Consumer<Peer> onConnectPeer,
            BiConsumer<Peer, String> onSendMessage,
            BiConsumer<Peer, Path> onSendFile,
            Consumer<UUID> onAcceptTransfer,
            Consumer<UUID> onRejectTransfer
    ) {
        Objects.requireNonNull(onConnectPeer, "onConnectPeer");
        Objects.requireNonNull(onSendMessage, "onSendMessage");
        Objects.requireNonNull(onSendFile, "onSendFile");
        Objects.requireNonNull(onAcceptTransfer, "onAcceptTransfer");
        Objects.requireNonNull(onRejectTransfer, "onRejectTransfer");

        // Header
        HBox header = new HBox(12);
        header.getStyleClass().add("chat-header");
        header.setAlignment(Pos.CENTER_LEFT);

        peerTitleLabel.setStyle("-fx-font-weight: bold; -fx-font-size: 16px;");
        peerSubLabel.getStyleClass().add("muted-label");
        VBox titleGroup = new VBox(2, peerTitleLabel, peerSubLabel);
        HBox.setHgrow(titleGroup, Priority.ALWAYS);

        sasBadge.getStyleClass().add("sas-badge");
        sasBadge.setVisible(false);
        sasBadge.setManaged(false);

        connectBtn.setVisible(false);
        connectBtn.setManaged(false);
        connectBtn.setOnAction(e -> {
            if (currentPeer != null) {
                onConnectPeer.accept(currentPeer);
            }
        });

        header.getChildren().addAll(titleGroup, sasBadge, connectBtn);
        setTop(header);

        // Feed
        feedBox.setPadding(new Insets(16));
        feedBox.setFillWidth(true);
        scrollPane.setFitToWidth(true);
        scrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        setCenter(scrollPane);

        // Composer
        HBox composer = new HBox(10);
        composer.getStyleClass().add("composer-bar");
        composer.setAlignment(Pos.CENTER_LEFT);

        messageInput.setPromptText("Type an encrypted message...");
        HBox.setHgrow(messageInput, Priority.ALWAYS);

        Runnable submit = () -> {
            if (currentPeer != null && !messageInput.getText().isBlank()) {
                String text = messageInput.getText().trim();
                messageInput.clear();
                onSendMessage.accept(currentPeer, text);
            }
        };
        sendBtn.setDefaultButton(true);
        sendBtn.setOnAction(e -> submit.run());
        messageInput.setOnAction(e -> submit.run());

        sendFileBtn.setOnAction(e -> {
            if (currentPeer == null || getScene() == null) {
                return;
            }
            FileChooser chooser = new FileChooser();
            chooser.setTitle("Select File to Send (Encrypted)");
            File chosen = chooser.showOpenDialog(getScene().getWindow());
            if (chosen != null) {
                onSendFile.accept(currentPeer, chosen.toPath());
            }
        });

        composer.getChildren().addAll(sendFileBtn, messageInput, sendBtn);
        setBottom(composer);

        setComposerEnabled(false);
        this.onAcceptTransfer = onAcceptTransfer;
        this.onRejectTransfer = onRejectTransfer;
    }

    private final Consumer<UUID> onAcceptTransfer;
    private final Consumer<UUID> onRejectTransfer;

    public void render(
            Peer peer,
            String sasFingerprint,
            List<ChatMessage> messages,
            List<FileTransferSession> transfers
    ) {
        this.currentPeer = peer;
        feedBox.getChildren().clear();

        if (peer == null) {
            peerTitleLabel.setText("No peer selected");
            peerSubLabel.setText("Select a peer on the left or use Connect by IP");
            sasBadge.setVisible(false);
            sasBadge.setManaged(false);
            connectBtn.setVisible(false);
            connectBtn.setManaged(false);
            setComposerEnabled(false);

            Label empty = new Label("Select a discovered peer to start an end-to-end encrypted chat.");
            empty.getStyleClass().add("muted-label");
            feedBox.getChildren().add(empty);
            return;
        }

        peerTitleLabel.setText(peer.displayName());
        peerSubLabel.setText(peer.hostAddress() + ":" + peer.tcpPort() + " • " + peer.status());

        boolean isConnected = peer.status() == Peer.Status.CONNECTED;
        if (isConnected && sasFingerprint != null) {
            String formattedSas = sasFingerprint.length() == 6
                    ? sasFingerprint.substring(0, 3) + " " + sasFingerprint.substring(3)
                    : sasFingerprint;
            sasBadge.setText("Encrypted • SAS: " + formattedSas);
            sasBadge.setVisible(true);
            sasBadge.setManaged(true);
        } else {
            sasBadge.setVisible(false);
            sasBadge.setManaged(false);
        }

        boolean canConnect = peer.status() == Peer.Status.ONLINE;
        connectBtn.setVisible(canConnect);
        connectBtn.setManaged(canConnect);

        setComposerEnabled(isConnected);

        for (ChatMessage msg : messages) {
            feedBox.getChildren().add(buildMessageRow(msg));
        }
        for (FileTransferSession tx : transfers) {
            HBox wrapper = new HBox(new FileTransferCard(tx, onAcceptTransfer, onRejectTransfer));
            wrapper.setAlignment(tx.direction() == Direction.OUTGOING ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
            feedBox.getChildren().add(wrapper);
        }

        // Scroll to bottom after layout
        scrollPane.layout();
        scrollPane.setVvalue(1.0);
    }

    private HBox buildMessageRow(ChatMessage msg) {
        boolean outgoing = msg.direction() == Direction.OUTGOING;
        Label textLabel = new Label(msg.text());
        textLabel.setWrapText(true);
        textLabel.setMaxWidth(420);

        Label timeLabel = new Label(TIME_FMT.format(msg.timestamp()));
        timeLabel.getStyleClass().add("msg-time");

        VBox bubble = new VBox(4, textLabel, timeLabel);
        bubble.getStyleClass().add(outgoing ? "msg-bubble-out" : "msg-bubble-in");

        HBox row = new HBox(bubble);
        row.setAlignment(outgoing ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
        return row;
    }

    private void setComposerEnabled(boolean enabled) {
        sendFileBtn.setDisable(!enabled);
        messageInput.setDisable(!enabled);
        sendBtn.setDisable(!enabled);
    }
}
