package com.cocode.vcode.ide.core.events;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Centralized, thread-safe publish-subscribe event bus for the VCode IDE.
 * Allows decoupling document lifecycles, project mutations, and extension hooks
 * without hardcoded compile-time dependencies or leaky Activity/ViewModel references.
 */
public final class IdeEventBus {

    public enum ThreadMode {
        POSTING,
        MAIN,
        BACKGROUND,
        IO
    }

    private static volatile IdeEventBus sInstance;

    private final IdeScheduler scheduler;
    private final Map<Class<?>, CopyOnWriteArrayList<Subscription<?>>> subscriptions = new ConcurrentHashMap<>();

    public IdeEventBus() {
        this(null);
    }

    public IdeEventBus(IdeScheduler scheduler) {
        this.scheduler = scheduler;
    }

    public static IdeEventBus getInstance() {
        if (sInstance == null) {
            synchronized (IdeEventBus.class) {
                if (sInstance == null) {
                    sInstance = new IdeEventBus();
                }
            }
        }
        return sInstance;
    }

    public static void installInstance(@NonNull IdeEventBus instance) {
        sInstance = Objects.requireNonNull(instance, "instance");
    }

    @NonNull
    private IdeScheduler activeScheduler() {
        return scheduler != null ? scheduler : IdeScheduler.getInstance();
    }

    /**
     * Subscribes a listener to events of type {@code eventClass} (and its subtypes)
     * using the default {@link ThreadMode#POSTING}.
     *
     * @return a {@link Disposable} token to unsubscribe.
     */
    public <T extends IdeEvent> Disposable subscribe(@NonNull Class<T> eventClass, @NonNull Consumer<T> listener) {
        return subscribe(eventClass, ThreadMode.POSTING, listener);
    }

    /**
     * Subscribes a listener to events of type {@code eventClass} (and its subtypes)
     * dispatched on the specified {@link ThreadMode}.
     *
     * @return a {@link Disposable} token to unsubscribe.
     */
    public <T extends IdeEvent> Disposable subscribe(@NonNull Class<T> eventClass,
                                                     @NonNull ThreadMode threadMode,
                                                     @NonNull Consumer<T> listener) {
        Subscription<T> sub = new Subscription<>(eventClass, threadMode, listener);
        subscriptions.computeIfAbsent(eventClass, k -> new CopyOnWriteArrayList<>()).add(sub);

        return () -> {
            CopyOnWriteArrayList<Subscription<?>> list = subscriptions.get(eventClass);
            if (list != null) {
                list.remove(sub);
            }
        };
    }

    /**
     * Publishes an {@link IdeEvent} to all registered subscribers.
     * Subscribers matching the event's class or any of its superclasses/interfaces
     * will be notified according to their configured {@link ThreadMode}.
     */
    @SuppressWarnings("unchecked")
    public void publish(@NonNull IdeEvent event) {
        Class<?> eventClass = event.getClass();

        for (Map.Entry<Class<?>, CopyOnWriteArrayList<Subscription<?>>> entry : subscriptions.entrySet()) {
            if (entry.getKey().isAssignableFrom(eventClass)) {
                for (Subscription<?> sub : entry.getValue()) {
                    dispatchToSubscription((Subscription<IdeEvent>) sub, event);
                }
            }
        }
    }

    public void publishAsync(@NonNull IdeEvent event) {
        activeScheduler().runOnCompute(() -> publish(event));
    }

    private void dispatchToSubscription(Subscription<IdeEvent> sub, IdeEvent event) {
        Runnable task = () -> {
            try {
                sub.listener.accept(event);
            } catch (Throwable t) {
                // Prevent one failing listener from crashing other listeners
            }
        };

        IdeScheduler active = activeScheduler();
        switch (sub.threadMode) {
            case MAIN:
                if (active.isMainThread()) {
                    task.run();
                } else {
                    active.runOnUi(task);
                }
                break;
            case BACKGROUND:
                active.runOnCompute(task);
                break;
            case IO:
                active.runOnIo(task);
                break;
            case POSTING:
            default:
                task.run();
                break;
        }
    }

    /**
     * Clears all subscriptions. Primarily intended for test teardowns.
     */
    public void clear() {
        subscriptions.clear();
    }

    public void clearAllSubscriptions() {
        clear();
    }

    private static class Subscription<T> {
        final Class<T> eventClass;
        final ThreadMode threadMode;
        final Consumer<T> listener;

        Subscription(Class<T> eventClass, ThreadMode threadMode, Consumer<T> listener) {
            this.eventClass = eventClass;
            this.threadMode = threadMode;
            this.listener = listener;
        }
    }
}
