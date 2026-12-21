package ru.skycare.admin.application;

/** Порт проксирования рендера штрихкодов (PDF417, QR, Aztec) во внешний сервис/эмулятор. */
public interface BarcodeProxyClient {
    byte[] renderPng(String format, String data);
}
