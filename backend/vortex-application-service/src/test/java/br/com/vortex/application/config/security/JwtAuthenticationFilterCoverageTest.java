package br.com.vortex.application.config.security;

import br.com.vortex.application.service.AuthServiceClient;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetails;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * O {@link JwtAuthenticationFilter} sem contexto Spring: quando consulta o serviço de autorização, o que faz com a
 * resposta (nula, inválida, sem username, com erro) e quais caminhos ele nem olha. A requisição sempre segue na cadeia.
 */
class JwtAuthenticationFilterCoverageTest {

    private final AuthServiceClient authServiceClient = mock(AuthServiceClient.class);
    private final JwtAuthenticationFilter filter = new JwtAuthenticationFilter(authServiceClient);

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void authenticatesWithTheUsernameAndRolesOfAValidToken() throws ServletException, IOException {
        when(authServiceClient.validateToken("abc")).thenReturn(CompletableFuture.completedFuture(
                Map.of("valid", true, "username", "ana", "email", "ana@vortex.dev", "roles", List.of("ADMIN"))));

        MockFilterChain chain = filter(request("/api/produtos", "Bearer abc"));

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        assertEquals("ana", authentication.getPrincipal());
        assertEquals(List.of("ROLE_ADMIN"), authorities(authentication));
        assertInstanceOf(WebAuthenticationDetails.class, authentication.getDetails());
        assertNotNull(chain.getRequest());
    }

    @Test
    void fallsBackToTheEmailWhenTheUsernameIsMissing() throws ServletException, IOException {
        when(authServiceClient.validateToken("abc")).thenReturn(CompletableFuture.completedFuture(
                Map.of("valid", true, "email", "ana@vortex.dev", "roles", List.of("USER"))));

        filter(request("/api/produtos", "Bearer abc"));

        assertEquals("ana@vortex.dev", SecurityContextHolder.getContext().getAuthentication().getPrincipal());
    }

    @Test
    void grantsNoAuthorityWhenTheResponseCarriesNoRoles() throws ServletException, IOException {
        when(authServiceClient.validateToken("abc")).thenReturn(CompletableFuture.completedFuture(
                Map.of("valid", true, "username", "ana")));

        filter(request("/api/produtos", "Bearer abc"));

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        assertEquals("ana", authentication.getPrincipal());
        assertTrue(authentication.getAuthorities().isEmpty());
    }

    @Test
    void leavesTheRequestAnonymousWhenTheTokenIsInvalid() throws ServletException, IOException {
        when(authServiceClient.validateToken("abc")).thenReturn(CompletableFuture.completedFuture(
                Map.of("valid", false)));

        MockFilterChain chain = filter(request("/api/produtos", "Bearer abc"));

        assertNull(SecurityContextHolder.getContext().getAuthentication());
        assertNotNull(chain.getRequest());
    }

    @Test
    void leavesTheRequestAnonymousWhenTheValidationResponseIsNull() throws ServletException, IOException {
        when(authServiceClient.validateToken("abc")).thenReturn(CompletableFuture.completedFuture(null));

        MockFilterChain chain = filter(request("/api/produtos", "Bearer abc"));

        verify(authServiceClient).validateToken("abc");
        assertNull(SecurityContextHolder.getContext().getAuthentication());
        assertNotNull(chain.getRequest());
    }

    @Test
    void swallowsAValidationFailureAndContinuesAnonymously() throws ServletException, IOException {
        when(authServiceClient.validateToken("abc"))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("auth fora")));

        MockFilterChain chain = filter(request("/api/produtos", "Bearer abc"));

        assertNull(SecurityContextHolder.getContext().getAuthentication());
        assertNotNull(chain.getRequest());
    }

    @Test
    void ignoresAnAuthorizationHeaderThatIsNotBearer() throws ServletException, IOException {
        MockFilterChain chain = filter(request("/api/produtos", "Basic YW5hOnNlbmhh"));

        verify(authServiceClient, never()).validateToken(anyString());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
        assertNotNull(chain.getRequest());
    }

    @Test
    void ignoresARequestWithoutAuthorizationHeader() throws ServletException, IOException {
        MockFilterChain chain = filter(request("/api/produtos", null));

        verify(authServiceClient, never()).validateToken(anyString());
        assertNotNull(chain.getRequest());
    }

    @Test
    void keepsAnAuthenticationAlreadyInTheContext() throws ServletException, IOException {
        TestingAuthenticationToken existing = new TestingAuthenticationToken("bia", null, "ROLE_USER");
        SecurityContextHolder.getContext().setAuthentication(existing);

        filter(request("/api/produtos", "Bearer abc"));

        verify(authServiceClient, never()).validateToken(anyString());
        assertSame(existing, SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void skipsPublicPaths() throws ServletException, IOException {
        for (String path : List.of("/api/public/info", "/swagger-ui/index.html", "/v3/api-docs", "/health",
                "/actuator/health")) {
            MockFilterChain chain = filter(request(path, "Bearer abc"));

            assertNotNull(chain.getRequest(), path);
        }

        verify(authServiceClient, never()).validateToken(anyString());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void filtersPathsThatOnlyResemblePublicOnes() throws ServletException {
        assertTrue(filter.shouldNotFilter(request("/api/public/x", null)));
        assertFalse(filter.shouldNotFilter(request("/api/publico", null)));
        assertFalse(filter.shouldNotFilter(request("/health/details", null)));
        assertFalse(filter.shouldNotFilter(request("/actuator/health/liveness", null)));
    }

    private MockFilterChain filter(MockHttpServletRequest request) throws ServletException, IOException {
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        return chain;
    }

    private static MockHttpServletRequest request(String path, String authorization) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        if (authorization != null) {
            request.addHeader("Authorization", authorization);
        }
        return request;
    }

    private static List<String> authorities(Authentication authentication) {
        return authentication.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList();
    }
}
