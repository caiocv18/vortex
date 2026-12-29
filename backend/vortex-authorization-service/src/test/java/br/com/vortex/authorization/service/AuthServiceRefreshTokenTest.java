package br.com.vortex.authorization.service;

import br.com.vortex.authorization.config.RegistrationRole;
import br.com.vortex.authorization.dto.RefreshTokenRequest;
import br.com.vortex.authorization.entity.RefreshToken;
import br.com.vortex.authorization.security.JwtService;
import br.com.vortex.authorization.security.PasswordService;
import br.com.vortex.authorization.util.TestDataBuilder;
import io.smallrye.jwt.auth.principal.JWTParser;
import io.smallrye.jwt.auth.principal.ParseException;
import jakarta.ws.rs.NotAuthorizedException;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * Unit tests (no Quarkus) for the order of AuthService.refreshToken: a token that is not a genuine refresh
 * JWT is refused before the database lookup. The parser is a mock; the real signature check is in
 * AuthResourceIntegrationTest.
 */
class AuthServiceRefreshTokenTest {

    private static final String TOKEN = "synthetic.token.value";

    private JWTParser jwtParser;
    private AuthService authService;
    private MockedStatic<RefreshToken> refreshTokens;

    @BeforeEach
    void setUp() {
        jwtParser = mock(JWTParser.class);
        authService = new AuthService(new JwtService(), jwtParser, mock(PasswordService.class),
            mock(RateLimitService.class), mock(EventPublisher.class), mock(EmailService.class),
            mock(RegistrationRole.class));
        refreshTokens = mockStatic(RefreshToken.class);
    }

    @AfterEach
    void tearDown() {
        refreshTokens.close();
    }

    @Test
    @DisplayName("A token the parser refuses never reaches the database lookup")
    void refusedTokenIsNotLookedUp() throws Exception {
        when(jwtParser.parse(TOKEN)).thenThrow(new ParseException("invalid signature"));

        assertRefusedWithoutLookup();
    }

    @Test
    @DisplayName("A valid JWT of another type never reaches the database lookup")
    void otherTokenTypeIsNotLookedUp() throws Exception {
        JsonWebToken jwt = mock(JsonWebToken.class);
        when(jwt.claim("type")).thenReturn(Optional.of("access"));
        when(jwtParser.parse(TOKEN)).thenReturn(jwt);

        assertRefusedWithoutLookup();
    }

    private void assertRefusedWithoutLookup() {
        RefreshTokenRequest request = TestDataBuilder.createRefreshTokenRequest(TOKEN);

        NotAuthorizedException exception = assertThrows(NotAuthorizedException.class,
            () -> authService.refreshToken(request, "127.0.0.1", "JUnit"));

        // The client gets the answer of an unknown token, without the reason
        assertEquals("Invalid or expired refresh token", exception.getMessage());
        refreshTokens.verify(() -> RefreshToken.findValidToken(anyString()), never());
    }
}
