package br.com.vortex.authorization.resource;

import br.com.vortex.authorization.dto.ApiResponse;
import br.com.vortex.authorization.dto.ForgotPasswordRequest;
import br.com.vortex.authorization.dto.ValidateTokenRequest;
import br.com.vortex.authorization.dto.ValidateTokenResponse;
import br.com.vortex.authorization.service.AuthService;
import br.com.vortex.authorization.util.TestDataBuilder;
import io.vertx.core.http.HttpConnection;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.net.SocketAddress;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests (no Quarkus) for the AuthResource paths the HTTP tests do not reach: the 400 of
 * forgot-password, the catch-all of validate-token and the "unknown" client address.
 */
class AuthResourceCoverageTest {

    private static final String USER_AGENT = "coverage-agent/1.0";

    private AuthService authService;
    private HttpServerRequest httpServerRequest;
    private AuthResource resource;

    @BeforeEach
    void setUp() {
        authService = mock(AuthService.class);
        httpServerRequest = mock(HttpServerRequest.class);
        HttpHeaders httpHeaders = mock(HttpHeaders.class);
        MultivaluedMap<String, String> headers = new MultivaluedHashMap<>();
        headers.add("User-Agent", USER_AGENT);
        when(httpHeaders.getRequestHeaders()).thenReturn(headers);

        resource = new AuthResource(authService);
        resource.httpServerRequest = httpServerRequest;
        resource.httpHeaders = httpHeaders;
    }

    @Test
    @DisplayName("forgot-password answers 400 with the service message when the rate limit refuses it")
    void forgotPasswordRateLimitedIsBadRequest() {
        when(httpServerRequest.remoteAddress()).thenReturn(SocketAddress.inetSocketAddress(4000, "198.51.100.7"));
        ForgotPasswordRequest request = TestDataBuilder.createForgotPasswordRequest("someone@example.test");
        doThrow(new BadRequestException("Too many failed login attempts. Please try again later."))
            .when(authService).forgotPassword(request, "198.51.100.7", USER_AGENT);

        Response response = resource.forgotPassword(request);

        assertEquals(400, response.getStatus());
        ApiResponse<?> body = (ApiResponse<?>) response.getEntity();
        assertFalse(body.success);
        assertEquals("Too many failed login attempts. Please try again later.", body.message);
    }

    @Test
    @DisplayName("forgot-password answers 200 when the service accepts the request")
    void forgotPasswordAcceptedIsOk() {
        when(httpServerRequest.remoteAddress()).thenReturn(SocketAddress.inetSocketAddress(4000, "198.51.100.7"));
        ForgotPasswordRequest request = TestDataBuilder.createForgotPasswordRequest("someone@example.test");

        Response response = resource.forgotPassword(request);

        assertEquals(200, response.getStatus());
        assertTrue(((ApiResponse<?>) response.getEntity()).success);
        verify(authService).forgotPassword(request, "198.51.100.7", USER_AGENT);
    }

    @Test
    @DisplayName("Without a remote address nor a connection the client address is recorded as unknown")
    void missingRemoteAddressAndConnectionIsUnknown() {
        when(httpServerRequest.remoteAddress()).thenReturn(null);
        when(httpServerRequest.connection()).thenReturn(null);
        ForgotPasswordRequest request = TestDataBuilder.createForgotPasswordRequest("someone@example.test");

        resource.forgotPassword(request);

        verify(authService).forgotPassword(request, "unknown", USER_AGENT);
    }

    @Test
    @DisplayName("A non-literal forwarded address falls back to the connection peer")
    void nonLiteralAddressFallsBackToConnectionPeer() {
        when(httpServerRequest.remoteAddress()).thenReturn(SocketAddress.inetSocketAddress(4000, "proxy.example"));
        HttpConnection connection = mock(HttpConnection.class);
        when(connection.remoteAddress()).thenReturn(SocketAddress.inetSocketAddress(5000, "203.0.113.9"));
        when(httpServerRequest.connection()).thenReturn(connection);
        ForgotPasswordRequest request = TestDataBuilder.createForgotPasswordRequest("someone@example.test");

        resource.forgotPassword(request);

        verify(authService).forgotPassword(request, "203.0.113.9", USER_AGENT);
    }

    @Test
    @DisplayName("validate-token answers 200 with an invalid result when the service throws")
    void validateTokenFailureIsInvalidResult() {
        ValidateTokenRequest request = TestDataBuilder.createValidateTokenRequest("synthetic.token.value");
        when(authService.validateToken(any())).thenThrow(new IllegalStateException("parser exploded"));

        Response response = resource.validateToken(request);

        assertEquals(200, response.getStatus());
        ValidateTokenResponse body = (ValidateTokenResponse) response.getEntity();
        assertFalse(body.isValid());
        assertNull(body.getUsername());
        assertNull(body.getEmail());
        assertNull(body.getRoles());
        assertNull(body.getUserId());
    }

    @Test
    @DisplayName("validate-token returns the service result unchanged when it succeeds")
    void validateTokenSuccessIsPassedThrough() {
        ValidateTokenRequest request = TestDataBuilder.createValidateTokenRequest("synthetic.token.value");
        ValidateTokenResponse valid = new ValidateTokenResponse(true, "someone", "someone@example.test",
            java.util.List.of("USER"), "00000000-0000-0000-0000-000000000001");
        when(authService.validateToken(request)).thenReturn(valid);

        Response response = resource.validateToken(request);

        assertEquals(200, response.getStatus());
        assertSame(valid, response.getEntity());
    }
}
