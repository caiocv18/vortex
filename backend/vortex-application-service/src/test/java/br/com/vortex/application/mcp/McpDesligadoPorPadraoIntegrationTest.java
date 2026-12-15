package br.com.vortex.application.mcp;

import br.com.vortex.application.service.AuthServiceClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/** Sem {@code VORTEX_MCP_ENABLED} a base não sobe o servidor: com token válido, {@code /mcp} não existe. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@AutoConfigureTestRestTemplate
class McpDesligadoPorPadraoIntegrationTest {

    @Autowired
    private TestRestTemplate rest;

    @MockitoBean
    private AuthServiceClient authServiceClient;

    @Test
    void aRotaNaoExiste() {
        when(authServiceClient.validateToken("ADMIN")).thenReturn(CompletableFuture.completedFuture(
                Map.of("valid", true, "username", "mcp-test", "roles", List.of("ADMIN"))));

        assertThat(McpHttp.initialize(rest, "/mcp", "ADMIN").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(McpHttp.initialize(rest, "/mcp", null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
}
