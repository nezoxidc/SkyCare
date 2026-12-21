package ru.skycare.dcs.domain;

import java.util.List;

/** Страница результатов поиска посадочных талонов с общим количеством и флагом наличия следующих записей. */
public record StoredCheckInPage(List<StoredCheckIn> items, long totalCount, boolean hasMore) {}
