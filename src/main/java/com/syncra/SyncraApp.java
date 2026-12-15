package com.syncra;

import atlantafx.base.theme.PrimerLight;
import com.syncra.config.NetworkConfig;
import com.syncra.core.AppState;
import com.syncra.core.EventBus;
import com.syncra.network.discovery.UdpDiscoveryService;
import com.syncra.network.transfer.FileTransferManager;
import com.syncra.network.transport.ConnectionManager;
import com.syncra.ui.MainController;
import javafx.application.Application;
import javafx.scene.Scene;
import javafx.stage.Stage;

import java.net.BindException;
import java.util.Objects;

/**
 * JavaFX {@link Application} entry point wiring Syncra's core, network, and UI layers.
 */
public final class SyncraApp extends Application {

    private UdpDiscoveryService discoveryService;
    private FileTransferManager fileTransferManager;
    private ConnectionManager connectionManager;
    private MainController mainController;

    @Override
    public void start(Stage primaryStage) throws Exception {
        String[] rawArgs = getParameters().getRaw().toArray(String[]::new);
        NetworkConfig config = NetworkConfig.fromArgs(rawArgs);

        Application.setUserAgentStylesheet(new PrimerLight().getUserAgentStylesheet());

        EventBus eventBus = new EventBus();
        AppState appState = new AppState(eventBus);

        this.connectionManager = new ConnectionManager(config, appState);
        this.connectionManager.start();

        this.fileTransferManager = new FileTransferManager(config, appState, connectionManager);
        this.discoveryService = new UdpDiscoveryService(config, appState);

        this.mainController = new MainController(config, appState, connectionManager, fileTransferManager);

        try {
            this.discoveryService.start();
        } catch (BindException ex) {
            this.mainController.setDiscoveryStatus(
                    "UDP :" + config.discoveryPort() + " in use (use Connect by IP)");
        }

        Scene scene = new Scene(mainController.getRoot(), 1080, 720);
        String cssUrl = Objects.requireNonNull(
                getClass().getResource("/com/syncra/ui/syncra.css")).toExternalForm();
        scene.getStylesheets().add(cssUrl);

        primaryStage.setTitle("Syncra — " + config.displayName() + " (TCP :" + connectionManager.getListeningPort() + ")");
        primaryStage.setMinWidth(860);
        primaryStage.setMinHeight(560);
        primaryStage.setScene(scene);
        primaryStage.show();
    }

    @Override
    public void stop() {
        if (mainController != null) {
            mainController.shutdown();
        }
        if (discoveryService != null) {
            discoveryService.close();
        }
        if (fileTransferManager != null) {
            fileTransferManager.close();
        }
        if (connectionManager != null) {
            connectionManager.close();
        }
    }

    public static void main(String[] args) {
        launch(args);
    }
}
