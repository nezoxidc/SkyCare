package ru.skycare.flight.domain;

import java.util.List;

/** Страница результатов поиска рейсов с общим числом совпадений и флагом наличия следующих страниц. */
public record FlightPage(List<Flight> items, long totalCount, boolean hasMore) {}
