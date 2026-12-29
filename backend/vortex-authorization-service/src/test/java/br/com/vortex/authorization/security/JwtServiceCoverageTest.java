package br.com.vortex.authorization.security;

import org.eclipse.microprofile.jwt.JsonWebToken;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests (no Quarkus) for the JwtService helpers that need no signing key.
 */
class JwtServiceCoverageTest {

    @Test
    @DisplayName("isRefreshToken is true only when the type claim is refresh")
    void isRefreshTokenChecksTheTypeClaim() {
        JwtService jwtService = new JwtService();

        JsonWebToken refresh = mock(JsonWebToken.class);
        when(refresh.claim("type")).thenReturn(Optional.of("refresh"));
        JsonWebToken access = mock(JsonWebToken.class);
        when(access.claim("type")).thenReturn(Optional.empty());
        JsonWebToken other = mock(JsonWebToken.class);
        when(other.claim("type")).thenReturn(Optional.of("access"));

        assertTrue(jwtService.isRefreshToken(refresh));
        assertFalse(jwtService.isRefreshToken(access));
        assertFalse(jwtService.isRefreshToken(other));
    }

    @Test
    @DisplayName("Expiration getters expose the configured durations")
    void expirationGetters() {
        JwtService jwtService = new JwtService();
        jwtService.accessTokenExpiration = Duration.ofMinutes(15);
        jwtService.refreshTokenExpiration = Duration.ofDays(7);
        jwtService.refreshTokenReuseTolerance = Duration.ofSeconds(10);

        assertEquals(900L, jwtService.getAccessTokenExpirationSeconds());
        assertEquals(Duration.ofDays(7), jwtService.getRefreshTokenExpiration());
        assertEquals(Duration.ofSeconds(10), jwtService.getRefreshTokenReuseTolerance());
    }
}
