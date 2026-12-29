package br.com.vortex.application.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.io.DefaultResourceLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * O par que esteve no git em julho de 2025 (docs/security/exposed-keys.md): a pública dele não vira chave de
 * validação local, porque com a privada publicada qualquer um assina um token com os papéis que quiser.
 */
@ExtendWith(OutputCaptureExtension.class)
class AuthTokenVerifierExposedKeyTest {

    /** Só a pública, copiada do commit 052e788. A privada do mesmo commit nunca entra em teste. */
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

    @Test
    void refusesTheExposedKeyAsIfItWereUnreadable(@TempDir Path dir, CapturedOutput output) throws IOException {
        Path pem = Files.writeString(dir.resolve("publicKey.pem"), EXPOSED_PUBLIC_KEY);

        AuthTokenVerifier verifier = new AuthTokenVerifier(new DefaultResourceLoader(), pem.toString(), "");

        assertFalse(verifier.isEnabled());
        assertTrue(output.getAll().contains("Could not load the auth public key from " + pem));
        assertTrue(output.getAll().contains("docs/security/exposed-keys.md"));
    }

    @Test
    void keepsAcceptingAFreshKey(@TempDir Path dir, CapturedOutput output) throws IOException {
        KeyPair fresh = AuthTokens.newRsaKeyPair();
        Path pem = Files.writeString(dir.resolve("publicKey.pem"), AuthTokens.toPem(fresh.getPublic()));

        AuthTokenVerifier verifier = new AuthTokenVerifier(new DefaultResourceLoader(), pem.toString(), "");

        assertTrue(verifier.verify(AuthTokens.authServiceToken(fresh)).isPresent());
        assertFalse(output.getAll().contains("docs/security/exposed-keys.md"));
    }
}
