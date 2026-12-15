package ru.skycare.common.event;

/** Порт публикации доменных событий. Бизнес-код не зависит от Spring: реализация подставляется снаружи. */
public interface DomainEventPublisher {
    void publish(Object event);
}
