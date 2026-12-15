package ru.skycare.caseflow.application;

import org.springframework.stereotype.Service;
import ru.skycare.boardingpass.application.BoardingPassService;
import ru.skycare.boardingpass.domain.BoardingPass;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;
import ru.skycare.dcs.application.DcsService;
import ru.skycare.dcs.domain.DcsPassenger;
import ru.skycare.flight.domain.Flight;
import ru.skycare.flight.domain.FlightRepository;

/**
 * Сценарий «пассажир отсканировал талон»:
 * разобрать штрихкод BCBP → найти рейс → подтвердить регистрацию в DCS → открыть обращение → показать права.
 */
@Service
public class ScanService {
    private final BoardingPassService passes;
    private final FlightRepository flights;
    private final DcsService dcs;
    private final CaseRegistry registry;
    private final CaseQueryService query;

    public ScanService(BoardingPassService passes, FlightRepository flights, DcsService dcs,
                       CaseRegistry registry, CaseQueryService query) {
        this.passes = passes;
        this.flights = flights;
        this.dcs = dcs;
        this.registry = registry;
        this.query = query;
    }

    public CaseDetails scan(String barcode) {
        BoardingPass pass = passes.parse(barcode);
        Flight flight = flights.findByNumberAndDate(pass.carrier(), pass.flightNumber(), pass.flightDate())
                .orElseThrow(() -> new AppException(ErrorCode.FLIGHT_NOT_FOUND, "Рейс " + pass.flightNumber()
                        + " на " + pass.flightDate() + " не найден в системе"));
        DcsPassenger dcsPax = dcs.verifyCheckedIn(pass.flightNumber(), pass.flightDate(), pass.surname(), pass.pnr());
        BoardingPass enriched = (pass.phone() != null && !pass.phone().isBlank())
                ? pass
                : pass.withPhone(dcsPax.phone());
        return query.details(registry.openOrRenew(flight, enriched));
    }
}
