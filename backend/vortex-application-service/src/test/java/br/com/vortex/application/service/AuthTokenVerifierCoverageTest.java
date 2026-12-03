package br.com.vortex.application.service;

import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.ResourceLoader;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static br.com.vortex.application.service.AuthTokens.accessTokenClaims;
import static br.com.vortex.application.service.AuthTokens.fromNow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Os casos de borda da validação local que o {@link AuthTokenVerifierTest} não cobre: emissor nulo, token nulo ou
 * em branco, {@code sub} ausente ou em branco, refresh token com email, {@code roles} fora do formato de lista e
 * as formas de apontar a chave (vazia, {@code classpath:}, PEM com os marcadores invertidos).
 */
class AuthTokenVerifierCoverageTest {

    private static final KeyPair AUTH_KEYS = AuthTokens.newRsaKeyPair();

    private final AuthTokenVerifier verifier =
            new AuthTokenVerifier(AUTH_KEYS.getPublic(), AuthTokenVerifier.DEFAULT_ISSUER);

    @Test
    void aNullIssuerFallsBackToTheDefaultIssuer() {
        AuthTokenVerifier withNullIssuer = new AuthTokenVerifier(AUTH_KEYS.getPublic(), null);
        String otherIssuerToken = accessTokenClaims("https://auth.vortex.dev")
                .expiration(fromNow(Duration.ofMinutes(15)))
                .signWith(AUTH_KEYS.getPrivate(), Jwts.SIG.RS256)
                .compact();

        assertTrue(withNullIssuer.verify(AuthTokens.authServiceToken(AUTH_KEYS)).isPresent());
        assertTrue(withNullIssuer.verify(otherIssuerToken).isEmpty());
    }

    @Test
    void rejectsANullOrBlankToken() {
        assertTrue(verifier.isEnabled());
        assertTrue(verifier.verify(null).isEmpty());
        assertTrue(verifier.verify("   ").isEmpty());
    }

    @Test
    void rejectsATokenWithoutSubject() {
        String token = Jwts.builder()
                .issuer(AuthTokenVerifier.DEFAULT_ISSUER)
                .claim("email", AuthTokens.EMAIL)
                .expiration(fromNow(Duration.ofMinutes(15)))
                .signWith(AUTH_KEYS.getPrivate(), Jwts.SIG.RS256)
                .compact();

        assertTrue(verifier.verify(token).isEmpty());
    }

    @Test
    void rejectsATokenWithABlankSubject() {
        // O builder do jjwt descarta claim em branco, então o payload vai cru, como outro emissor o mandaria.
        // O parser do jjwt 0.13 também descarta o sub sem texto, então a recusa vem pelo ramo do sub ausente
        // e o subject.isBlank() do verificador fica como defesa caso a biblioteca mude
        long exp = Instant.now().plus(Duration.ofMinutes(15)).getEpochSecond();
        String payload = "{\"iss\":\"" + AuthTokenVerifier.DEFAULT_ISSUER + "\",\"sub\":\"   \",\"email\":\""
                + AuthTokens.EMAIL + "\",\"exp\":" + exp + "}";
        String token = Jwts.builder()
                .content(payload.getBytes(StandardCharsets.UTF_8))
                .signWith(AUTH_KEYS.getPrivate(), Jwts.SIG.RS256)
                .compact();
        String sameWithSubject = Jwts.builder()
                .content(payload.replace("\"   \"", "\"" + AuthTokens.USER_ID + "\"").getBytes(StandardCharsets.UTF_8))
                .signWith(AUTH_KEYS.getPrivate(), Jwts.SIG.RS256)
                .compact();

        assertTrue(verifier.verify(token).isEmpty());
        // Controle: o mesmo payload cru com um sub de verdade passa, então a recusa vem do sub em branco
        assertTrue(verifier.verify(sameWithSubject).isPresent());
    }

    @Test
    void rejectsARefreshTokenEvenWhenItCarriesAnEmail() {
        String token = accessTokenClaims(AuthTokenVerifier.DEFAULT_ISSUER)
                .claim("type", "refresh")
                .expiration(fromNow(Duration.ofMinutes(15)))
                .signWith(AUTH_KEYS.getPrivate(), Jwts.SIG.RS256)
                .compact();

        assertTrue(verifier.verify(token).isEmpty());
    }

    @Test
    void acceptsAnAccessTokenWithAnotherType() {
        String token = accessTokenClaims(AuthTokenVerifier.DEFAULT_ISSUER)
                .claim("type", "access")
                .expiration(fromNow(Duration.ofMinutes(15)))
                .signWith(AUTH_KEYS.getPrivate(), Jwts.SIG.RS256)
                .compact();

        assertTrue(verifier.verify(token).isPresent());
    }

    @Test
    void readsNoRolesWhenTheClaimIsNotAList() {
        String token = accessTokenClaims(AuthTokenVerifier.DEFAULT_ISSUER)
                .claim("roles", "ADMIN")
                .expiration(fromNow(Duration.ofMinutes(15)))
                .signWith(AUTH_KEYS.getPrivate(), Jwts.SIG.RS256)
                .compact();

        Optional<AuthTokenVerifier.VerifiedToken> verified = verifier.verify(token);

        assertTrue(verified.isPresent());
        assertEquals(List.of(), verified.get().roles());
    }

    @Test
    void aNullKeyLocationDisablesLocalValidation() {
        AuthTokenVerifier withoutLocation = new AuthTokenVerifier(new DefaultResourceLoader(), null, "");

        assertFalse(withoutLocation.isEnabled());
    }

    @Test
    void loadsTheKeyThroughTheResourceLoaderForAClasspathLocation() {
        ResourceLoader loader = mock(ResourceLoader.class);
        when(loader.getResource("classpath:jwt/publicKey.pem")).thenReturn(
                new ByteArrayResource(AuthTokens.toPem(AUTH_KEYS.getPublic()).getBytes(StandardCharsets.US_ASCII)));

        AuthTokenVerifier fromClasspath = new AuthTokenVerifier(loader, "  classpath:jwt/publicKey.pem  ", "");

        assertTrue(fromClasspath.isEnabled());
        assertTrue(fromClasspath.verify(AuthTokens.authServiceToken(AUTH_KEYS)).isPresent());
    }

    @Test
    void refusesAPemWhoseFooterComesBeforeTheHeader() {
        String inverted = "-----END PUBLIC KEY-----\nAAAA\n-----BEGIN PUBLIC KEY-----\n";
        ResourceLoader loader = mock(ResourceLoader.class);
        when(loader.getResource("classpath:inverted.pem"))
                .thenReturn(new ByteArrayResource(inverted.getBytes(StandardCharsets.US_ASCII)));

        assertThrows(IllegalArgumentException.class, () -> AuthTokenVerifier.parsePem(inverted));
        assertFalse(new AuthTokenVerifier(loader, "classpath:inverted.pem", "").isEnabled());
    }
}
