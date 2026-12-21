package ru.skycare.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Настройка CORS для MVP: позволяет веб-фронтенду (в том числе открытому с localhost или file://)
 * обращаться к API бэкенда с заголовком Authorization.
 */
@Configuration
public class CorsConfig implements WebMvcConfigurer {

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                .allowedOriginPatterns("*")
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                .allowedHeaders("Authorization", "Content-Type", "Accept", "X-Request-Id", "X-Api-Key")
                .exposedHeaders("X-Total-Count", "X-Has-More")
                .maxAge(3600);
    }
}
