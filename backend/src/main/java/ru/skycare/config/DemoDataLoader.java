package ru.skycare.config;

import java.time.LocalDate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import ru.skycare.auth.domain.Role;
import ru.skycare.auth.domain.User;
import ru.skycare.auth.domain.UserRepository;
import ru.skycare.common.time.MoscowTime;
import ru.skycare.dcs.domain.DcsClient;
import ru.skycare.dcs.domain.DcsPassenger;
import ru.skycare.dcs.domain.DcsProvider;
import ru.skycare.flight.domain.DelaySource;
import ru.skycare.flight.domain.Flight;
import ru.skycare.flight.domain.FlightRepository;
import ru.skycare.partner.hotel.domain.Hotel;
import ru.skycare.partner.hotel.domain.HotelRepository;
import ru.skycare.partner.hotel.domain.QuotaRepository;

/** Демо-данные: только в профиле «demo». В проде данные приходят из миграций и внешних интеграций (DCS, FIDS). */
@Component
@Profile("demo")
public class DemoDataLoader implements CommandLineRunner {
    private final FlightRepository flights;
    private final HotelRepository hotels;
    private final QuotaRepository quotas;
    private final UserRepository users;
    private final DcsClient dcs;
    private final ObjectProvider<JdbcTemplate> jdbcProvider;
    private final String adminPassword;
    private final String airlinePassword;

    public DemoDataLoader(FlightRepository flights, HotelRepository hotels, QuotaRepository quotas,
                          UserRepository users, DcsClient dcs) {
        this(flights, hotels, quotas, users, dcs, null, "skycare_admin", "skycare_airline");
    }

    @Autowired
    public DemoDataLoader(FlightRepository flights, HotelRepository hotels, QuotaRepository quotas,
                          UserRepository users, DcsClient dcs, ObjectProvider<JdbcTemplate> jdbcProvider,
                          @Value("${skycare.auth.admin-password:skycare_admin}") String adminPassword,
                          @Value("${skycare.auth.airline-password:skycare_airline}") String airlinePassword) {
        this.flights = flights;
        this.hotels = hotels;
        this.quotas = quotas;
        this.users = users;
        this.dcs = dcs;
        this.jdbcProvider = jdbcProvider;
        this.adminPassword = (adminPassword == null || adminPassword.isBlank()) ? "skycare_admin" : adminPassword;
        this.airlinePassword = (airlinePassword == null || airlinePassword.isBlank()) ? "skycare_airline" : airlinePassword;
    }

    @Override
    public void run(String... args) {
        LocalDate d = LocalDate.of(2026, 10, 20);

        // В режиме без PostgreSQL (in-memory / тесты) заполняем демо-рейсы и демо-манифест.
        // При подключении к реальной PostgreSQL рейсы берутся напрямую из таблицы flights.
        if (jdbcProvider == null || jdbcProvider.getIfAvailable() == null) {
            Flight delayed = new Flight("FL-1001", "SU", "SU1234", d, "LED", "SVO", d.atTime(14, 30));
            delayed.applyDelay(d.atTime(23, 10), DelaySource.MANUAL);
            flights.save(delayed);

            flights.save(new Flight("FL-1002", "SU", "SU1500", d, "SVO", "LED", d.atTime(18, 0)));

            Flight night = new Flight("FL-1003", "SU", "SU2100", d, "LED", "KGD", d.atTime(22, 30));
            night.applyDelay(d.plusDays(1).atTime(5, 0), DelaySource.MANUAL);
            flights.save(night);

            dcs.register(new DcsPassenger("SU1234", d, "IVANOV", "IVAN", "ABC1234", "12A", true, DcsProvider.ASTRA_DCS, "+79161000001"));
            dcs.register(new DcsPassenger("SU1234", d, "PETROV", "OLEG", "PTR2222", "13B", true, DcsProvider.ASTRA_DCS, "+79161000002"));
            dcs.register(new DcsPassenger("SU1234", d, "PETROVA", "ANNA", "PET1234", "14C", true, DcsProvider.ASTRA_DCS, "+79161000003"));
            dcs.register(new DcsPassenger("SU1500", d, "SIDOROV", "PETR", "QWE1111", "10A", true, DcsProvider.LEONARDO, "+79161000004"));
            dcs.register(new DcsPassenger("SU1500", d, "SOKOLOV", "DMITRY", "LED1500", "4A", true, DcsProvider.LEONARDO, "+79161000005"));
            dcs.register(new DcsPassenger("SU2100", d, "NIGHT", "MAN", "NGT0001", "1A", true, DcsProvider.ASTRA_DCS, "+79161000006"));
            dcs.register(new DcsPassenger("SU2100", d, "MOROZOVA", "DARIA", "KGD2100", "7C", true, DcsProvider.ASTRA_DCS, "+79161000007"));
        }

        hotels.save(new Hotel("HT-01", "Аэро Плаза", "Шоссейная ул., 2", 1.2, "+7 812 000-00-00"));
        quotas.updateTotal("HT-01", d, 5);
        LocalDate today = MoscowTime.today();
        for (int offset = -1; offset <= 30; offset++) {
            LocalDate day = today.plusDays(offset);
            if (!day.equals(d)) {
                quotas.updateTotal("HT-01", day, 50);
            }
        }

        // Роли персонала в приложении (по схемам C4/C2): сотрудник авиакомпании и администратор (+ служебные terminal / s7dcs).
        // Пароли персонала берутся из skycare.auth.admin-password / skycare.auth.airline-password.
        users.save(new User("U-1", "terminal", "demo", Role.PASSENGER_TERMINAL, "Терминал самообслуживания T1", null));
        users.save(new User("U-2", "airline", airlinePassword, Role.AIRLINE_STAFF, "Сотрудник авиакомпании", null));
        users.save(new User("U-6", "admin", adminPassword, Role.ADMIN, "Администратор SkyCare", null));
        users.save(new User("U-7", "s7dcs", "demo", Role.DCS_PROVIDER, "Поставщик данных S7 DCS", "S7-DCS"));
    }
}
