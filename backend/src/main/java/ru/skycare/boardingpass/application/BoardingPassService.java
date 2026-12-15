package ru.skycare.boardingpass.application;

import java.time.Clock;
import java.time.LocalDate;
import org.springframework.stereotype.Service;
import ru.skycare.boardingpass.domain.BoardingPass;

@Service
public class BoardingPassService {
    private final BoardingPassParser parser;
    private final Clock clock;

    public BoardingPassService(BoardingPassParser parser, Clock clock) {
        this.parser = parser;
        this.clock = clock;
    }

    public BoardingPass parse(String barcode) {
        return parser.parse(barcode, LocalDate.now(clock));
    }
}
