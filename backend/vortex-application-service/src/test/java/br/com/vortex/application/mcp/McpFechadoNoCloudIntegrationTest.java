package br.com.vortex.application.mcp;

import br.com.vortex.application.config.PostgresContainerSupport;
import br.com.vortex.application.service.AuthServiceClient;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcStreamableServerTransportProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * A demo pública com o servidor MCP ligado à força: desligado, qualquer teste de {@code /mcp} passaria sem provar
 * nada. A cadeia do {@code cloud} nega tudo fora de {@code /api/**} e {@code /health}, até para ADMIN.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.ai.mcp.server.enabled=true")
@ActiveProfiles({"cloud", "postgres"})
@AutoConfigureTestRestTemplate
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class McpFechadoNoCloudIntegrationTest extends PostgresContainerSupport {

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private ObjectProvider<WebMvcStreamableServerTransportProvider> transporte;

    @MockitoBean
    private AuthServiceClient authServiceClient;

    @DynamicPropertySource
    static void segredoForte(DynamicPropertyRegistry registry) {
        byte[] secret = new byte[48];
        new SecureRandom().nextBytes(secret);
        String jwtSecret = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        registry.add("JWT_SECRET", () -> jwtSecret);
    }

    @Test
    void nemOAdminEntra() {
        when(authServiceClient.validateToken("ADMIN")).thenReturn(CompletableFuture.completedFuture(
                Map.of("valid", true, "username", "cloud-test", "roles", List.of("ADMIN"))));

        assertThat(transporte.getIfAvailable()).as("o servidor tem de estar no ar").isNotNull();
        assertThat(McpHttp.initialize(rest, "/mcp", null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(McpHttp.initialize(rest, "/mcp", "ADMIN").getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }
}
