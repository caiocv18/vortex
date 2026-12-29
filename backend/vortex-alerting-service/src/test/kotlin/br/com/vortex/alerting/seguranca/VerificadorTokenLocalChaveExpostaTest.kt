package br.com.vortex.alerting.seguranca

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.core.io.DefaultResourceLoader
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.util.Base64
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** The pair that was in git in July 2025 (docs/security/exposed-keys.md) never becomes the local validation key. */
@ExtendWith(OutputCaptureExtension::class)
class VerificadorTokenLocalChaveExpostaTest {
    @Test
    fun `recusa a chave exposta como se fosse ilegível`(
        @TempDir pasta: Path,
        saida: CapturedOutput,
    ) {
        val pem = Files.writeString(pasta.resolve("publicKey.pem"), PUBLICA_EXPOSTA)

        assertNull(VerificadorTokenLocal.carregarChavePublica(DefaultResourceLoader(), pem.toString()))
        assertContains(saida.all, "Could not use the auth public key from $pem")
        assertContains(saida.all, "docs/security/exposed-keys.md")
    }

    @Test
    fun `uma chave gerada agora segue aceita`(
        @TempDir pasta: Path,
        saida: CapturedOutput,
    ) {
        val gerador = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val nova = gerador.generateKeyPair().public
        val base64 = Base64.getMimeEncoder().encodeToString(nova.encoded)
        val pem =
            Files.writeString(
                pasta.resolve("publicKey.pem"),
                "-----BEGIN PUBLIC KEY-----\n$base64\n-----END PUBLIC KEY-----\n",
            )

        assertEquals(nova, VerificadorTokenLocal.carregarChavePublica(DefaultResourceLoader(), pem.toString()))
        assertFalse("docs/security/exposed-keys.md" in saida.all)
    }

    private companion object {
        /** Only the public half, copied from commit 052e788. The private half never goes into a test. */
        val PUBLICA_EXPOSTA =
            """
            -----BEGIN PUBLIC KEY-----
            MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAn190TUEaeAIEoqezClUB
            Uw11UbRMrx2VzLOOAmyQ9hfYzBtgail/FVgmB1hr8OlqgSouu5qG+rQy3952Nhrd
            rcpWB7lmmNqoaUlaqHoAiLi22GHgoAFlrMeD933rO3fwAjYSo3daxVk9d6euweYu
            ih6R290i1tXR4MaCAcfWIOnv0qtnA829HoaKXTIQQNEjiCuQiUkOlTqFEhOJQoVD
            YUEY98a/ZIm4PyZnPBFw/CG2qKpdifpgbjBfYzFzlr1UfbBNNfp/nrLlvaD3UoRU
            pQK6q5fXY4/3BZOCOPjEIgHfEyKQquPsgA7yK1q7q5wAu14bexZqcKMI4b/W4f4c
            MQIDAQAB
            -----END PUBLIC KEY-----
            """.trimIndent()
    }
}
