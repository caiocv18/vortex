package br.com.vortex.application.config.security;

import br.com.vortex.application.mcp.McpHttp;
import br.com.vortex.application.service.AuthServiceClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * O outro lado do {@link CloudProfileSecurityIntegrationTest}: no perfil {@code dev} Swagger, {@code /v3/api-docs},
 * console do H2 e {@code /api/test} continuam abertos sem token, porque o fechamento é só da nuvem, e o CORS segue
 * aceitando o frontend local. O H2 ganha um
 * nome próprio, para o import.sql não cair num banco que outro contexto da mesma JVM já semeou.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.datasource.url=jdbc:h2:mem:dev-open-endpoints-${random.uuid};DB_CLOSE_DELAY=-1")
@ActiveProfiles("dev")
@AutoConfigureRestTestClient
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DevProfileOpenEndpointsIntegrationTest {

    private static final String LOCAL_FRONTEND = "http://localhost:5173";

    @Autowired
    private RestTestClient client;

    @LocalServerPort
    private int port;

    @MockitoBean
    private AuthServiceClient authServiceClient;

    @ParameterizedTest
    @ValueSource(strings = {"/swagger-ui/index.html", "/v3/api-docs", "/h2-console/", "/api/test/public"})
    void devKeepsDocsConsoleAndTestEndpointsOpen(String path) {
        assertEquals(HttpStatus.OK, client.get().uri(path).exchange().returnResult(String.class).getStatus(), path);
    }

    /** O health do Actuator responde sem token; os detalhes (componentes) ficam fechados. */
    @Test
    void devExposesTheActuatorHealthWithoutDetails() {
        EntityExchangeResult<String> health = client.get().uri("/actuator/health").exchange()
                .returnResult(String.class);

        assertNotEquals(HttpStatus.NOT_FOUND, health.getStatus());
        assertTrue(health.getResponseBody().contains("\"status\""), health.getResponseBody());
        assertFalse(health.getResponseBody().contains("\"components\""), health.getResponseBody());
    }

    /**
     * O SecurityConfig local termina em {@code anyRequest().permitAll()}: qualquer endpoint do Actuator exposto
     * estaria aberto sem login. Só o health é exposto, então os outros nem existem: caminho sem handler responde 404.
     */
    @ParameterizedTest
    @ValueSource(strings = {"/actuator", "/actuator/env", "/actuator/metrics", "/actuator/info", "/actuator/beans",
            "/actuator/configprops", "/actuator/loggers", "/actuator/heapdump", "/actuator/threaddump"})
    void devExposesNoOtherActuatorEndpoint(String path) {
        assertEquals(HttpStatus.NOT_FOUND, client.get().uri(path).exchange().returnResult(String.class).getStatus(),
                path);
    }

    /** O dev liga o servidor MCP, mas não o abre. Só o 401 não bastaria: ele sai também com o servidor desligado. */
    @Test
    void devServesMcpOnlyWithAToken() {
        when(authServiceClient.validateToken("VIEWER")).thenReturn(CompletableFuture.completedFuture(
                Map.of("valid", true, "username", "dev-test", "roles", List.of("VIEWER"))));

        assertEquals(401, McpHttp.initialize(port, "/mcp", null));
        assertEquals(200, McpHttp.initialize(port, "/mcp", "VIEWER"));
    }

    /** A lista de origens do cloud não vaza para o dev: o frontend local continua passando no preflight. */
    @Test
    void devKeepsTheLocalFrontendOrigin() {
        HttpHeaders headers = new HttpHeaders();
        headers.setOrigin(LOCAL_FRONTEND);
        headers.setAccessControlRequestMethod(HttpMethod.POST);

        EntityExchangeResult<String> preflight = client.options().uri("/api/tipos-produto")
                .headers(h -> h.addAll(headers)).exchange().returnResult(String.class);

        assertEquals(HttpStatus.OK, preflight.getStatus());
        assertEquals(LOCAL_FRONTEND, preflight.getResponseHeaders().getAccessControlAllowOrigin());
    }
}
