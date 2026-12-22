package ru.skycare.admin.infra;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.skycare.admin.application.BarcodeProxyClient;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;

/** HTTP-клиент прокси к сервису рендера штрихкодов эмулятора (GET /api/barcodes/render). */
public class HttpBarcodeProxyClient implements BarcodeProxyClient {
    private static final Logger log = LoggerFactory.getLogger(HttpBarcodeProxyClient.class);

    private final String baseUrl;
    private final HttpClient http;

    public HttpBarcodeProxyClient(String baseUrl) {
        this(baseUrl, HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(3))
                .build());
    }

    public HttpBarcodeProxyClient(String baseUrl, HttpClient http) {
        String trimmed = baseUrl == null ? "" : baseUrl.trim().replaceAll("/+$", "");
        this.baseUrl = trimmed.isEmpty() ? null : trimmed;
        this.http = http;
    }

    @Override
    public byte[] renderPng(String format, String data) {
        if (baseUrl == null) {
            throw new AppException(ErrorCode.SERVICE_UNAVAILABLE,
                    "Сервис генерации штрихкодов не настроен (skycare.barcodes.base-url пуст)");
        }
        String url = baseUrl + "/api/barcodes/render?format="
                + URLEncoder.encode(format, StandardCharsets.UTF_8)
                + "&data="
                + URLEncoder.encode(data, StandardCharsets.UTF_8);
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("Accept", "image/png")
                    .GET()
                    .build();
            HttpResponse<byte[]> resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() == 400) {
                throw new AppException(ErrorCode.BAD_REQUEST,
                        "Некорректные параметры генерации штрихкода (" + format + ")");
            }
            if (resp.statusCode() != 200 || resp.body() == null || resp.body().length == 0) {
                log.warn("Barcode proxy returned HTTP {} from {}", resp.statusCode(), baseUrl);
                throw new AppException(ErrorCode.SERVICE_UNAVAILABLE,
                        "Сервис генерации штрихкодов вернул HTTP " + resp.statusCode());
            }
            return resp.body();
        } catch (AppException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AppException(ErrorCode.SERVICE_UNAVAILABLE, "Запрос к сервису штрихкодов прерван");
        } catch (Exception e) {
            log.warn("Barcode proxy unavailable ({}): {}", baseUrl, e.getMessage());
            throw new AppException(ErrorCode.SERVICE_UNAVAILABLE, "Сервис генерации штрихкодов недоступен");
        }
    }
}
