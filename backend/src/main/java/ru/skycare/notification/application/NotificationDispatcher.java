package ru.skycare.notification.application;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Диспетчер уведомлений: фильтрует зарегистрированные каналы по skycare.notifications.channels,
 * пропускает отключённые и изолирует ошибки каждого канала.
 */
public class NotificationDispatcher implements NotificationGateway {
    private static final Logger log = LoggerFactory.getLogger(NotificationDispatcher.class);

    private final List<NotificationChannel> channels;
    private final Set<String> selectedNames;

    public NotificationDispatcher(List<NotificationChannel> channels, String configuredChannelsCsv) {
        this.channels = channels == null ? List.of() : List.copyOf(channels);
        this.selectedNames = parseChannelsCsv(configuredChannelsCsv);
    }

    public List<NotificationChannelInfo> channelStatuses() {
        return channels.stream()
                .map(ch -> new NotificationChannelInfo(
                        ch.name(),
                        ch.label(),
                        ch.description(),
                        ch.isEnabled(),
                        isSelected(ch)))
                .toList();
    }

    public void dispatch(NotificationMessage message) {
        if (message == null) {
            return;
        }
        for (NotificationChannel ch : channels) {
            if (!isSelected(ch) || !ch.isEnabled()) {
                continue;
            }
            try {
                ch.send(message);
            } catch (Exception e) {
                log.warn("Notification channel '{}' failed for event {}: {}",
                        ch.name(), message.eventType(), e.getMessage());
            }
        }
    }

    @Override
    public void send(String channel, String recipient, String message, String flightNumber, String caseId) {
        sendRich(channel, recipient, message, flightNumber, caseId, Map.of());
    }

    @Override
    public void sendRich(String channel, String recipient, String message, String flightNumber,
                         String caseId, Map<String, Object> extraMetadata) {
        String safeRecipient = recipient == null || recipient.isBlank() ? "passenger" : recipient.trim();
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("legacy_channel", channel == null || channel.isBlank() ? "sms" : channel.trim());
        if (extraMetadata != null) {
            for (Map.Entry<String, Object> entry : extraMetadata.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    metadata.put(entry.getKey(), entry.getValue());
                }
            }
        }

        String explicitPhone = metadata.get("phone") instanceof String s && !s.isBlank() ? s.trim() : null;
        String phone = explicitPhone != null ? explicitPhone : (looksLikePhone(safeRecipient) ? safeRecipient : null);

        String explicitEventType = metadata.get("event_type") instanceof String s && !s.isBlank() ? s.trim() : null;
        String eventType = explicitEventType != null
                ? explicitEventType
                : ((caseId != null && !caseId.isBlank()) ? "service_issued" : "flight_delay");

        String title = "service_issued".equals(eventType)
                ? "SkyCare: оформлена услуга"
                : "SkyCare: задержка рейса" + (flightNumber != null && !flightNumber.isBlank() ? " " + flightNumber : "");

        metadata.putIfAbsent("event_type", eventType);
        if (flightNumber != null && !flightNumber.isBlank()) {
            metadata.putIfAbsent("flight_number", flightNumber.trim());
        }
        if (caseId != null && !caseId.isBlank()) {
            metadata.put("case_id", caseId.trim());
        }
        if (phone != null) {
            metadata.put("phone", phone);
        }

        LocalDate flightDate = extractFlightDate(metadata.get("flight_date"));

        dispatch(new NotificationMessage(
                safeRecipient,
                phone,
                flightNumber,
                flightDate,
                eventType,
                title,
                message,
                metadata));
    }

    private static LocalDate extractFlightDate(Object raw) {
        if (raw instanceof LocalDate ld) {
            return ld;
        }
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return LocalDate.parse(s.trim());
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    private boolean isSelected(NotificationChannel ch) {
        if (ch == null || ch.name() == null) {
            return false;
        }
        return selectedNames.contains(ch.name().trim().toLowerCase(Locale.ROOT));
    }

    private static Set<String> parseChannelsCsv(String csv) {
        if (csv == null || csv.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(s -> s.toLowerCase(Locale.ROOT))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static boolean looksLikePhone(String recipient) {
        return recipient.startsWith("+") && recipient.length() >= 7;
    }
}
