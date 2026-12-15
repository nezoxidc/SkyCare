package ru.skycare.report.infra;

import ru.skycare.report.domain.OperationsRepository;
import ru.skycare.report.domain.OperationsSnapshot;

public class InMemoryOperationsRepository implements OperationsRepository {
    @Override
    public OperationsSnapshot snapshot() {
        return OperationsSnapshot.empty();
    }
}
