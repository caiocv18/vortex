package br.com.vortex.application.exception;

import br.com.vortex.application.service.AuthServiceClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * Erros que o próprio Spring MVC levanta antes de chegar a um controller (caminho sem handler, método não
 * suportado, corpo ilegível, parâmetro que não converte) são do cliente: saem com o status deles, nunca como 500.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@AutoConfigureRestTestClient
class FrameworkErrorStatusIntegrationTest {

    private static final ParameterizedTypeReference<Map<String, Object>> JSON_OBJECT = new ParameterizedTypeReference<>() {
    };

    @Autowired
    private RestTestClient client;

    @MockitoBean
    private AuthServiceClient authServiceClient;

    @BeforeEach
    void tokenValidatesAsUser() {
        when(authServiceClient.validateToken(anyString())).thenReturn(CompletableFuture.completedFuture(
                Map.of("valid", true, "username", "erros", "userId", "1", "roles", List.of("USER"))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/nao-existe", "/api/produtos/1/nao-existe", "/nao-existe"})
    void pathWithoutHandlerIsNotFound(String path) {
        EntityExchangeResult<Map<String, Object>> response = get(path);

        assertEquals(HttpStatus.NOT_FOUND, response.getStatus(), path);
        assertEquals("NOT_FOUND", response.getResponseBody().get("errorCode"));
        assertEquals("Recurso não encontrado", response.getResponseBody().get("message"));
    }

    @Test
    void nonNumericIdIsBadRequest() {
        EntityExchangeResult<Map<String, Object>> response = get("/api/produtos/abc");

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatus());
        assertEquals("INVALID_PARAMETER", response.getResponseBody().get("errorCode"));
    }

    @Test
    void unsupportedMethodIsMethodNotAllowed() {
        EntityExchangeResult<Map<String, Object>> response = client.delete().uri("/api/relatorios/produtos-por-tipo")
                .headers(h -> h.addAll(authorized())).exchange().returnResult(JSON_OBJECT);

        assertEquals(HttpStatus.METHOD_NOT_ALLOWED, response.getStatus());
        assertEquals("METHOD_NOT_ALLOWED", response.getResponseBody().get("errorCode"));
    }

    @Test
    void malformedJsonBodyIsBadRequest() {
        HttpHeaders headers = authorized();
        headers.setContentType(MediaType.APPLICATION_JSON);

        EntityExchangeResult<Map<String, Object>> response = client.post().uri("/api/tipos-produto")
                .headers(h -> h.addAll(headers)).body("{\"descricao\": ").exchange().returnResult(JSON_OBJECT);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatus());
        assertEquals("MALFORMED_REQUEST", response.getResponseBody().get("errorCode"));
    }

    private EntityExchangeResult<Map<String, Object>> get(String path) {
        return client.get().uri(path).headers(h -> h.addAll(authorized())).exchange().returnResult(JSON_OBJECT);
    }

    private static HttpHeaders authorized() {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth("token");
        return headers;
    }
}
