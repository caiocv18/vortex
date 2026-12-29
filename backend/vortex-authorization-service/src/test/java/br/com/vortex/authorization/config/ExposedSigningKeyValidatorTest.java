package br.com.vortex.authorization.config;

import com.sun.net.httpserver.HttpServer;
import io.quarkus.runtime.StartupEvent;
import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfigBuilder;
import io.smallrye.jwt.auth.principal.JWTAuthContextInfo;
import org.eclipse.microprofile.config.Config;
import org.jose4j.jwk.PublicJsonWebKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * O validador contra a pública do par que esteve no git (docs/security/exposed-keys.md) e contra pares gerados na
 * hora. A privada exposta nunca entra aqui: para provar a chave que assina, o hash recusado passa a ser o do par
 * gerado. O {@link ExposedSigningKeyWiringTest} confere que as chaves lidas são as da configuração do serviço.
 */
class ExposedSigningKeyValidatorTest {

    private static final String SIGN_KEY = "smallrye.jwt.sign.key";
    private static final String SIGN_KEY_LOCATION = "smallrye.jwt.sign.key.location";

    /** Só a pública, copiada do commit 052e788. */
    private static final String EXPOSED_PUBLIC_KEY = """
            -----BEGIN PUBLIC KEY-----
            MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAn190TUEaeAIEoqezClUB
            Uw11UbRMrx2VzLOOAmyQ9hfYzBtgail/FVgmB1hr8OlqgSouu5qG+rQy3952Nhrd
            rcpWB7lmmNqoaUlaqHoAiLi22GHgoAFlrMeD933rO3fwAjYSo3daxVk9d6euweYu
            ih6R290i1tXR4MaCAcfWIOnv0qtnA829HoaKXTIQQNEjiCuQiUkOlTqFEhOJQoVD
            YUEY98a/ZIm4PyZnPBFw/CG2qKpdifpgbjBfYzFzlr1UfbBNNfp/nrLlvaD3UoRU
            pQK6q5fXY4/3BZOCOPjEIgHfEyKQquPsgA7yK1q7q5wAu14bexZqcKMI4b/W4f4c
            MQIDAQAB
            -----END PUBLIC KEY-----
            """;

    private static final KeyPair PAIR = newRsaKeyPair();
    private static final KeyPair OTHER_PAIR = newRsaKeyPair();

    @TempDir
    Path dir;

    /**
     * O caminho da produção inteiro: o construtor que o Quarkus injeta, que é quem escolhe o hash exposto, e a partida,
     * que é quem chama a conferência.
     */
    @Test
    void refusesToStartWithTheExposedPublicKey() throws IOException {
        ExposedSigningKeyValidator validator =
                new ExposedSigningKeyValidator(verifyingWith(EXPOSED_PUBLIC_KEY), signingWith(PAIR));
        StartupEvent startup = new StartupEvent();

        IllegalStateException refusal = assertThrows(IllegalStateException.class, () -> validator.onStart(startup));

        assertTrue(refusal.getMessage().contains("verifies"));
        assertTrue(refusal.getMessage().contains("docs/security/exposed-keys.md"));
        assertTrue(refusal.getMessage().contains("backend/vortex-authorization-service/README.md"));
    }

    /** O hash é o da chave, não o do arquivo: em JWK os bytes são outros e a recusa é a mesma. */
    @Test
    void refusesTheSameKeyInAnotherFormat() throws Exception {
        String jwk = PublicJsonWebKey.Factory.newPublicJwk(PAIR.getPublic()).toJson();
        ExposedSigningKeyValidator validator =
                new ExposedSigningKeyValidator(verifyingWith(jwk), signingWith(OTHER_PAIR), sha256(PAIR.getPublic()));

        assertThrows(IllegalStateException.class, validator::validate);
    }

    @Test
    void refusesTheExposedSigningKeyEvenWithAnotherPublicKey() throws Exception {
        ExposedSigningKeyValidator validator = new ExposedSigningKeyValidator(
                verifyingWith(pem("PUBLIC", OTHER_PAIR.getPublic())), signingWith(PAIR), sha256(PAIR.getPublic()));

        IllegalStateException refusal = assertThrows(IllegalStateException.class, validator::validate);

        assertTrue(refusal.getMessage().contains("signs"));
    }

    /** Sem o caminho, o SmallRye assina com a chave escrita direto na configuração. */
    @Test
    void refusesTheExposedSigningKeyWrittenInTheConfiguration() throws Exception {
        ExposedSigningKeyValidator validator = new ExposedSigningKeyValidator(
                verifyingWith(pem("PUBLIC", OTHER_PAIR.getPublic())),
                config(Map.of(SIGN_KEY, pem("PRIVATE", PAIR.getPrivate()))), sha256(PAIR.getPublic()));

        assertThrows(IllegalStateException.class, validator::validate);
    }

    @Test
    void acceptsAFreshPair() throws IOException {
        ExposedSigningKeyValidator validator =
                new ExposedSigningKeyValidator(verifyingWith(pem("PUBLIC", PAIR.getPublic())), signingWith(PAIR));

        assertDoesNotThrow(validator::validate);
    }

    /** Sem chave, ou com uma ilegível, o serviço sobe como sempre subiu: quem falha é o primeiro uso dela. */
    @Test
    void aMissingOrUnreadableKeyIsNotANewStartupFailure() {
        assertDoesNotThrow(new ExposedSigningKeyValidator(new JWTAuthContextInfo(), config(Map.of()))::validate);
        assertDoesNotThrow(new ExposedSigningKeyValidator(verifyingWith("not a key"),
                config(Map.of(SIGN_KEY_LOCATION, "jwt/does-not-exist.pem")))::validate);
        assertDoesNotThrow(new ExposedSigningKeyValidator(verifyingWith("not a key"),
                config(Map.of(SIGN_KEY, "not a key")))::validate);
    }

    /** A partida não depende da rede: chave num endereço HTTP não é buscada, nem para comparar. */
    @Test
    void neverFetchesTheSigningKeyOverHttp() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        byte[] body = pem("PRIVATE", PAIR.getPrivate()).getBytes(StandardCharsets.US_ASCII);
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            String location = "http://127.0.0.1:" + server.getAddress().getPort() + "/privateKey.pem";
            ExposedSigningKeyValidator validator = new ExposedSigningKeyValidator(
                    verifyingWith(pem("PUBLIC", OTHER_PAIR.getPublic())),
                    config(Map.of(SIGN_KEY_LOCATION, location)), sha256(PAIR.getPublic()));

            assertDoesNotThrow(validator::validate);
            assertEquals(0, requests.get());
        } finally {
            server.stop(0);
        }
    }

    /** O erro de leitura repete o valor da configuração: com o PEM no lugar do caminho, a privada iria para o log. */
    @Test
    void theKeyItselfNeverReachesTheLog() {
        String privatePem = pem("PRIVATE", PAIR.getPrivate());
        ExposedSigningKeyValidator validator = new ExposedSigningKeyValidator(
                verifyingWith(pem("PUBLIC", PAIR.getPublic())), config(Map.of(SIGN_KEY_LOCATION, privatePem)));

        List<String> messages = messagesLoggedBy(validator);

        assertEquals(1, messages.size(), "one key was not compared");
        assertFalse(messages.getFirst().contains("PRIVATE KEY"));
        assertTrue(messages.getFirst().contains("signs"));
    }

    private static List<String> messagesLoggedBy(ExposedSigningKeyValidator validator) {
        List<String> messages = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord logRecord) {
                messages.add(logRecord.getMessage());
            }

            @Override
            public void flush() {
                // Nada a descarregar: publish grava direto na lista em memória
            }

            @Override
            public void close() {
                // Nada a fechar
            }
        };
        Logger logger = Logger.getLogger(ExposedSigningKeyValidator.class.getName());
        Level level = logger.getLevel();
        logger.setLevel(Level.ALL);
        logger.addHandler(handler);
        try {
            validator.validate();
        } finally {
            logger.removeHandler(handler);
            logger.setLevel(level);
        }
        return messages;
    }

    private static JWTAuthContextInfo verifyingWith(String publicKeyContent) {
        JWTAuthContextInfo info = new JWTAuthContextInfo();
        info.setPublicKeyContent(publicKeyContent);
        return info;
    }

    private Config signingWith(KeyPair pair) throws IOException {
        Path file = Files.writeString(dir.resolve("privateKey.pem"), pem("PRIVATE", pair.getPrivate()));
        return config(Map.of(SIGN_KEY_LOCATION, "file:" + file));
    }

    private static Config config(Map<String, String> values) {
        return new SmallRyeConfigBuilder().withSources(new PropertiesConfigSource(values, "test", 100)).build();
    }

    private static KeyPair newRsaKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String pem(String type, Key key) {
        String body = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(key.getEncoded());
        return "-----BEGIN " + type + " KEY-----\n" + body + "\n-----END " + type + " KEY-----\n";
    }

    private static String sha256(Key key) throws GeneralSecurityException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getEncoded()));
    }
}
