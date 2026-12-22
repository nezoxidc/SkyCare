package ru.skycare.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import ru.skycare.admin.application.BarcodeProxyClient;
import ru.skycare.common.time.MoscowTime;
import ru.skycare.admin.infra.HttpBarcodeProxyClient;
import ru.skycare.caseflow.application.CaseSettings;
import ru.skycare.caseflow.domain.ServiceOrderRepository;
import ru.skycare.caseflow.infra.JdbcCaseAuditListener;
import ru.skycare.dcs.application.DcsIngestSettings;
import ru.skycare.dcs.domain.IngestRepository;
import ru.skycare.dcs.infra.InMemoryIngestRepository;
import ru.skycare.dcs.infra.JdbcIngestRepository;
import ru.skycare.entitlement.domain.Rules;
import ru.skycare.flight.domain.FlightRepository;
import ru.skycare.flight.infra.InMemoryFlightRepository;
import ru.skycare.flight.infra.JdbcFlightRepository;
import ru.skycare.journal.domain.JournalRepository;
import ru.skycare.journal.infra.InMemoryJournalRepository;
import ru.skycare.journal.infra.JdbcJournalRepository;
import ru.skycare.notification.application.NotificationChannel;
import ru.skycare.notification.application.NotificationDispatcher;
import ru.skycare.notification.infra.GenericWebhookNotificationChannel;
import ru.skycare.notification.infra.MaxBotNotificationChannel;
import ru.skycare.notification.infra.SmsGatewayNotificationChannel;
import ru.skycare.notification.infra.TelegramBotNotificationChannel;
import ru.skycare.partner.client.application.PartnerEmulatorClient;
import ru.skycare.partner.client.infra.HttpPartnerEmulatorClient;
import ru.skycare.report.domain.OperationsRepository;
import ru.skycare.report.infra.InMemoryOperationsRepository;
import ru.skycare.report.infra.JdbcOperationsRepository;

/** Связывает настройки из файла с типами модулей: сами модули про Spring-конфигурацию ничего не знают. */
@Configuration
@EnableScheduling
@EnableConfigurationProperties({
        RulesProperties.class, CaseProperties.class, DcsProperties.class,
        NotificationProperties.class, NotificationChannelProperties.class,
        PartnerEmulatorProperties.class, BarcodeProperties.class
})
public class AppConfig {

    /** Всё время в приложении берётся из этих часов в часовом поясе Europe/Moscow (МСК). */
    @Bean
    public Clock clock() {
        return MoscowTime.systemClock();
    }

    @Bean
    public Rules rules(RulesProperties p) {
        return new Rules(p.version(), p.hotelDayMinutes(), p.hotelNightMinutes(), p.baggageMinutes(),
                p.nightStartHour(), p.nightEndHour());
    }

    @Bean
    public CaseSettings caseSettings(CaseProperties p) {
        return new CaseSettings(Duration.ofMinutes(p.tokenTtlMinutes()));
    }

    @Bean
    public DcsIngestSettings dcsIngestSettings(DcsProperties p) {
        return new DcsIngestSettings(p.apiKey());
    }

    /**
     * Если подключён PostgreSQL (JdbcTemplate присутствует), сохраняем DCS-данные в БД.
     * В изолированных мок-тестах без БД автоматически используется InMemoryIngestRepository.
     */
    @Bean
    public IngestRepository ingestRepository(ObjectProvider<JdbcTemplate> jdbcProvider, FlightRepository flights) {
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        return jdbc != null ? new JdbcIngestRepository(jdbc) : new InMemoryIngestRepository(flights);
    }

    /**
     * При подключённой PostgreSQL табло рейсов работает напрямую с таблицами data.flights и data.delays.
     * В изолированных тестах без БД используется InMemoryFlightRepository.
     */
    @Bean
    public FlightRepository flightRepository(ObjectProvider<JdbcTemplate> jdbcProvider,
                                             Clock clock,
                                             @Value("${skycare.flights.window-hours:48}") int windowHours) {
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        return jdbc != null
                ? new JdbcFlightRepository(jdbc, clock, windowHours)
                : new InMemoryFlightRepository(clock, windowHours);
    }

    @Bean
    public JournalRepository journalRepository(ObjectProvider<JdbcTemplate> jdbcProvider) {
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        return jdbc != null ? new JdbcJournalRepository(jdbc) : new InMemoryJournalRepository();
    }

    @Bean
    public PartnerEmulatorClient partnerEmulatorClient(PartnerEmulatorProperties p, ObjectMapper mapper) {
        return new HttpPartnerEmulatorClient(
                p.baseUrl(), p.effectiveConnectTimeoutMs(), p.effectiveReadTimeoutMs(), mapper);
    }

    @Bean
    public OperationsRepository operationsRepository(ObjectProvider<JdbcTemplate> jdbcProvider,
                                                     PartnerEmulatorClient partnerClient) {
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        return jdbc != null
                ? new JdbcOperationsRepository(jdbc, partnerClient)
                : new InMemoryOperationsRepository(partnerClient);
    }

    @Bean
    public NotificationDispatcher notificationDispatcher(NotificationProperties legacyProps,
                                                         NotificationChannelProperties channelProps,
                                                         ObjectMapper mapper) {
        NotificationChannelProperties.Telegram tg = channelProps.effectiveTelegram();
        NotificationChannelProperties.Max max = channelProps.effectiveMax();
        List<NotificationChannel> channels = List.of(
                new SmsGatewayNotificationChannel(legacyProps.notificationsUrl(), mapper),
                new TelegramBotNotificationChannel(tg.webhookUrl(), tg.botToken(), tg.chatId(), mapper),
                new MaxBotNotificationChannel(max.webhookUrl(), mapper),
                new GenericWebhookNotificationChannel(channelProps.webhookUrl(), mapper));
        return new NotificationDispatcher(channels, channelProps.channels());
    }

    @Bean
    public BarcodeProxyClient barcodeProxyClient(BarcodeProperties p) {
        return new HttpBarcodeProxyClient(p.baseUrl());
    }

    @Bean
    public JdbcCaseAuditListener jdbcCaseAuditListener(ObjectProvider<JdbcTemplate> jdbcProvider,
                                                       ServiceOrderRepository orders,
                                                       PartnerEmulatorClient partnerClient) {
        return new JdbcCaseAuditListener(jdbcProvider.getIfAvailable(), orders, partnerClient);
    }
}
