package com.syncra.network.transport;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Raw {@link ServerSocket} listener accepting incoming peer TCP connections.
 */
public final class TcpServer implements AutoCloseable {

    private final int requestedPort;
    private final Consumer<Socket> onSocketAccepted;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private volatile ServerSocket serverSocket;
    private Thread acceptThread;

    public TcpServer(int requestedPort, Consumer<Socket> onSocketAccepted) {
        this.requestedPort = requestedPort;
        this.onSocketAccepted = Objects.requireNonNull(onSocketAccepted, "onSocketAccepted must not be null");
    }

    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(requestedPort));
        this.serverSocket = ss;

        this.acceptThread = new Thread(this::acceptLoop, "syncra-tcp-accept");
        this.acceptThread.setDaemon(true);
        this.acceptThread.start();
    }

    public int getLocalPort() {
        ServerSocket ss = this.serverSocket;
        return ss == null ? -1 : ss.getLocalPort();
    }

    private void acceptLoop() {
        while (running.get() && !closed.get()) {
            ServerSocket ss = this.serverSocket;
            if (ss == null || ss.isClosed()) {
                break;
            }
            try {
                Socket client = ss.accept();
                onSocketAccepted.accept(client);
            } catch (SocketException ex) {
                if (closed.get() || !running.get()) {
                    break;
                }
            } catch (IOException ex) {
                if (closed.get() || !running.get()) {
                    break;
                }
            }
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        running.set(false);
        ServerSocket ss = this.serverSocket;
        if (ss != null && !ss.isClosed()) {
            try {
                ss.close();
            } catch (IOException ignored) {
            }
        }
        if (acceptThread != null) {
            acceptThread.interrupt();
        }
    }
}
