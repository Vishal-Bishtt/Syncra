package com.syncra.ui.components;

import com.syncra.core.model.Direction;
import com.syncra.core.model.FileTransferSession;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Swiss-grid file transfer card with sharp 0px borders, 4px progress track,
 * accept/reject controls, and monospaced SHA-256 verification status.
 */
public final class FileTransferCard extends VBox {

    public FileTransferCard(
            FileTransferSession session,
            Consumer<UUID> onAccept,
            Consumer<UUID> onReject
    ) {
        getStyleClass().add("transfer-card");
        setSpacing(8);
        setPrefWidth(380);
        setMaxWidth(420);

        HBox topRow = new HBox(8);
        topRow.setAlignment(Pos.CENTER_LEFT);
        Label dirKicker = new Label(session.direction() == Direction.OUTGOING ? "OUTGOING FILE" : "INCOMING FILE");
        dirKicker.getStyleClass().add("section-kicker");
        HBox.setHgrow(dirKicker, Priority.ALWAYS);

        Label sizeLabel = new Label(formatBytes(session.totalBytes()));
        sizeLabel.getStyleClass().addAll("section-kicker");
        topRow.getChildren().addAll(dirKicker, sizeLabel);

        Label fileNameLabel = new Label(session.fileName());
        fileNameLabel.setStyle("-fx-font-weight: bold; -fx-font-size: 15px;");
        fileNameLabel.setWrapText(true);

        ProgressBar progressBar = new ProgressBar(session.progressFraction());
        progressBar.getStyleClass().add("swiss-progress");
        progressBar.setMaxWidth(Double.MAX_VALUE);

        int pct = (int) Math.round(session.progressFraction() * 100.0);
        Label statusLabel = new Label(buildStatusText(session, pct));
        if (session.status() == FileTransferSession.Status.VERIFIED) {
            statusLabel.getStyleClass().add("badge-verified");
        } else if (session.status() == FileTransferSession.Status.CORRUPTED
                || session.status() == FileTransferSession.Status.FAILED) {
            statusLabel.getStyleClass().add("badge-corrupted");
        } else {
            statusLabel.getStyleClass().addAll("muted-label", "mono");
            statusLabel.setStyle("-fx-font-size: 13px;");
        }

        getChildren().addAll(topRow, fileNameLabel, progressBar, statusLabel);

        if (session.direction() == Direction.INCOMING
                && session.status() == FileTransferSession.Status.OFFERED) {
            Button acceptBtn = new Button("Accept");
            acceptBtn.getStyleClass().add("swiss-btn-primary");
            acceptBtn.setOnAction(e -> onAccept.accept(session.transferId()));

            Button rejectBtn = new Button("Reject");
            rejectBtn.getStyleClass().add("swiss-btn");
            rejectBtn.setOnAction(e -> onReject.accept(session.transferId()));

            HBox actions = new HBox(8, rejectBtn, acceptBtn);
            actions.setAlignment(Pos.CENTER_RIGHT);
            getChildren().add(actions);
        } else if (session.status() == FileTransferSession.Status.VERIFIED && session.localPath() != null) {
            HBox footer = new HBox(8);
            footer.setAlignment(Pos.CENTER_LEFT);

            if (session.sha256Hex() != null) {
                String shortSha = session.sha256Hex().substring(0, Math.min(16, session.sha256Hex().length()));
                Label shaLabel = new Label("SHA-256 · " + shortSha + "...");
                shaLabel.getStyleClass().addAll("muted-label", "mono");
                shaLabel.setStyle("-fx-font-size: 13px;");
                HBox.setHgrow(shaLabel, Priority.ALWAYS);
                footer.getChildren().add(shaLabel);
            }

            Button openFolderBtn = new Button("Open Folder");
            openFolderBtn.getStyleClass().add("swiss-btn");
            openFolderBtn.setOnAction(e -> openParentFolder(session.localPath()));
            footer.getChildren().add(openFolderBtn);
            getChildren().add(footer);
        }
    }

    private static String buildStatusText(FileTransferSession s, int pct) {
        return switch (s.status()) {
            case OFFERED -> s.direction() == Direction.INCOMING
                    ? "Awaiting your approval"
                    : "Awaiting peer approval";
            case IN_PROGRESS -> formatBytes(s.transferredBytes()) + " / " + formatBytes(s.totalBytes()) + " (" + pct + "%)";
            case VERIFYING -> "Verifying SHA-256 digest...";
            case VERIFIED -> "VERIFIED · SHA-256 OK";
            case CORRUPTED -> "CORRUPTED · SHA-256 MISMATCH";
            case REJECTED -> "REJECTED";
            case FAILED -> "FAILED";
        };
    }

    private static void openParentFolder(Path filePath) {
        Path parent = filePath.getParent();
        if (parent == null || !Desktop.isDesktopSupported()) {
            return;
        }
        Thread t = new Thread(() -> {
            try {
                Desktop.getDesktop().open(parent.toFile());
            } catch (IOException ignored) {
            }
        }, "syncra-open-folder");
        t.setDaemon(true);
        t.start();
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format("%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format("%.2f MB", mb);
        return String.format("%.2f GB", mb / 1024.0);
    }
}
