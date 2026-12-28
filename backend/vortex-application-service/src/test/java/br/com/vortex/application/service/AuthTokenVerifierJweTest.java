package br.com.vortex.application.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwe;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.security.KeyPair;
import java.time.Duration;
import java.util.Optional;

import static br.com.vortex.application.service.AuthTokens.accessTokenClaims;
import static br.com.vortex.application.service.AuthTokens.fromNow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JWE comprimido contra a validação local (alerta 68 do Dependabot, CVE-2026-142242): o jjwt até a 0.13.0
 * descomprime sem limite, e qualquer um cifra um JWE com a chave pública. O {@link AuthTokenVerifier} não tem
 * chave de decifrar, então o parser recusa o token antes de decifrar e de descomprimir.
 */
class AuthTokenVerifierJweTest {

    private static final KeyPair AUTH_KEYS = AuthTokens.newRsaKeyPair();

    private final Logger logger = (Logger) LoggerFactory.getLogger(AuthTokenVerifier.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final AuthTokenVerifier verifier =
            new AuthTokenVerifier(AUTH_KEYS.getPublic(), AuthTokenVerifier.DEFAULT_ISSUER);
    private Level nivelAnterior;

    @BeforeEach
    void setUp() {
        nivelAnterior = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
        logger.setLevel(nivelAnterior);
    }

    @Test
    void refusesACompressedJweBeforeDecryptingIt() {
        String repetido = "0".repeat(4 * 1024 * 1024);
        String token = accessTokenClaims(AuthTokenVerifier.DEFAULT_ISSUER)
                .claim("repetido", repetido)
                .expiration(fromNow(Duration.ofMinutes(15)))
                .compressWith(Jwts.ZIP.DEF)
                .encryptWith(AUTH_KEYS.getPublic(), Jwts.KEY.RSA_OAEP_256, Jwts.ENC.A256GCM)
                .compact();

        // Controle: com a chave de decifrar o mesmo token é lido, então ele é válido e está comprimido de verdade
        Jwe<Claims> aberto = Jwts.parser()
                .decryptWith(AUTH_KEYS.getPrivate())
                .build()
                .parseEncryptedClaims(token);
        assertEquals("DEF", aberto.getHeader().getCompressionAlgorithm());
        assertEquals(repetido.length(), aberto.getPayload().get("repetido", String.class).length());
        assertTrue(token.length() < repetido.length() / 100, () -> "token de " + token.length() + " bytes");

        Optional<AuthTokenVerifier.VerifiedToken> verified = verifier.verify(token);

        assertTrue(verified.isEmpty());
        // O vazio sairia também depois de descomprimir (um JWE aberto não é um JWS). A mensagem de chave ausente é
        // que mostra a ordem: o jjwt a lança ao procurar a chave, antes de decifrar
        assertEquals(1, appender.list.size());
        String motivo = appender.list.getFirst().getFormattedMessage();
        assertTrue(motivo.contains("unable to locate key for JWE"), motivo);
    }
}
