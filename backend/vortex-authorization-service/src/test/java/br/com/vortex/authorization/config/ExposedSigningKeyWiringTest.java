package br.com.vortex.authorization.config;

import io.quarkus.runtime.StartupEvent;
import io.quarkus.test.junit.QuarkusTest;
import io.smallrye.jwt.auth.principal.JWTAuthContextInfo;
import io.smallrye.jwt.util.KeyUtils;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.Config;
import org.junit.jupiter.api.Test;

import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * As chaves que o validador lê são as que o serviço usa: com o hash do par de teste no lugar do exposto, a mesma
 * configuração com que a suíte sobe passa a ser recusada, nas duas pontas. E o validador é chamado na partida.
 */
@QuarkusTest
class ExposedSigningKeyWiringTest {

    @Inject
    JWTAuthContextInfo verification;

    @Inject
    Config config;

    @Inject
    BeanManager beanManager;

    @Test
    void observesTheStartup() {
        assertTrue(beanManager.resolveObserverMethods(new StartupEvent()).stream()
                .anyMatch(observer -> observer.getBeanClass() == ExposedSigningKeyValidator.class));
    }

    @Test
    void readsTheVerificationKeyFromTheServiceConfiguration() throws Exception {
        ExposedSigningKeyValidator validator =
                new ExposedSigningKeyValidator(verification, config, sha256OfTheTestPublicKey());

        IllegalStateException refusal = assertThrows(IllegalStateException.class, validator::validate);

        assertTrue(refusal.getMessage().contains("verifies"));
    }

    @Test
    void readsTheSigningKeyFromTheServiceConfiguration() throws Exception {
        ExposedSigningKeyValidator validator =
                new ExposedSigningKeyValidator(new JWTAuthContextInfo(), config, sha256OfTheTestPublicKey());

        IllegalStateException refusal = assertThrows(IllegalStateException.class, validator::validate);

        assertTrue(refusal.getMessage().contains("signs"));
    }

    private static String sha256OfTheTestPublicKey() throws Exception {
        byte[] spki = KeyUtils.decodePublicKey(KeyUtils.readKeyContent("jwt-test/publicKey.pem")).getEncoded();
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(spki));
    }
}
