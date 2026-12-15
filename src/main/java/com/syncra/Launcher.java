package com.syncra;

/**
 * Plain {@code main} launcher delegating to {@link SyncraApp} to avoid JavaFX
 * module-boot errors when packaged into a shaded/executable JAR.
 */
public final class Launcher {

    private Launcher() {
    }

    public static void main(String[] args) {
        SyncraApp.main(args);
    }
}
