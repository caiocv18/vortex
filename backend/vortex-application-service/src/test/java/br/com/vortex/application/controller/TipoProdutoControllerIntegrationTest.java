package br.com.vortex.application.controller;

import br.com.vortex.application.dto.TipoProdutoDTO;
import br.com.vortex.application.service.AuthServiceClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Testa a API de tipos de produto pela porta HTTP, com a cadeia de segurança real: as rotas
 * /api/** exigem um Bearer token, que o JwtAuthenticationFilter valida no serviço de autorização.
 * Só a chamada remota ({@link AuthServiceClient}) é simulada, com a resposta do validate-token.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@AutoConfigureRestTestClient
class TipoProdutoControllerIntegrationTest {

    private static final String TEST_TOKEN = "integration-test-token";

    @Autowired
    private RestTestClient client;

    @MockitoBean
    private AuthServiceClient authServiceClient;

    @BeforeEach
    void authServiceAcceptsTheTestToken() {
        Map<String, Object> validation = Map.of(
                "valid", true,
                "username", "integration-test",
                "email", "integration-test@vortex.dev",
                "roles", List.of("USER"),
                "userId", "1");
        when(authServiceClient.validateToken(TEST_TOKEN)).thenReturn(CompletableFuture.completedFuture(validation));
    }

    @Test
    void testCreateTipoProduto() {
        // Arrange
        TipoProdutoDTO tipoProdutoDTO = new TipoProdutoDTO();
        tipoProdutoDTO.setNome("Teste Integração");

        // Act
        EntityExchangeResult<TipoProdutoDTO> response = client.post()
                .uri("/api/tipos-produto")
                .headers(h -> h.addAll(authenticated()))
                .body(tipoProdutoDTO)
                .exchange()
                .returnResult(TipoProdutoDTO.class);

        // Assert
        assertEquals(HttpStatus.CREATED, response.getStatus());
        assertNotNull(response.getResponseBody());
        assertNotNull(response.getResponseBody().getId());
        assertEquals("Teste Integração", response.getResponseBody().getNome());
    }

    @Test
    void testGetTipoProdutoById() {
        // Arrange - First create a tipo produto
        TipoProdutoDTO tipoProdutoDTO = new TipoProdutoDTO();
        tipoProdutoDTO.setNome("Teste Get By ID");
        EntityExchangeResult<TipoProdutoDTO> createResponse = client.post()
                .uri("/api/tipos-produto")
                .headers(h -> h.addAll(authenticated()))
                .body(tipoProdutoDTO)
                .exchange()
                .returnResult(TipoProdutoDTO.class);

        assertNotNull(createResponse.getResponseBody());
        Long id = createResponse.getResponseBody().getId();

        // Act
        EntityExchangeResult<TipoProdutoDTO> response = client.get()
                .uri("/api/tipos-produto/{id}", id)
                .headers(h -> h.addAll(authenticated()))
                .exchange()
                .returnResult(TipoProdutoDTO.class);

        // Assert
        assertEquals(HttpStatus.OK, response.getStatus());
        assertNotNull(response.getResponseBody());
        assertEquals(id, response.getResponseBody().getId());
        assertEquals("Teste Get By ID", response.getResponseBody().getNome());
    }

    @Test
    void testCreateTipoProdutoWithoutTokenIsUnauthorized() {
        TipoProdutoDTO tipoProdutoDTO = new TipoProdutoDTO();
        tipoProdutoDTO.setNome("Teste Sem Token");

        EntityExchangeResult<String> response = client.post()
                .uri("/api/tipos-produto")
                .body(tipoProdutoDTO)
                .exchange()
                .returnResult(String.class);

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatus());
        verify(authServiceClient, never()).validateToken(anyString());
    }

    @Test
    void testTokenRejectedByAuthServiceIsUnauthorized() {
        when(authServiceClient.validateToken("rejected-token"))
                .thenReturn(CompletableFuture.completedFuture(Map.of("valid", false)));
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth("rejected-token");

        EntityExchangeResult<String> response = client.get()
                .uri("/api/tipos-produto")
                .headers(h -> h.addAll(headers))
                .exchange()
                .returnResult(String.class);

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatus());
    }

    private static HttpHeaders authenticated() {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(TEST_TOKEN);
        return headers;
    }
}
