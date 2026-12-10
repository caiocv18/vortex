package br.com.vortex.alerting.seguranca

import com.sun.net.httpserver.HttpServer
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.web.client.RestClient
import java.net.InetSocketAddress
import java.net.ServerSocket
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Against a real HTTP server on a free port, which answers what the auth service's validate-token answers. */
class ValidadorTokenAuthTest {
    private val local = mockk<VerificadorTokenLocal>()
    private val corpos = mutableListOf<String>()
    private var servidor: HttpServer? = null

    @AfterEach
    fun parar() {
        servidor?.stop(0)
    }

    private fun auth(
        status: Int,
        resposta: String,
    ): ValidadorTokenAuth {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/api/auth/validate-token") { troca ->
            corpos += troca.requestBody.readAllBytes().decodeToString()
            val bytes = resposta.encodeToByteArray()
            troca.responseHeaders.add("Content-Type", "application/json")
            troca.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            troca.responseBody.use { it.write(bytes) }
        }
        http.start()
        servidor = http
        return ValidadorTokenAuth(RestClient.builder(), local, "http://127.0.0.1:${http.address.port}")
    }

    @Test
    fun `token válido no auth vira o usuário com os papéis`() {
        val validador =
            auth(
                200,
                """{"valid":true,"username":"maria","email":"maria@example.com","roles":["MANAGER"],"userId":"42"}""",
            )
        assertEquals(UsuarioAutenticado("maria", listOf("MANAGER")), validador.validar("abc"))
        assertEquals("""{"token":"abc"}""", corpos.single())
        verify(exactly = 0) { local.verificar(any()) }
    }

    @Test
    fun `valid false do auth é final, sem fallback`() {
        assertNull(auth(200, """{"valid":false}""").validar("abc"))
        verify(exactly = 0) { local.verificar(any()) }
    }

    @Test
    fun `resposta sem corpo não autentica`() {
        assertNull(auth(200, "").validar("abc"))
    }

    @Test
    fun `erro do auth cai na validação local`() {
        val usuario = UsuarioAutenticado("maria", listOf("USER"))
        every { local.verificar("abc") } returns usuario
        assertEquals(usuario, auth(503, """{"error":"down"}""").validar("abc"))
    }

    @Test
    fun `auth fora do ar cai na validação local`() {
        val porta = ServerSocket(0).use { it.localPort }
        every { local.verificar("abc") } returns null
        assertNull(ValidadorTokenAuth(RestClient.builder(), local, "http://127.0.0.1:$porta").validar("abc"))
        verify { local.verificar("abc") }
    }

    @Test
    fun `resposta do validate-token vira usuário como no filtro do app`() {
        assertNull((null as RespostaValidacao?).paraUsuario())
        assertNull(RespostaValidacao(valid = false, username = "maria").paraUsuario())
        assertEquals("maria", RespostaValidacao(true, "maria", "maria@example.com").paraUsuario()?.nome)
        assertEquals("maria@example.com", RespostaValidacao(true, null, "maria@example.com").paraUsuario()?.nome)
        assertNull(RespostaValidacao(true, null, null, listOf("ADMIN")).paraUsuario())
        assertTrue(RespostaValidacao(true, "maria", roles = null).paraUsuario()!!.papeis.isEmpty())
    }
}
