package ru.skycare.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Описание API для Swagger UI. Кнопка Authorize принимает Bearer-токен либо X-Api-Key поставщика DCS. */
@Configuration
public class OpenApiConfig {
    private static final String BEARER = "bearer";
    private static final String DCS_KEY = "dcsApiKey";

    @Bean
    public OpenAPI openApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("SkyCare API")
                        .version("0.3.0-mvp")
                        .description("Контракт MVP v1 + шлюз приёма потока DCS (PostgreSQL). "
                                + "Поля JSON в snake_case, время ISO-8601 без зоны, перечисления в нижнем регистре. "
                                + "Для эндпоинтов /api/v1/integrations/dcs/* передавайте заголовок X-Api-Key или Bearer-токен."))
                .components(new Components()
                        .addSecuritySchemes(BEARER, new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .description("Токен из POST /api/v1/auth/login либо case_token из ответа скана"))
                        .addSecuritySchemes(DCS_KEY, new SecurityScheme()
                                .type(SecurityScheme.Type.APIKEY)
                                .in(SecurityScheme.In.HEADER)
                                .name("X-Api-Key")
                                .description("Ключ поставщика DCS (задаётся в SKYCARE_DCS_API_KEY)")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER))
                .addSecurityItem(new SecurityRequirement().addList(DCS_KEY));
    }
}
