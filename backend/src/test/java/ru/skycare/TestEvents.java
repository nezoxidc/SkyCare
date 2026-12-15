package ru.skycare;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import ru.skycare.common.event.DomainEventPublisher;

/** Синхронная шина для тестов: повторяет то, что в приложении делает Spring (подписчики вызываются по порядку). */
public class TestEvents implements DomainEventPublisher {
    private record Subscription<T>(Class<T> type, Consumer<T> handler) {
        void deliver(Object event) {
            if (type.isInstance(event)) handler.accept(type.cast(event));
        }
    }

    private final List<Subscription<?>> subscriptions = new ArrayList<>();

    public <T> void on(Class<T> type, Consumer<T> handler) {
        subscriptions.add(new Subscription<>(type, handler));
    }

    @Override
    public void publish(Object event) {
        for (Subscription<?> s : List.copyOf(subscriptions)) s.deliver(event);
    }
}
