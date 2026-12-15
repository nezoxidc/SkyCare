package ru.skycare.boardingpass.application;

import java.time.LocalDate;
import ru.skycare.boardingpass.domain.BoardingPass;

/** Порт разбора штрихкода. today нужен, потому что в BCBP записан только день года, без года. */
public interface BoardingPassParser {
    BoardingPass parse(String barcode, LocalDate today);
}
