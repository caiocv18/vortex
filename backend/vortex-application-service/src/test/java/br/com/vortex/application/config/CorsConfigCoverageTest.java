package br.com.vortex.application.config;

import org.junit.jupiter.api.Test;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A lista de origens do {@link CorsConfig}: itens em branco e espaços saem, e uma lista que fica vazia não registra
 * configuração nenhuma (o navegador recusa toda chamada de outra origem).
 */
class CorsConfigCoverageTest {

    private final CorsConfig corsConfig = new CorsConfig();

    @Test
    void trimsOriginsAndDropsBlankEntries() {
        UrlBasedCorsConfigurationSource source = corsConfig.corsConfigurationSource(
                new String[] {" http://localhost:5173 ", "", "   ", "https://demo.example"});

        CorsConfiguration configuration = source.getCorsConfigurations().get("/**");

        assertNotNull(configuration);
        assertEquals(List.of("http://localhost:5173", "https://demo.example"), configuration.getAllowedOrigins());
        assertEquals(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS", "PATCH"), configuration.getAllowedMethods());
        assertEquals(List.of("*"), configuration.getAllowedHeaders());
        assertEquals(List.of("Authorization"), configuration.getExposedHeaders());
        assertFalse(configuration.getAllowCredentials());
    }

    @Test
    void registersNothingWhenEveryOriginIsBlank() {
        UrlBasedCorsConfigurationSource source = corsConfig.corsConfigurationSource(new String[] {"", "  "});

        assertTrue(source.getCorsConfigurations().isEmpty());
    }

    @Test
    void registersNothingForAnEmptyList() {
        UrlBasedCorsConfigurationSource source = corsConfig.corsConfigurationSource(new String[0]);

        assertTrue(source.getCorsConfigurations().isEmpty());
    }
}
