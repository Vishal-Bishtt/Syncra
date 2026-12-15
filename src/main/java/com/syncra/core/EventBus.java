package com.syncra.core;

import com.syncra.core.model.SyncraEvent;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Lightweight, thread-safe publish/subscribe event bus decoupling network/protocol
 * layers from the JavaFX UI layer.
 */
public final class EventBus {

    /**
     * Handle returned by {@link #subscribe(Class, Consumer)} to remove a listener.
     */
    @FunctionalInterface
    public interface Subscription extends AutoCloseable {
        void unsubscribe();

        @Override
        default void close() {
            unsubscribe();
        }
    }

    private final ConcurrentHashMap<Class<?>, CopyOnWriteArrayList<Consumer<?>>> listeners =
            new ConcurrentHashMap<>();
    private final Consumer<Throwable> errorHandler;

    public EventBus() {
        this(err -> System.err.println("[EventBus] Listener error: " + err));
    }

    public EventBus(Consumer<Throwable> errorHandler) {
        this.errorHandler = Objects.requireNonNull(errorHandler, "errorHandler must not be null");
    }

    /**
     * Registers a typed listener for events of {@code eventType}.
     */
    public <T> Subscription subscribe(Class<T> eventType, Consumer<T> listener) {
        Objects.requireNonNull(eventType, "eventType must not be null");
        Objects.requireNonNull(listener, "listener must not be null");

        CopyOnWriteArrayList<Consumer<?>> list =
                listeners.computeIfAbsent(eventType, k -> new CopyOnWriteArrayList<>());
        list.add(listener);

        return () -> {
            CopyOnWriteArrayList<Consumer<?>> current = listeners.get(eventType);
            if (current != null) {
                current.remove(listener);
            }
        };
    }

    /**
     * Publishes an event synchronously to all matching subscribers.
     * Concrete {@link SyncraEvent} implementations are also delivered to
     * catch-all {@code SyncraEvent.class} subscribers.
     */
    public void publish(Object event) {
        Objects.requireNonNull(event, "event must not be null");
        Class<?> eventClass = event.getClass();
        dispatch(eventClass, event);

        if (event instanceof SyncraEvent && eventClass != SyncraEvent.class) {
            dispatch(SyncraEvent.class, event);
        }
    }

    @SuppressWarnings("unchecked")
    private void dispatch(Class<?> targetType, Object event) {
        CopyOnWriteArrayList<Consumer<?>> list = listeners.get(targetType);
        if (list == null || list.isEmpty()) {
            return;
        }
        for (Consumer<?> raw : list) {
            try {
                ((Consumer<Object>) raw).accept(event);
            } catch (RuntimeException ex) {
                errorHandler.accept(ex);
            }
        }
    }
}
