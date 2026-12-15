package ru.skycare;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import ru.skycare.caseflow.application.DelayRecalculationService;
import ru.skycare.journal.application.JournalListener;

/**
 * Spring определяет порядок слушателей по @Order на МЕТОДЕ (на классе он игнорируется).
 * Тест страхует от того, чтобы порядок «сначала журнал, потом пересчёт» молча не пропал.
 */
class EventOrderingTest {

    private static void assertEveryListenerHasOrder(Class<?> type, int expected) {
        int listeners = 0;
        for (Method m : type.getDeclaredMethods()) {
            if (!m.isAnnotationPresent(EventListener.class)) continue;
            listeners++;
            Order order = m.getAnnotation(Order.class);
            assertTrue(order != null, type.getSimpleName() + "." + m.getName() + " без @Order на методе");
            assertEquals(expected, order.value());
        }
        assertTrue(listeners > 0, "у " + type.getSimpleName() + " нет слушателей");
    }

    @Test
    void journalListenersRunBeforeRecalculation() {
        assertEveryListenerHasOrder(JournalListener.class, JournalListener.ORDER);
        assertEveryListenerHasOrder(DelayRecalculationService.class, DelayRecalculationService.ORDER);
        assertTrue(JournalListener.ORDER < DelayRecalculationService.ORDER);
    }
}
