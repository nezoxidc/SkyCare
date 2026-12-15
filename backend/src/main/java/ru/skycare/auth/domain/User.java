package ru.skycare.auth.domain;

/** Пользователь системы. partnerId связывает роль партнёра с его организацией (отель HT-01 и т. п.). */
public record User(String id, String login, String password, Role role, String displayName, String partnerId) {}
