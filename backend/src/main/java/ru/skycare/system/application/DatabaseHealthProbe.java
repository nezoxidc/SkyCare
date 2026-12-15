package ru.skycare.system.application;

/** Проверка доступности БД без привязки web-слоя к JDBC/infra. */
public interface DatabaseHealthProbe {
    Result check();

    record Result(boolean up, String mode) {}
}
