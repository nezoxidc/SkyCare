package ru.skycare;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import ru.skycare.auth.application.AccessControl;
import ru.skycare.auth.application.AuthService;
import ru.skycare.auth.infra.InMemoryAccessTokenRepository;
import ru.skycare.auth.infra.InMemoryUserRepository;
import ru.skycare.boardingpass.application.BoardingPassService;
import ru.skycare.boardingpass.infra.BcbpParser;
import ru.skycare.caseflow.application.CaseAccessService;
import ru.skycare.caseflow.application.CaseFlightCounter;
import ru.skycare.caseflow.application.CaseLookup;
import ru.skycare.caseflow.application.CaseQueryService;
import ru.skycare.caseflow.application.CaseRegistry;
import ru.skycare.caseflow.application.CaseSettings;
import ru.skycare.caseflow.application.DelayRecalculationService;
import ru.skycare.caseflow.application.OrderingService;
import ru.skycare.caseflow.application.ProvisionerRegistry;
import ru.skycare.caseflow.application.ScanService;
import ru.skycare.caseflow.application.ServiceIssuer;
import ru.skycare.caseflow.application.ServiceOrderService;
import ru.skycare.caseflow.application.VerifyService;
import ru.skycare.caseflow.domain.CaseEvents;
import ru.skycare.caseflow.domain.ServiceOrderEvents;
import ru.skycare.caseflow.infra.InMemoryCaseRepository;
import ru.skycare.caseflow.infra.InMemoryServiceOrderRepository;
import ru.skycare.common.id.Sequences;
import ru.skycare.config.DemoDataLoader;
import ru.skycare.dcs.application.DcsIngestService;
import ru.skycare.dcs.application.DcsService;
import ru.skycare.dcs.infra.InMemoryDcsClient;
import ru.skycare.dcs.infra.InMemoryIngestRepository;
import ru.skycare.entitlement.application.EntitlementService;
import ru.skycare.entitlement.domain.BaggageEntitlementPolicy;
import ru.skycare.entitlement.domain.HotelEntitlementPolicy;
import ru.skycare.entitlement.domain.Rules;
import ru.skycare.entitlement.domain.TransferEntitlementPolicy;
import ru.skycare.flight.application.FlightService;
import ru.skycare.flight.domain.FlightEvents;
import ru.skycare.flight.infra.InMemoryFlightRepository;
import ru.skycare.journal.application.JournalListener;
import ru.skycare.journal.application.JournalService;
import ru.skycare.journal.infra.InMemoryJournalRepository;
import ru.skycare.partner.baggage.application.BaggageProvisioner;
import ru.skycare.partner.hotel.application.HotelBookingService;
import ru.skycare.partner.hotel.application.HotelProvisioner;
import ru.skycare.partner.hotel.application.HotelQuotaService;
import ru.skycare.partner.hotel.domain.HotelEvents;
import ru.skycare.partner.hotel.infra.InMemoryHotelRepository;
import ru.skycare.partner.hotel.infra.InMemoryQuotaRepository;
import ru.skycare.partner.transfer.application.TransferProvisioner;
import ru.skycare.report.application.ReportService;

/**
 * Ручная сборка всего приложения без Spring (то, что в рантайме делает контейнер).
 * Каждый тест получает свежий экземпляр с демо-данными.
 */
public final class TestApp {
    public static final Rules RULES = new Rules("fap82-p99-v1", 480, 360, 120, 22, 6);

    public final MutableClock clock = new MutableClock(Instant.parse("2026-10-20T15:02:11Z"));
    public final TestEvents events = new TestEvents();

    public final InMemoryFlightRepository flights = new InMemoryFlightRepository();
    public final InMemoryCaseRepository cases = new InMemoryCaseRepository();
    public final InMemoryServiceOrderRepository orders = new InMemoryServiceOrderRepository();
    public final InMemoryQuotaRepository quotas = new InMemoryQuotaRepository();
    public final InMemoryHotelRepository hotels = new InMemoryHotelRepository();
    public final InMemoryDcsClient dcs = new InMemoryDcsClient();
    public final InMemoryIngestRepository ingestRepo = new InMemoryIngestRepository();

    public final AuthService auth;
    public final AccessControl access;
    public final DcsService dcsService;
    public final DcsIngestService ingestService;
    public final ScanService scans;
    public final CaseQueryService query;
    public final CaseAccessService caseAccess;
    public final OrderingService ordering;
    public final ServiceOrderService lifecycle;
    public final VerifyService verifier;
    public final FlightService flightService;
    public final HotelQuotaService quotaService;
    public final HotelBookingService bookings;
    public final JournalService journal;
    public final ReportService reports;
    public final CaseFlightCounter counter;

    public TestApp() {
        Sequences ids = new Sequences();
        InMemoryUserRepository users = new InMemoryUserRepository();
        InMemoryAccessTokenRepository tokens = new InMemoryAccessTokenRepository();
        new DemoDataLoader(flights, hotels, quotas, users, dcs).run();

        auth = new AuthService(users, tokens);
        access = new AccessControl(tokens);
        dcsService = new DcsService(dcs, ingestRepo);
        ingestService = new DcsIngestService(ingestRepo, dcs, flights);

        EntitlementService entitlements = new EntitlementService(RULES, List.of(new HotelEntitlementPolicy(RULES),
                new TransferEntitlementPolicy(RULES), new BaggageEntitlementPolicy(RULES)));
        BoardingPassService passes = new BoardingPassService(new BcbpParser(), clock);
        CaseLookup lookup = new CaseLookup(cases, flights);
        query = new CaseQueryService(lookup, orders, entitlements);
        CaseRegistry registry = new CaseRegistry(cases, new CaseSettings(Duration.ofMinutes(30)), ids, clock, events);
        scans = new ScanService(passes, flights, dcsService, registry, query);
        caseAccess = new CaseAccessService(access, cases, clock);

        ProvisionerRegistry provisioners = new ProvisionerRegistry(List.of(
                new HotelProvisioner(hotels, quotas), new TransferProvisioner(), new BaggageProvisioner()));
        ServiceIssuer issuer = new ServiceIssuer(entitlements, orders, provisioners, ids, clock, events);
        lifecycle = new ServiceOrderService(orders, lookup, provisioners, events, clock);
        ordering = new OrderingService(lookup, issuer, lifecycle, orders, entitlements, query);
        verifier = new VerifyService(passes, flights, cases, orders, entitlements, events);
        flightService = new FlightService(flights, events);
        quotaService = new HotelQuotaService(hotels, quotas, events);
        bookings = new HotelBookingService(hotels, orders, lookup);
        journal = new JournalService(new InMemoryJournalRepository(), ids, clock);
        reports = new ReportService(flights, cases, orders);
        counter = new CaseFlightCounter(cases);

        // подписчики — в том же порядке, что @Order в приложении: журнал (10), затем пересчёт прав (20)
        JournalListener jl = new JournalListener(journal);
        events.on(CaseEvents.CaseCreated.class, jl::on);
        events.on(ServiceOrderEvents.ServiceIssued.class, jl::on);
        events.on(ServiceOrderEvents.ServiceManualRequired.class, jl::on);
        events.on(ServiceOrderEvents.ServiceRedeemed.class, jl::on);
        events.on(ServiceOrderEvents.ServiceCompleted.class, jl::on);
        events.on(ServiceOrderEvents.ServiceCancelled.class, jl::on);
        events.on(ServiceOrderEvents.VerifyPerformed.class, jl::on);
        events.on(FlightEvents.FlightDelayUpdated.class, jl::on);
        events.on(FlightEvents.FlightUploaded.class, jl::on);
        events.on(FlightEvents.FlightsImported.class, jl::on);
        events.on(HotelEvents.QuotaUpdated.class, jl::on);
        DelayRecalculationService recalculation = new DelayRecalculationService(lookup, cases, orders, entitlements,
                lifecycle);
        events.on(FlightEvents.FlightDelayUpdated.class, recalculation::onDelayUpdated);
    }
}
