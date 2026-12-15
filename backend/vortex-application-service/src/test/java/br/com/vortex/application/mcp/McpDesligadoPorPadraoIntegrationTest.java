package br.com.vortex.application.mcp;

import br.com.vortex.application.service.AuthServiceClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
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
class McpDesligadoPorPadraoIntegrationTest {

    @LocalServerPort
    private int porta;

    @MockitoBean
    private AuthServiceClient authServiceClient;

    @Test
    void aRotaNaoExiste() {
        when(authServiceClient.validateToken("ADMIN")).thenReturn(CompletableFuture.completedFuture(
                Map.of("valid", true, "username", "mcp-test", "roles", List.of("ADMIN"))));

        assertThat(McpHttp.initialize(porta, "/mcp", "ADMIN")).isEqualTo(404);
        assertThat(McpHttp.initialize(porta, "/mcp", null)).isEqualTo(401);
    }
}
