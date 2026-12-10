package br.com.vortex.alerting.seguranca

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.core.io.DefaultResourceLoader
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import java.util.Base64
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class VerificadorTokenLocalTest {
    private val verificador = VerificadorTokenLocal(CHAVES.public as RSAPublicKey, EMISSOR)

    @Test
    fun `aceita o access token do auth com os papéis`() {
        assertEquals(UsuarioAutenticado("maria", listOf("USER", "ADMIN")), verificador.verificar(token()))
    }

    @Test
    fun `sem username o nome é o e-mail`() {
        assertEquals("maria@example.com", verificador.verificar(token { claim("username", null) })?.nome)
    }

    @Test
    fun `sem roles, ou roles que não são lista, não há papel`() {
        assertEquals(emptyList(), verificador.verificar(token { claim("roles", null) })?.papeis)
        assertEquals(emptyList(), verificador.verificar(token { claim("roles", "ADMIN") })?.papeis)
        assertEquals(listOf("USER"), verificador.verificar(token { claim("roles", listOf("USER", null)) })?.papeis)
    }

    @Test
    fun `sem o claim active o token vale`() {
        assertNotNull(verificador.verificar(token { claim("active", null) }))
    }

    @Test
    fun `recusa o que o validate-token recusaria`() {
        val recusados =
            mapOf(
                "outro emissor" to token { issuer("outro") },
                "vencido" to token { expirationTime(Date.from(Instant.now().minusSeconds(120))) },
                "sem exp" to token { expirationTime(null) },
                "sem sub" to token { subject(null) },
                "sub em branco" to token { subject(" ") },
                "sem e-mail" to token { claim("email", null) },
                "refresh token" to token { claim("type", "refresh") },
                "usuário inativo" to token { claim("active", false) },
                "outra chave RSA" to token(chave = OUTRAS_CHAVES),
                "HS256" to hs256(),
                "não é JWT" to "abc",
            )
        for ((caso, token) in recusados) {
            assertNull(verificador.verificar(token), caso)
        }
    }

    @Test
    fun `sem chave recusa todo token`() {
        assertNull(VerificadorTokenLocal(null, EMISSOR).verificar(token()))
    }

    @Test
    fun `emissor em branco volta ao padrão do auth`() {
        val padrao = VerificadorTokenLocal(CHAVES.public as RSAPublicKey, " ")
        assertNotNull(padrao.verificar(token { issuer(VerificadorTokenLocal.EMISSOR_PADRAO) }))
        assertNull(padrao.verificar(token()))
    }

    @Test
    fun `carrega a chave pública de um caminho, de file e de classpath`(
        @TempDir pasta: Path,
    ) {
        val pem = Files.writeString(pasta.resolve("publicKey.pem"), pem(CHAVES.public.encoded))
        val loader = DefaultResourceLoader()
        assertEquals(CHAVES.public, VerificadorTokenLocal.carregarChavePublica(loader, " $pem "))
        assertEquals(CHAVES.public, VerificadorTokenLocal.carregarChavePublica(loader, "file:$pem"))
        assertNull(VerificadorTokenLocal.carregarChavePublica(loader, "classpath:jwt/nao-existe.pem"))
        assertNull(VerificadorTokenLocal.carregarChavePublica(loader, pasta.resolve("nao-existe.pem").toString()))
        assertNull(VerificadorTokenLocal.carregarChavePublica(loader, "  "))
        val lixo = Files.writeString(pasta.resolve("lixo.pem"), "não é PEM")
        assertNull(VerificadorTokenLocal.carregarChavePublica(loader, lixo.toString()))
    }

    private fun token(
        chave: KeyPair = CHAVES,
        ajuste: JWTClaimsSet.Builder.() -> Unit = {},
    ): String {
        val claims =
            JWTClaimsSet
                .Builder()
                .issuer(EMISSOR)
                .subject("42")
                .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .claim("username", "maria")
                .claim("email", "maria@example.com")
                .claim("roles", listOf("USER", "ADMIN"))
                .claim("active", true)
                .apply(ajuste)
                .build()
        return SignedJWT(JWSHeader(JWSAlgorithm.RS256), claims).apply { sign(RSASSASigner(chave.private)) }.serialize()
    }

    private fun hs256(): String {
        val claims =
            JWTClaimsSet
                .Builder()
                .issuer(EMISSOR)
                .subject("42")
                .claim("email", "maria@example.com")
                .build()
        return SignedJWT(JWSHeader(JWSAlgorithm.HS256), claims).apply { sign(MACSigner(ByteArray(32))) }.serialize()
    }

    private companion object {
        const val EMISSOR = "vortex-auth-service-teste"
        val CHAVES: KeyPair = gerar()
        val OUTRAS_CHAVES: KeyPair = gerar()

        fun gerar(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

        fun pem(der: ByteArray) =
            "-----BEGIN PUBLIC KEY-----\n" + Base64.getMimeEncoder().encodeToString(der) + "\n-----END PUBLIC KEY-----\n"
    }
}
