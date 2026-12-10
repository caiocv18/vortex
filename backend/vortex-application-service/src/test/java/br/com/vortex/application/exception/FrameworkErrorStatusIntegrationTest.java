package br.com.vortex.application.exception;

import br.com.vortex.application.service.AuthServiceClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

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
@AutoConfigureTestRestTemplate
class FrameworkErrorStatusIntegrationTest {

    private static final ParameterizedTypeReference<Map<String, Object>> JSON_OBJECT = new ParameterizedTypeReference<>() {
    };

    @Autowired
    private TestRestTemplate restTemplate;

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
        ResponseEntity<Map<String, Object>> response = get(path);

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode(), path);
        assertEquals("NOT_FOUND", response.getBody().get("errorCode"));
        assertEquals("Recurso não encontrado", response.getBody().get("message"));
    }

    @Test
    void nonNumericIdIsBadRequest() {
        ResponseEntity<Map<String, Object>> response = get("/api/produtos/abc");

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("INVALID_PARAMETER", response.getBody().get("errorCode"));
    }

    @Test
    void unsupportedMethodIsMethodNotAllowed() {
        ResponseEntity<Map<String, Object>> response = restTemplate.exchange("/api/relatorios/produtos-por-tipo",
                HttpMethod.DELETE, new HttpEntity<>(authorized()), JSON_OBJECT);

        assertEquals(HttpStatus.METHOD_NOT_ALLOWED, response.getStatusCode());
        assertEquals("METHOD_NOT_ALLOWED", response.getBody().get("errorCode"));
    }

    @Test
    void malformedJsonBodyIsBadRequest() {
        HttpHeaders headers = authorized();
        headers.setContentType(MediaType.APPLICATION_JSON);

        ResponseEntity<Map<String, Object>> response = restTemplate.exchange("/api/tipos-produto", HttpMethod.POST,
                new HttpEntity<>("{\"descricao\": ", headers), JSON_OBJECT);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("MALFORMED_REQUEST", response.getBody().get("errorCode"));
    }

    private ResponseEntity<Map<String, Object>> get(String path) {
        return restTemplate.exchange(path, HttpMethod.GET, new HttpEntity<>(authorized()), JSON_OBJECT);
    }

    private static HttpHeaders authorized() {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth("token");
        return headers;
    }
}
